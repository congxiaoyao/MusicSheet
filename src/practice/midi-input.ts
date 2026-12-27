// midi-input —— Web MIDI 自动识别与按键事件封装(L3 输入源,需求 §7.3)。
//
// 职责:
//   - requestMIDIAccess({ sysex:false }) 自动枚举全部已连接 MIDI 输入并监听 Note On/Off
//   - 通过 MIDIAccess.onstatechange 自动跟随热插拔
//   - 去重/释放:多端口或重复 Note On 用计数;设备拔出 / CC123 时释放该端口按下的音
//
// 约定:不抛异常;不支持或被拒时通过 onError 回报,练琴页照常可用(只是无 MIDI 高亮)。

export interface MidiDeviceInfo {
  id: string;
  name: string;
}

export interface MidiInputCallbacks {
  /** 一个音从「未按下」变为「已按下」(跨端口去重后只回调一次)。 */
  onNoteOn(note: number, velocity: number, deviceName: string): void;
  /** 一个音从「已按下」变为「全部松开」(跨端口去重后只回调一次)。 */
  onNoteOff(note: number): void;
  /** 当前可用的 MIDI 输入设备列表变化(连接/拔出)。 */
  onDevicesChange?(devices: MidiDeviceInfo[]): void;
  /** Web MIDI 不可用或权限被拒。 */
  onError?(message: string): void;
}

export interface MidiInputHandle {
  dispose(): void;
}

/** 启动 MIDI 输入监听。 */
export function startMidiInput(cb: MidiInputCallbacks): MidiInputHandle {
  let disposed = false;
  let access: MIDIAccess | null = null;
  // 已绑定事件处理器的端口(id → port)
  const bound = new Map<string, MIDIInput>();
  // 端口级按键计数(portId → note → count) 与全局按键计数(note → count)
  const portNotes = new Map<string, Map<number, number>>();
  const globalNotes = new Map<number, number>();

  function deviceLabel(input: MIDIInput): string {
    const name = (input.name ?? '').trim();
    if (name) return name;
    const mfr = (input.manufacturer ?? '').trim();
    return mfr || 'MIDI 设备';
  }

  function isUsableInput(input: MIDIInput): boolean {
    if (input.state !== 'connected') return false;
    // Linux ALSA 自带的虚拟 Midi Through 端口不是真实输入,忽略以免误报「已连接」。
    if (/^Midi Through/i.test(input.name ?? '')) return false;
    return true;
  }

  function noteOn(portId: string, note: number, velocity: number, deviceName: string): void {
    let pm = portNotes.get(portId);
    if (!pm) { pm = new Map(); portNotes.set(portId, pm); }
    pm.set(note, (pm.get(note) ?? 0) + 1);
    const before = globalNotes.get(note) ?? 0;
    globalNotes.set(note, before + 1);
    if (before === 0) cb.onNoteOn(note, velocity, deviceName);
  }

  function noteOff(portId: string, note: number): void {
    const pm = portNotes.get(portId);
    const pc = pm?.get(note) ?? 0;
    if (!pm || pc <= 0) return;
    if (pc <= 1) pm.delete(note); else pm.set(note, pc - 1);
    const before = globalNotes.get(note) ?? 0;
    if (before <= 1) {
      globalNotes.delete(note);
      if (before === 1) cb.onNoteOff(note);
    } else {
      globalNotes.set(note, before - 1);
    }
  }

  /** 释放某端口所有按下的音(拔线 / All Notes Off)。 */
  function releasePort(portId: string): void {
    const pm = portNotes.get(portId);
    if (!pm) return;
    for (const [note, count] of pm) {
      const before = globalNotes.get(note) ?? 0;
      const after = before - count;
      if (after <= 0) {
        globalNotes.delete(note);
        if (before > 0) cb.onNoteOff(note);
      } else {
        globalNotes.set(note, after);
      }
    }
    portNotes.delete(portId);
  }

  function handleMessage(port: MIDIInput, ev: MIDIMessageEvent): void {
    if (disposed) return;
    const data = ev.data;
    if (!data || data.length < 1) return;
    const status = data[0];
    const type = status & 0xf0;
    if (type === 0x90 && data.length >= 3) {
      const note = data[1];
      const vel = data[2];
      if (note < 0 || note > 127) return;
      if (vel > 0) noteOn(port.id, note, vel, deviceLabel(port));
      else noteOff(port.id, note);
    } else if (type === 0x80 && data.length >= 2) {
      noteOff(port.id, data[1]);
    } else if (type === 0xb0 && data.length >= 3) {
      // CC120 All Sound Off / CC123 All Notes Off → 清空该端口按下的音
      if (data[1] === 120 || data[1] === 123) releasePort(port.id);
    }
  }

  function detach(portId: string): void {
    const port = bound.get(portId);
    if (!port) return;
    port.onmidimessage = null;
    bound.delete(portId);
    releasePort(portId);
  }

  function notifyDevices(): void {
    const devices: MidiDeviceInfo[] = [];
    for (const [id, input] of bound) devices.push({ id, name: deviceLabel(input) });
    cb.onDevicesChange?.(devices);
  }

  function refresh(): void {
    if (disposed || !access) return;
    const connected = new Map<string, MIDIInput>();
    access.inputs.forEach((input) => {
      if (isUsableInput(input)) connected.set(input.id, input);
    });
    // 绑定新出现的端口
    for (const [id, input] of connected) {
      if (bound.has(id)) continue;
      input.onmidimessage = (ev) => handleMessage(input, ev);
      // 绑定 onmidimessage 通常会自动 open;这里再显式调一次兜底其它浏览器实现。
      try { void input.open().catch(() => {}); } catch { /* ignore */ }
      bound.set(id, input);
    }
    // 解绑已拔出/断开的端口(同时释放它按住的音)
    for (const id of [...bound.keys()]) {
      if (!connected.has(id)) detach(id);
    }
    notifyDevices();
  }

  if (typeof navigator.requestMIDIAccess !== 'function') {
    cb.onError?.('当前浏览器或页面环境不支持 Web MIDI(需 Chrome/Edge,且为 localhost 或 HTTPS)');
    return { dispose() { disposed = true; } };
  }

  void navigator.requestMIDIAccess({ sysex: false }).then((a) => {
    if (disposed) return;
    access = a;
    a.onstatechange = () => refresh();
    refresh();
  }).catch((err: unknown) => {
    if (disposed) return;
    const msg = err instanceof Error ? err.message : String(err);
    cb.onError?.('无法访问 MIDI 设备: ' + msg);
  });

  return {
    dispose(): void {
      if (disposed) return;
      disposed = true;
      if (access) access.onstatechange = null;
      for (const input of bound.values()) input.onmidimessage = null;
      bound.clear();
      portNotes.clear();
      globalNotes.clear();
    },
  };
}
