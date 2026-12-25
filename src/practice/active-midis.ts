// active-midis —— 从 beat + 两组谱表算「当前正在响的原始 midi 集合」纯函数。
//
// 来源:playback-card.ts:377-397 的 computeActiveMidis 抽出，去掉 getView()/highlightMidi 耦合，
// 改成接收 beat + treble/bass 两组调度，返回原始 midi（不做指法映射——指法映射是键盘组件内部职责）。
// 蓝本:practice-demo.ts:80-115（已是 beat 入参 + 带 hand + 含和弦扩展），抽成独立模块供 controller 复用。
//
// 设计文档:docs/PracticeApp与顶栏节拍器设计.md §2.4。
// 关键:和弦各声部与首音共享同一 startBeat，逐音按 [start, start+dur) 判定即可全部命中；
// 不能按 chordId 全局扫描整组 notes（曲谱可能在不同小节/时间位复用同一 chordId → 跨组串音）。

import { Note, durationBeats } from '../core/types';
import { BEAT_EPS } from '../core/model';
import { ActiveNote } from './keyboard';

/** 一组谱表（treble 或 bass）的播放调度：音符 + 预算的整曲绝对起始拍 + 左右手标识。
 *  starts 由 controller 用 noteStartBeats(rangeToPiece(...)) 算好传入。 */
export interface ActiveStaff {
  notes: Note[];
  starts: number[];
  hand: 'R' | 'L';
}

/** 算 beat 落在哪个音（数组内局部 idx）。返回 -1 = 该 beat 不在任何音发声区间内。
 *  复刻 score-sheet.ts / practice-demo.ts 的 noteIndexAtBeat：
 *  找最后一个 startBeat ≤ beat 且 beat 仍在 [start, start+dur) 内的音。 */
export function noteIndexAtBeat(beat: number, starts: number[], notes: Note[]): number {
  if (starts.length === 0) return -1;
  for (let i = 0; i < starts.length; i++) {
    if (starts[i] > beat + BEAT_EPS) break;
    const dur = durationBeats(notes[i]);
    if (beat < starts[i] + dur - BEAT_EPS) return i;
  }
  return -1;
}

/** 和弦扩展：返回与 head 同一「时间位」的和弦音 midi。
 *  传入 head 音的 idx（及可选 starts 预算起始拍）：若是和弦首音（有 chordId），返回同组非休止音的 midi；
 *  否则只返回 head 自己。idx 越界或 head 是休止符（midi===null）返回空。
 *  ⚠ 不能只按 `n.chordId === head.chordId` 扫描整组 notes —— 曲谱数据可能在不同小节/时间位
 *  重复使用同一 chordId，那样会把别的时间位的音也收进来（键盘多亮/错亮）。这里限定在：
 *   - 有 starts：同 chordId 且起始拍与 head 相同（误差内）→ 精确的时间位分组；
 *   - 无 starts：只取连续相邻的同 chordId 组（与 model.chordGroups 的时隙分组一致）。 */
export function collectChordMidis(notes: Note[], idx: number, starts?: number[]): number[] {
  if (idx < 0 || idx >= notes.length) return [];
  const head = notes[idx];
  if (head.midi === null) return [];
  if (!head.chordId) return [head.midi];
  const out: number[] = [];
  if (starts && starts.length === notes.length) {
    const headStart = starts[idx];
    for (let i = 0; i < notes.length; i++) {
      const n = notes[i];
      if (n.midi === null || n.chordId !== head.chordId) continue;
      if (Math.abs(starts[i] - headStart) > BEAT_EPS) continue;
      out.push(n.midi);
    }
    return out;
  }
  let l = idx;
  while (l > 0 && notes[l - 1].chordId === head.chordId) l--;
  let r = idx;
  while (r + 1 < notes.length && notes[r + 1].chordId === head.chordId) r++;
  for (let i = l; i <= r; i++) {
    const n = notes[i];
    if (n.midi !== null) out.push(n.midi);
  }
  return out;
}

/** controller 每帧算当前正在响的原始 midi 集合（带左右手标识）。
 *  与 waterfall 的 active 判定同源：逐音检查 beat ∈ [start, start+duration)（含 BEAT_EPS 边界容差）。
 *  不再走「noteIndexAtBeat 取单个 head → 同 chordId 全局扫描」：和弦各声部共享 startBeat，
 *  逐音判定自然全部命中；同时天然免疫重复 chordId 跨时间位串组、同拍/重叠音漏亮等问题。
 *  handFilter 过滤单手隔离：'both' 收两只手，'R'/'L' 只收那只手。
 *  返回的 midi 是原始音高（未做指法映射），交给键盘后键盘内部按 fingering 模式映射点灯。
 *  空区间/休止符/越界都安全返回空数组。 */
export function computeActiveMidis(
  beat: number,
  staffs: ActiveStaff[],
  handFilter: 'both' | 'R' | 'L',
): ActiveNote[] {
  const out: ActiveNote[] = [];
  for (const st of staffs) {
    if (handFilter !== 'both' && st.hand !== handFilter) continue;
    const n = Math.min(st.starts.length, st.notes.length);
    for (let i = 0; i < n; i++) {
      const note = st.notes[i];
      if (note.midi === null) continue;
      const start = st.starts[i];
      const dur = durationBeats(note);
      if (beat >= start - BEAT_EPS && beat < start + dur - BEAT_EPS) {
        out.push({ midi: note.midi, hand: st.hand });
      }
    }
  }
  return out;
}
