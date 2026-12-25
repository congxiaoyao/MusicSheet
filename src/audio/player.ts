// 放音引擎：Web Audio 合成钢琴音色 + 基于 AudioContext 时钟的精确调度 + seek/pause-resume。
//
// 设计要点：
// - 状态机：'stopped' | 'playing' | 'paused'
// - 时间轴：每次 play/playFrom 预计算每个音的 [startBeat, endBeat]（含 tie 合并），
//   音频走 AudioContext 时钟，UI 高亮走 requestAnimationFrame 对照 ctx.currentTime，两者同源不漂移。
// - seek/pause/resume：本质都是「从某 beat 重新调度」。pause 记录当前 beat 再停 osc，
//   resume 从该 beat 重启；seek 直接 playFrom(beat)。

import { durationBeats, Note, Piece, beatsPerBar } from '../core/types';
import { snapBeat, BEAT_EPS, totalBeats, noteStartBeats } from '../core/model';

export type PlayState = 'stopped' | 'playing' | 'paused';

// 算法钢琴音色参数(与 TV SynthEngine 保持一致)
const PARTIAL_COUNT = 6;
const PARTIAL_BASE = [1.0, 0.52, 0.29, 0.18, 0.115, 0.075];
const VOICE_GAIN = 0.42;
const WEB_ENV_PEAK = VOICE_GAIN * 0.5;   // 双弦(两个 osc)各占一半 → 合起来等幅 VOICE_GAIN
const STRING_DETUNE_CENTS = 2.5;
const HAMMER_NOISE_AMP = 0.018;
const REVERB_WET_LEVEL = 0.10;
const REVERB_DECAY_SEC = 0.28;

export interface PlayerCallbacks {
  onNote?: (index: number) => void;          // 进入新音区间时触发（符头高亮用）
  onTick?: (beat: number) => void;           // 播放中每帧推进（进度条/竖线用）
  onStateChange?: (state: PlayState) => void;
  onEnd?: () => void;
}

interface SchedEntry {
  index: number;          // 组内 notes 数组下标
  staff: 'treble' | 'bass';  // 该音属于哪个谱表(双组并行播放)
  startBeat: number;
  endBeat: number;
  /** 实际发声时长（拍）。tie 链中起点音吃掉整链时长；链中 tieEnd 音为 0（不重新起振） */
  voiceBeats: number;
  /** tie 合并后该音实际要响的拍数（用于音色时长）。voiceBeats===0 则静默 */
}

export class Player {
  private ctx: AudioContext | null = null;
  private master!: GainNode;
  private cb: PlayerCallbacks;
  /** 按 midi 缓存的钢琴加法波形(同音复用,避免每个音重复建 PeriodicWave)。 */
  private waveCache = new Map<number, PeriodicWave>();
  private noiseBuffer: AudioBuffer | null = null;
  private reverbWet: GainNode | null = null;

  private bpm = 100;
  private piece: Piece | null = null;
  private schedule: SchedEntry[] = [];
  private totalBeats = 0;

  private state: PlayState = 'stopped';
  /** 播放起点对应的 AudioContext 时间（秒）。调度时为 ctx.currentTime + 前瞻量 */
  private startCtxTime = 0;
  /** startCtxTime 对应的 score-beat（seek 后非 0） */
  private startBeat = 0;
  /** 懒调度:当前播放会话中已扫描到的 schedule 下标(只提前 ~0.5s 创建节点) */
  private schedCursor = 0;
  /** beat=0 对应的 ctx 时间(懒调度用) */
  private originCtxTime = 0;
  /** 已调度的活跃 source 列表（osc/噪声，用于 pause/stop 时清理） */
  private activeOscs: { osc: AudioScheduledSourceNode; gain: GainNode; endAt: number }[] = [];
  private rafId = 0;
  /** tickLoop 代次:playFrom/seek 重启循环时自增,旧 step 发现代次过期即停。
   *  修复:onTick 内 seek 回跳(AB 循环)时旧 step 用旧 originCtxTime 算 beat,会无限 ≥B 跳不回 A。 */
  private tickGen = 0;
  private lastNoteIdx = -1;

  constructor(cb: PlayerCallbacks = {}) {
    this.cb = cb;
  }

  private ensureCtx(): AudioContext {
    if (!this.ctx) {
      this.ctx = new AudioContext();
      this.master = this.ctx.createGain();
      this.master.gain.value = 0.9;
      // 主链加软压缩:和弦叠加不再顶到 0dB 造成硬削波(对齐 TV tanh 软限幅)
      const comp = this.ctx.createDynamicsCompressor();
      comp.threshold.value = -10;
      comp.knee.value = 10;
      comp.ratio.value = 12;
      comp.attack.value = 0.003;
      comp.release.value = 0.25;
      this.master.connect(comp);
      comp.connect(this.ctx.destination);

      // 轻量房间混响:算法噪声衰减 IR(不用采样),湿声 ~12%,给干声一点空间感
      const conv = this.ctx.createConvolver();
      conv.normalize = false;
      const sr = this.ctx.sampleRate;
      const len = Math.max(1, Math.floor(sr * 1.1));
      const ir = this.ctx.createBuffer(1, len, sr);
      const data = ir.getChannelData(0);
      let seed = 0x9e3779b9;
      let lp = 0;
      let energy = 0;
      for (let i = 0; i < len; i++) {
        seed = (Math.imul(seed, 1664525) + 1013904223) | 0;
        const white = (((seed >>> 9) & 0xffff) / 32768) - 1;
        lp += 0.35 * (white - lp);
        const t = i / sr;
        const env = t < 0.008 ? 0 : Math.exp(-(t - 0.008) / REVERB_DECAY_SEC);
        data[i] = lp * env;
        energy += data[i] * data[i];
      }
      if (energy > 0) {
        const norm = 1 / Math.sqrt(energy);
        for (let i = 0; i < len; i++) data[i] *= norm;
      }
      conv.buffer = ir;
      const wet = this.ctx.createGain();
      wet.gain.value = REVERB_WET_LEVEL;
      comp.connect(conv);
      conv.connect(wet);
      wet.connect(this.ctx.destination);
      this.reverbWet = wet;
    }
    return this.ctx;
  }

  setBpm(bpm: number): void {
    this.bpm = bpm;
  }

  getState(): PlayState { return this.state; }
  isPlaying(): boolean { return this.state === 'playing'; }
  getTotalBeats(): number { return this.totalBeats; }

  /** 浏览器/设备输出延迟（秒）:AudioContext 时钟领先真正听到声音的量。 */
  private outputLatencySec(): number {
    const ctx = this.ctx;
    if (!ctx) return 0;
    const out = (ctx as AudioContext & { outputLatency?: number }).outputLatency;
    if (typeof out === 'number' && Number.isFinite(out) && out > 0) return Math.min(out, 0.25);
    if (typeof ctx.baseLatency === 'number' && Number.isFinite(ctx.baseLatency) && ctx.baseLatency > 0) {
      return Math.min(ctx.baseLatency, 0.25);
    }
    return 0;
  }

  /** 当前 score-beat（播放/暂停态有效；停止态为 0）
   *  播放态用 ctx 时钟扣掉输出延迟,对齐“实际听到”的声音而不是排程时间。 */
  getCurrentBeat(): number {
    if (this.state === 'stopped') return 0;
    if (this.state === 'paused') return this.startBeat;
    const ctx = this.ctx!;
    const elapsed = ctx.currentTime - this.startCtxTime - this.outputLatencySec();
    const beats = this.startBeat + elapsed * (this.bpm / 60);
    return Math.min(Math.max(this.startBeat, beats), this.totalBeats);
  }

  /** 计算时间轴：每个音的 [startBeat, endBeat] + tie 合并后的实际发声拍数。
   *  tie 规则：tieStart 音「吃掉」整条同音高链的时长（在其 voiceBeats 里累加链尾延音），
   *  链中的 tieEnd 音 voiceBeats=0（不重新起振）。时间轴本身仍按原始时值推进。 */
  /** 计算播放调度表:treble/bass 两组并行(共用 beat 0 起点),合并按 startBeat 排序。
   *  单卡模式下另一组为空,自然只播活跃组。tie 链在各组内独立(不跨组)。 */
  private computeSchedule(piece: Piece): SchedEntry[] {
    const treble = this.computeScheduleStaff(piece, piece.treble, 'treble');
    const bass = this.computeScheduleStaff(piece, piece.bass, 'bass');
    // 合并两组,按 startBeat 排序(同 beat 的两组同时调度)。稳定排序保持组内顺序。
    return [...treble, ...bass].sort((a, b) => a.startBeat - b.startBeat);
  }

  /** 单组(单谱表)的 schedule 计算。复刻原单声部逻辑:和弦尾音不推进、tie 链合并。
   *  startBeat 复用 noteStartBeats(范围视图读 trebleBeats/bassBeats 预设,单行走累加),
   *  消除原先内联的重复累加逻辑。 */
  private computeScheduleStaff(piece: Piece, notes: Note[], staff: 'treble' | 'bass'): SchedEntry[] {
    // 先算每音 startBeat / endBeat。和弦(chord)尾音与首音同时:尾音 startBeat = 首音 startBeat,
    // 不推进时间轴 → 用 isChordTail 跳过推进。这样 playFrom 按 startBeat 调度时,和弦各声部同 t 触发。
    // startBeat 复用 noteStartBeats(它内部按小节固定容器算,与 layout 一致)。
    const starts = noteStartBeats({ ...piece, notes });
    const raw: { start: number; end: number }[] = notes.map((n, i) => {
      const d = durationBeats(n);
      // 和弦尾音 startBeat 与首音相同(noteStartBeats 已处理),
      // endBeat 同样按自身时值算,才能让和弦所有声部都进入调度发声。
      return { start: starts[i], end: starts[i] + d };
    });

    // tie 链:把「终点音」voiceBeats 清零、「起点音」吃掉整链时长。
    // 配对按「时间位 + 同 midi」(slots):前位 tieStart 声部 ↔ 后位 tieEnd 声部(同 midi 才连)。
    const slots: [number, number][] = [];
    for (let i = 0; i < notes.length;) {
      const cid = notes[i].chordId;
      let j = cid ? i : i + 1;
      if (cid) while (j < notes.length && notes[j].chordId === cid) j++;
      slots.push([i, j - 1]);
      i = j;
    }
    // voiceBeats:先全部按原始时值
    const out: SchedEntry[] = notes.map((_, i) => ({
      index: i,
      staff,
      startBeat: raw[i].start,
      endBeat: raw[i].end,
      voiceBeats: raw[i].end - raw[i].start,
    }));
    // tie 链遍历:对每个 tieStart 声部,沿后位同 midi tieEnd 累加(链可能跨多段)
    for (let si = 0; si < slots.length; si++) {
      const [a0, a1] = slots[si];
      for (let ai = a0; ai <= a1; ai++) {
        if (!notes[ai].tieStart || notes[ai].midi === null) continue;
        let addBeats = 0;
        let curSi = si + 1;
        let chainMidi = notes[ai].midi;
        while (curSi < slots.length) {
          const [b0, b1] = slots[curSi];
          let matchedIdx = -1;
          for (let bi = b0; bi <= b1; bi++) {
            if (notes[bi].tieEnd && notes[bi].midi === chainMidi) { matchedIdx = bi; break; }
          }
          if (matchedIdx < 0) break;
          addBeats += out[matchedIdx].voiceBeats;
          out[matchedIdx].voiceBeats = 0;   // tieEnd 声部静默
          if (notes[matchedIdx].tieStart) {  // 链延续(同音高多段)
            curSi++;
            chainMidi = notes[matchedIdx].midi!;
          } else break;
        }
        out[ai].voiceBeats += addBeats;
      }
    }
    return out;
  }

  /** 从指定 beat 开始调度播放。playingFrom() 核心实现。 */
  private playFrom(beat: number): void {
    if (!this.piece || this.schedule.length === 0) return;
    const ctx = this.ensureCtx();
    if (ctx.state === 'suspended') void ctx.resume();

    // 清掉旧的调度与 rAF
    this.stopAllOscs();
    cancelAnimationFrame(this.rafId);

    this.startCtxTime = ctx.currentTime + 0.06;   // 60ms 前瞻缓冲
    this.startBeat = Math.max(0, Math.min(beat, this.totalBeats));
    const secPerBeat = 60 / this.bpm;
    this.originCtxTime = this.startCtxTime - this.startBeat * secPerBeat; // beat=0 对应的 ctx 时间
    this.schedCursor = 0;

    // 懒调度:只提前 ~0.5s 创建音频节点(替代把整首几百个音全部预建,
    // 避免几千个节点常驻音频图导致 headless/低配设备偶发 underrun 咔哒,同时降低点击延迟)
    this.scheduleAhead(this.startBeat);

    this.setState('playing');
    this.lastNoteIdx = -1;
    this.tickLoop(this.originCtxTime, secPerBeat);
  }

  /** 把 [当前 beat, 当前 beat + 0.5s] 窗口内的音调度进 WebAudio 图。 */
  private scheduleAhead(currentBeat: number): void {
    if (!this.piece || !this.ctx) return;
    const ctx = this.ctx;
    const secPerBeat = 60 / this.bpm;
    const lookaheadBeats = (0.5 * this.bpm) / 60;
    const windowEnd = currentBeat + lookaheadBeats;
    while (this.schedCursor < this.schedule.length) {
      const e = this.schedule[this.schedCursor];
      if (e.endBeat <= this.startBeat) { this.schedCursor++; continue; } // 起始 seek 前的音
      if (e.startBeat > windowEnd) break;
      this.schedCursor++;
      const n = this.piece[e.staff][e.index];
      if (n.midi === null || e.voiceBeats <= 0) continue; // 休止或 tie 静默段不发声
      // 该音实际起止（相对 origin）：被 seek 切开的音从 startBeat 处补发剩余部分
      const segStartBeat = Math.max(e.startBeat, this.startBeat);
      const segEndBeat = e.endBeat;
      const startCtx = this.originCtxTime + segStartBeat * secPerBeat;
      const durSec = (segEndBeat - segStartBeat) * secPerBeat;
      if (durSec <= 0.01) continue;
      this.scheduleNote(ctx, this.master, n.midi, startCtx, durSec);
    }
  }

  /** rAF 循环：对照 ctx.currentTime 算当前 beat，推进 UI 回调 */
  private tickLoop(originCtxTime: number, secPerBeat: number): void {
    const ctx = this.ctx!;
    // tick 代次:onTick 回调内若触发 seek→playFrom 会重启 tickLoop(新代次),
    // 旧 step 再 self-reschedule 时发现自己代次过期即停,避免旧 originCtxTime 残留
    // 导致 beat 永远 ≥ 循环 B 点(旧 step 用旧 origin 算 beat,跳不回 A)。
    const gen = ++this.tickGen;
    const step = () => {
      if (this.state !== 'playing' || gen !== this.tickGen) return;
      const elapsedCtx = ctx.currentTime - originCtxTime;
      // 排程用 ctx 时钟(音符 startCtx 也挂在 ctx 时钟上),提前 0.5s 补音符;
      // UI/高亮用扣掉输出延迟后的“可听拍”,与真正出声对齐。
      const beatCtx = Math.max(this.startBeat, elapsedCtx / secPerBeat);
      this.scheduleAhead(beatCtx);
      const elapsed = elapsedCtx - this.outputLatencySec();
      // beat 不低于 startBeat:playFrom 用 60ms 前瞻调度音频(startCtxTime=now+0.06),
      // 但这 60ms 窗口内 elapsed < startBeat*secPerBeat → beat < startBeat,会让 UI 高亮
      // 回退到上一个音(seek 后播放头"往回退一下")。前瞻是音频调度用的,UI 应停在 seek 位置
      // 直到音频真正开始(elapsed ≥ startBeat*secPerBeat)。
      const beat = Math.max(this.startBeat, elapsed / secPerBeat);

      // 高亮推进：检测进入新音区间
      const idx = this.noteIndexAtBeat(beat);
      if (idx !== this.lastNoteIdx && idx >= 0) {
        this.lastNoteIdx = idx;
        this.cb.onNote?.(idx);
      }

      // 结束判定
      if (beat >= this.totalBeats) {
        this.cb.onTick?.(this.totalBeats);
        this.finish();
        return;
      }
      this.cb.onTick?.(Math.min(beat, this.totalBeats));
      if (gen !== this.tickGen) return;   // onTick 内 seek 重启了 tickLoop,本代停
      this.rafId = requestAnimationFrame(step);
    };
    this.rafId = requestAnimationFrame(step);
  }

  /** 找 beat 落在哪个音区间内（返回 notes 下标；休止符区间也返回，让符头高亮随停顿移动）。
   *  区间比较带 BEAT_EPS 容忍:tuplet 累加让 endBeat 含 ~1e-16 误差,严格 < 会令
   *  beat=末音endBeat 时落空返回 -1(末音高亮丢失)。右边界用 < endBeat - EPS,
   *  与 tickLoop 的 beat>=totalBeats(snapBeat 后) 配合,末音区间能覆盖到结束。
   *  双组并行:只返回「当前活跃组」(piece.notes 指向的组)的音,另一组的高亮由 App 多卡时单独算。
   *  public:供 App 在 onTick/seek 时算当前音高亮(单一数据源 currentBeat)。 */
  noteIndexAtBeat(beat: number): number {
    const activeStaff = this.piece && this.piece.notes === this.piece.bass ? 'bass' : 'treble';
    for (const e of this.schedule) {
      if (e.staff !== activeStaff) continue;
      if (beat >= e.startBeat - BEAT_EPS && beat < e.endBeat - BEAT_EPS) return e.index;
    }
    // 落在活跃组所有区间之后(该组已播完但另一组还在播)→ 返回该组末音,保持末音高亮
    const actives = this.schedule.filter(e => e.staff === activeStaff);
    return actives.length ? actives[actives.length - 1].index : -1;
  }

  /** 找 beat 在指定组(treble/bass)落在哪个音区间。供 App 双卡模式分别高亮两组用。
   *  -1 表示该组无音或已播完且无末音可保持。 */
  noteIndexAtBeatStaff(beat: number, staff: 'treble' | 'bass'): number {
    const entries = this.schedule.filter(e => e.staff === staff);
    for (const e of entries) {
      if (beat >= e.startBeat - BEAT_EPS && beat < e.endBeat - BEAT_EPS) return e.index;
    }
    // 该组无区间匹配:beat 超过该组范围(短组播完)→ 返回 -1(清除该组高亮,不保持末音)
    return -1;
  }

  private finish(): void {
    cancelAnimationFrame(this.rafId);
    this.startBeat = 0;
    this.lastNoteIdx = -1;
    this.setState('stopped');
    this.cb.onEnd?.();
  }

  private setState(s: PlayState): void {
    this.state = s;
    this.cb.onStateChange?.(s);
  }

  // ── 公开控制 ──────────────────────────────────────

  /** 从指定 beat 开始播放(默认从头)。停止态 seek 到中段后点播放,会从 seek 处继续。 */
  play(piece: Piece, fromBeat = 0): void {
    this.piece = piece;
    this.recomputeSchedule(piece);
    this.playFrom(Math.max(0, Math.min(fromBeat, this.totalBeats)));
  }

  /** 重算 schedule / totalBeats（不重启播放）。
   *  播放中编辑音符(增删音)后调用:让 Player 持有的 schedule 与最新乐谱一致,
   *  避免 noteIndexAtBeat 返回越界 idx、播放头坐标与新音符错位。
   *  - playing 态:从「当前 beat」无缝重调度(startBeat 夹在新 totalBeats 内,
   *    若当前已超过新曲长则视作到尾 → finish)。
   *  - paused 态:只更新 schedule 与位置指针,不发声。
   *  - stopped 态:无需调用(下次 play 会重建)。 */
  rebuildSchedule(piece: Piece): void {
    this.piece = piece;
    this.recomputeSchedule(piece);
    // 当前 beat 夹在新 totalBeats 内,避免越界
    const beat = this.getCurrentBeat();
    this.startBeat = Math.max(0, Math.min(beat, this.totalBeats));
    if (this.state === 'playing') {
      // playing 态无缝重调度(沿用 seek 的"从当前 beat 继续"语义)
      this.playFrom(this.startBeat);
    } else if (this.state === 'paused') {
      // paused 态:清掉旧的待发声调度,位置指针已更新,等 resume 时用新 schedule
      this.stopAllOscs();
    }
  }

  /** 计算 schedule / totalBeats（play 与 rebuildSchedule 共用）。 */
  private recomputeSchedule(piece: Piece): void {
    this.schedule = this.computeSchedule(piece);
    // totalBeats = 两组并行播放的总长(max),吸附到小节网格(末音 endBeat 因 tuplet 累加
    // 可能有 ~1e-16 误差,会让 tickLoop 的 beat>=totalBeats 判定提前/延后)。
    const bpb = beatsPerBar(piece.time);
    const rawTotal = Math.max(
      totalBeats({ ...piece, notes: piece.treble }),
      totalBeats({ ...piece, notes: piece.bass }),
    );
    this.totalBeats = snapBeat(rawTotal, bpb);
  }

  /** seek：从指定 beat 开始（playing 态继续播，paused 态保持暂停但更新位置） */
  seek(beat: number, andPlay: boolean): void {
    if (!this.piece) return;
    if (andPlay) {
      this.playFrom(beat);
    } else {
      // 暂停态下只更新位置指针 + 清调度，不发声
      this.stopAllOscs();
      this.startBeat = Math.max(0, Math.min(beat, this.totalBeats));
      this.cb.onTick?.(this.startBeat);
    }
  }

  pause(): void {
    if (this.state !== 'playing') return;
    this.startBeat = this.getCurrentBeat();
    this.stopAllOscs();
    cancelAnimationFrame(this.rafId);
    this.setState('paused');
  }

  resume(): void {
    if (this.state !== 'paused') return;
    this.playFrom(this.startBeat);
  }

  stop(): void {
    cancelAnimationFrame(this.rafId);
    this.stopAllOscs();
    // 快速淡出 master（若有），避免咔哒
    if (this.ctx && this.master) {
      const t = this.ctx.currentTime;
      try {
        this.master.gain.cancelScheduledValues(t);
        this.master.gain.setValueAtTime(this.master.gain.value, t);
        this.master.gain.linearRampToValueAtTime(0.0001, t + 0.05);
        this.master.gain.linearRampToValueAtTime(0.9, t + 0.08);
      } catch { /* ignore */ }
    }
    this.startBeat = 0;
    this.lastNoteIdx = -1;
    this.setState('stopped');
  }

  /** 释放资源（离开练琴页等不再使用的场景）：停播放 + 关闭 AudioContext。
   *  与 stop() 区别：stop() 保留 AudioContext 供再次播放；dispose() 彻底关闭不可再用。
   *  dispose 后该 Player 实例应丢弃，不要再调 play/preview。 */
  dispose(): void {
    this.stop();
    if (this.ctx) {
      try { void this.ctx.close(); } catch { /* 已关闭 */ }
      this.ctx = null;
      this.master = undefined as unknown as GainNode;
    }
    this.waveCache.clear();
    this.noiseBuffer = null;
    this.reverbWet = null;
    this.piece = null;
    this.schedule = [];
    this.totalBeats = 0;
    this.rafId = 0;
  }

  /** 单音预览（鼠标悬停时试听） */
  preview(midi: number): void {
    const ctx = this.ensureCtx();
    if (ctx.state === 'suspended') void ctx.resume();
    const t = ctx.currentTime + 0.02;
    this.scheduleNote(ctx, this.master, midi, t, 0.4);
  }

  // ── 合成音色(算法钢琴:加法分音 + 双弦失谐 + 双段衰减 + 琴槌噪声) ──────────

  /** 按 midi 生成/复用加法合成波形:6 个非谐分音、音区滚降与高频衰减,对齐 TV buildActiveTone。 */
  private getPianoWave(ctx: AudioContext, midi: number): PeriodicWave {
    const cached = this.waveCache.get(midi);
    if (cached) return cached;
    const f0 = 440 * Math.pow(2, (midi - 69) / 12);
    const pitchNorm = Math.min(1, Math.max(0, (midi - 24) / 72));
    const inharmB = 0.00016 * Math.pow(2, (midi - 60) / 18);
    const brightness = 0.98 - 0.32 * pitchNorm;
    const real = new Float32Array(PARTIAL_COUNT + 1);
    const imag = new Float32Array(PARTIAL_COUNT + 1);
    let sum = 0;
    for (let i = 0; i < PARTIAL_COUNT; i++) {
      const n = i + 1;
      const partialFreq = f0 * n * Math.sqrt(1 + inharmB * n * n);
      if (partialFreq > 16000) continue;
      let a = PARTIAL_BASE[i] * Math.pow(brightness, n - 1);
      const hf = partialFreq / 7000;
      a /= (1 + hf * hf);
      imag[n] = a;
      sum += a;
    }
    if (sum > 0) {
      for (let i = 1; i <= PARTIAL_COUNT; i++) imag[i] /= sum;
    } else {
      imag[1] = 1;
    }
    const wave = ctx.createPeriodicWave(real, imag, { disableNormalization: true });
    this.waveCache.set(midi, wave);
    return wave;
  }

  /** 预生成 30ms 低通噪声缓冲(琴槌敲击瞬态,所有音符共用)。 */
  private getNoiseBuffer(ctx: AudioContext): AudioBuffer {
    if (this.noiseBuffer && this.noiseBuffer.sampleRate === ctx.sampleRate) return this.noiseBuffer;
    const len = Math.max(1, Math.floor(ctx.sampleRate * 0.03));
    const buf = ctx.createBuffer(1, len, ctx.sampleRate);
    const data = buf.getChannelData(0);
    let seed = 0x12345;
    let lp = 0;
    for (let i = 0; i < len; i++) {
      seed = (Math.imul(seed, 1103515245) + 12345) | 0;
      const white = (((seed >>> 8) & 0xffff) / 32768) - 1;
      lp += 0.45 * (white - lp);
      data[i] = lp;
    }
    this.noiseBuffer = buf;
    return buf;
  }

  private scheduleNote(ctx: AudioContext, master: GainNode, midi: number, start: number, dur: number): void {
    const freq = 440 * Math.pow(2, (midi - 69) / 12);
    const pitchNorm = Math.min(1, Math.max(0, (midi - 24) / 72));
    // 与 TV 相同的音区相关余振时间:低音长、高音短
    const tauSlow = Math.min(3.2, Math.max(0.45, 2.6 * Math.pow(2, -(midi - 36) / 24)));
    const tauFast = 0.11;
    const release = Math.min(0.12, Math.max(0.06, 0.12 - 0.06 * pitchNorm));
    const d = Math.max(0.02, dur);
    const attack = Math.min(0.004, d * 0.2);
    const peak = WEB_ENV_PEAK;
    const end = start + d;

    const gain = ctx.createGain();
    const g = gain.gain;
    g.setValueAtTime(0.0001, start);
    g.exponentialRampToValueAtTime(peak, start + attack);
    // 钢琴式双段衰减:前段快衰减 + 缓慢余振(替代原来图形化的恒定 sustain)
    const bodyAt = (t: number): number =>
      0.78 * Math.exp(-t / tauSlow) + 0.22 * Math.exp(-t / tauFast);
    const fractions = d > 0.30
      ? [0.05, 0.14, 0.30, 0.55, 0.80, 1.0]
      : d > 0.12 ? [0.25, 0.55, 0.85, 1.0] : [0.5, 1.0];
    let prevTime = start + attack;
    let prevVal = peak;
    for (const frac of fractions) {
      let tt = start + Math.max(attack + 0.003, d * frac);
      if (tt > end) tt = end;
      if (tt <= prevTime + 0.001) continue;
      const val = Math.max(0.0005, peak * bodyAt(tt - start));
      g.exponentialRampToValueAtTime(Math.min(prevVal, val), tt);
      prevVal = val;
      prevTime = tt;
    }
    if (prevTime < end - 0.001) {
      const val = Math.max(0.0005, peak * bodyAt(d));
      g.exponentialRampToValueAtTime(Math.min(prevVal, val), end);
    }
    g.exponentialRampToValueAtTime(0.0001, end + release);

    // 随余振衰减的亮度:低通截止从明亮缓慢收暗(高次分音先消失,接近钢琴本色)
    const filter = ctx.createBiquadFilter();
    filter.type = 'lowpass';
    filter.Q.value = 0.5;
    const cutoffStart = Math.min(10500, Math.max(3800, 2600 + freq * 9));
    const cutoffEnd = Math.max(1000, cutoffStart * 0.42);
    filter.frequency.setValueAtTime(cutoffStart, start);
    filter.frequency.exponentialRampToValueAtTime(cutoffEnd, end + release + 0.02);
    gain.connect(filter);
    filter.connect(master);

    // 双弦轻微失谐(±2.5 cents):产生自然拍频,不再是单一电子振荡器
    const wave = this.getPianoWave(ctx, midi);
    const oscA = ctx.createOscillator();
    oscA.setPeriodicWave(wave);
    oscA.frequency.value = freq;
    oscA.detune.value = STRING_DETUNE_CENTS;
    oscA.connect(gain);
    oscA.start(start);
    oscA.stop(end + release + 0.02);

    const oscB = ctx.createOscillator();
    oscB.setPeriodicWave(wave);
    oscB.frequency.value = freq;
    oscB.detune.value = -STRING_DETUNE_CENTS;
    oscB.connect(gain);
    oscB.start(start);
    oscB.stop(end + release + 0.02);

    const endAt = end + release + 0.02;
    const entry = { osc: oscA as AudioScheduledSourceNode, gain, endAt };
    this.activeOscs.push(entry);
    oscA.onended = () => {
      const k = this.activeOscs.indexOf(entry);
      if (k >= 0) this.activeOscs.splice(k, 1);
    };
    // oscB 不单独跟踪（随 gain 一起淡出）

    // 琴槌敲击瞬态:极短低通噪声(约 9ms)
    const noiseSrc = ctx.createBufferSource();
    noiseSrc.buffer = this.getNoiseBuffer(ctx);
    const nGain = ctx.createGain();
    const ng = nGain.gain;
    ng.setValueAtTime(0.0001, start);
    ng.exponentialRampToValueAtTime(HAMMER_NOISE_AMP, start + 0.001);
    ng.exponentialRampToValueAtTime(0.0001, start + 0.009);
    noiseSrc.connect(nGain);
    nGain.connect(master);
    noiseSrc.start(start);
    noiseSrc.stop(start + 0.02);
    const noiseEntry = { osc: noiseSrc as AudioScheduledSourceNode, gain: nGain, endAt: start + 0.02 };
    this.activeOscs.push(noiseEntry);
    noiseSrc.onended = () => {
      const k = this.activeOscs.indexOf(noiseEntry);
      if (k >= 0) this.activeOscs.splice(k, 1);
    };
  }

  private stopAllOscs(): void {
    const ctx = this.ctx;
    if (!ctx) return;
    const now = ctx.currentTime;
    for (const e of this.activeOscs) {
      try {
        e.gain.gain.cancelScheduledValues(now);
        e.gain.gain.setValueAtTime(Math.max(e.gain.gain.value, 0.0001), now);
        e.gain.gain.exponentialRampToValueAtTime(0.0001, now + 0.03);
        e.osc.stop(now + 0.04);
      } catch { /* already stopped */ }
    }
    this.activeOscs = [];
    // 清掉混响尾音(暂停/重播时不要残留上一段的 room tail)
    if (this.reverbWet) {
      try {
        const w = this.reverbWet.gain;
        w.cancelScheduledValues(now);
        w.setValueAtTime(w.value, now);
        w.linearRampToValueAtTime(0.0001, now + 0.04);
        w.linearRampToValueAtTime(REVERB_WET_LEVEL, now + 0.12);
      } catch { /* ignore */ }
    }
  }
}
