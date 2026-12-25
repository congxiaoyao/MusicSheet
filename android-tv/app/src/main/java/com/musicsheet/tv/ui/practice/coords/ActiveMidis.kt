package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.core.model.BEAT_EPS
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.durationBeats

// active-midis —— 从 beat + 两组谱表算「当前正在响的原始 midi 集合」纯函数。
// 移植自 Web active-midis.ts。键盘高亮与瀑布命中共享同一区间 [start, start+dur)。
//
// 关键不变量:命中区间 [beat, beat+duration) 与瀑布命中区间完全相同,保证键盘与瀑布同时亮。

/** 一组谱表(treble/bass)的播放调度 */
data class ActiveStaffInput(
    val notes: List<Note>,
    val starts: List<Double>,
    val hand: Char,  // 'R' 或 'L'
)

/** 活跃音(midi + 手 + 原始 Note；键盘指法映射必须用每个音自己的 accidental/chord 信息) */
data class ActiveNote(val midi: Int, val hand: Char, val note: Note)

/** 算 beat 落在哪个音(数组内局部 idx)。-1 = 不在任何音发声区间内。 */
fun noteIndexAtBeat(beat: Double, starts: List<Double>, notes: List<Note>): Int {
    if (starts.isEmpty()) return -1
    for (i in starts.indices) {
        if (starts[i] > beat + BEAT_EPS) break
        val dur = durationBeats(notes[i])
        if (beat < starts[i] + dur - BEAT_EPS) return i
    }
    return -1
}

/** 和弦扩展:返回与 head 同一「时间位」的和弦音。
 *  不能只按 `n.chordId == head.chordId` 扫描整组 notes —— 曲谱可能在不同小节/时间位复用同一
 *  chordId(如每小节都从 c1/c2 重新编号),那会把别的时间位的音也收进来。
 *  传入 starts 时限定同 chordId 且起始拍相同;未传时只取紧邻的连续同 chordId 组(对齐 Web /
 *  model.chordGroups 的时隙分组)。 */
fun collectChordNotes(notes: List<Note>, idx: Int, starts: List<Double>? = null): List<Note> {
    if (idx < 0 || idx >= notes.size) return emptyList()
    val head = notes[idx]
    if (head.midi == null) return emptyList()
    if (head.chordId == null) return listOf(head)
    val out = mutableListOf<Note>()
    if (starts != null && starts.size == notes.size) {
        val headStart = starts[idx]
        for (i in notes.indices) {
            val n = notes[i]
            if (n.chordId == head.chordId && n.midi != null && kotlin.math.abs(starts[i] - headStart) <= BEAT_EPS) {
                out.add(n)
            }
        }
        return out
    }
    var l = idx
    while (l > 0 && notes[l - 1].chordId == head.chordId) l--
    var r = idx
    while (r + 1 < notes.size && notes[r + 1].chordId == head.chordId) r++
    for (i in l..r) {
        val n = notes[i]
        if (n.midi != null) out.add(n)
    }
    return out
}

/** 和弦扩展:返回同时间位和弦音的 midi(见 [collectChordNotes]) */
fun collectChordMidis(notes: List<Note>, idx: Int, starts: List<Double>? = null): List<Int> =
    collectChordNotes(notes, idx, starts).mapNotNull { it.midi }

/** controller 每帧算当前正在响的原始 midi 集合(带左右手) */
fun computeActiveMidis(
    beat: Double,
    staffs: List<ActiveStaffInput>,
    handFilter: Char,  // 'B'(both) / 'R' / 'L'
): List<ActiveNote> {
    val out = mutableListOf<ActiveNote>()
    for (st in staffs) {
        if (handFilter != 'B' && st.hand != handFilter) continue
        val n = minOf(st.starts.size, st.notes.size)
        for (i in 0 until n) {
            val note = st.notes[i]
            val midi = note.midi ?: continue
            val start = st.starts[i]
            if (start > beat + BEAT_EPS) break
            val dur = durationBeats(note)
            // 必须和 Waterfall active 判定同源：dist <= 0 && dist > -duration
            // 等价于 beat ∈ [start, start + duration)。不能只取第一个 noteIndexAtBeat，
            // 因为同拍/重叠音未必都有同一个 chordId，逐音扫描才能保证方块到键盘就亮。
            if (beat >= start - BEAT_EPS && beat < start + dur - BEAT_EPS) {
                out.add(ActiveNote(midi, st.hand, note))
            }
        }
    }
    return out
}
