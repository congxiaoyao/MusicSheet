package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.core.model.Accidental
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeySig
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.theory.noteToJianpu

// 指法映射 —— 移植自 Web fingering.ts
// 键盘高亮和瀑布定位共用。highlightMidi 把乐谱真实 midi 按指法模式映射成"应高亮的键 midi"。

/** 中央 C 的 MIDI 值 */
const val CENTER_C = 60

/** 白键音级集合(pitch class,C=0) */
private val WHITE_PCS = intArrayOf(0, 2, 4, 5, 7, 9, 11)

/** 指法模式:follow=原调指法(真实音高);cfixed=移调指法(C调全白键) */
enum class FingeringMode { FOLLOW, CFIXED }

/** 从基准白键出发偏移 n 个白键后的 midi(n 可负) */
fun whiteKeyOffset(baseWhiteMidi: Int, n: Int): Int {
    val basePc = ((baseWhiteMidi % 12) + 12) % 12
    val baseIdx = WHITE_PCS.indexOf(basePc)
    val baseOctave = baseWhiteMidi / 12
    val total = baseIdx + n
    val octave = baseOctave + Math.floorDiv(total, 7)
    val idx = ((total % 7) + 7) % 7
    return octave * 12 + WHITE_PCS[idx]
}

/**
 * 把乐谱音按指法模式映射成应高亮的键 midi。
 * - follow:原音高
 * - cfixed:简谱唱名映射回 C 调指法位置(同音级,保持八度点,升号→+1/降号→-1)
 * 返回 null 表示不可映射(休止或映射失败)。
 */
fun highlightMidi(note: Note, key: KeySig, fingering: FingeringMode): Int? {
    if (note.midi == null) return null
    if (fingering == FingeringMode.FOLLOW) return note.midi
    val g = noteToJianpu(note, key) ?: return null
    if (g.digit == 0) return null
    var m = whiteKeyOffset(CENTER_C, g.digit - 1)
    m += g.octaveDots * 12
    if (g.accidental == Accidental.SHARP) m += 1
    else if (g.accidental == Accidental.FLAT) m -= 1
    return m
}

/**
 * MIDI 键盘实时按下的音 → 屏幕键盘应高亮的键 midi。
 * 与播放高亮共用同一套指法映射:follow 原样;cfixed 映射到 C 调键位(配合电钢琴移调)。
 */
fun mapPressedMidis(rawMidis: Set<Int>, key: KeySig, fingering: FingeringMode): Set<Int> {
    if (rawMidis.isEmpty()) return emptySet()
    val out = HashSet<Int>(rawMidis.size)
    for (raw in rawMidis) {
        val mapped = highlightMidi(Note(raw, DurationValue.QUARTER), key, fingering) ?: raw
        out.add(mapped)
    }
    return out
}
