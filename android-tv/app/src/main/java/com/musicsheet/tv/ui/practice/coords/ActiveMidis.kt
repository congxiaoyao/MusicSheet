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

/** 活跃音(midi + 手) */
data class ActiveNote(val midi: Int, val hand: Char)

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

/** 和弦扩展:同 chordId 的音都收集 */
fun collectChordMidis(notes: List<Note>, idx: Int): List<Int> {
    if (idx < 0 || idx >= notes.size) return emptyList()
    val head = notes[idx]
    if (head.midi == null) return emptyList()
    if (head.chordId == null) return listOf(head.midi)
    val out = mutableListOf<Int>()
    for (n in notes) {
        if (n.chordId == head.chordId && n.midi != null) out.add(n.midi)
    }
    return out
}

/** controller 每帧算当前正在响的原始 midi 集合(带左右手) */
fun computeActiveMidis(
    beat: Double,
    staffs: List<ActiveStaffInput>,
    handFilter: Char,  // 'B'(both) / 'R' / 'L'
): List<ActiveNote> {
    val out = mutableListOf<ActiveNote>()
    for (st in staffs) {
        if (handFilter != 'B' && st.hand != handFilter) continue
        val idx = noteIndexAtBeat(beat, st.starts, st.notes)
        for (midi in collectChordMidis(st.notes, idx)) {
            out.add(ActiveNote(midi, st.hand))
        }
    }
    return out
}
