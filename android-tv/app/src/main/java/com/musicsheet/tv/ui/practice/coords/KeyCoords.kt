package com.musicsheet.tv.ui.practice.coords

// 公共坐标纯函数 —— 钢琴键盘与瀑布下落方块的共同基准。
// 移植自 Web key-coords.ts。纯数学,零 UI 依赖。
// 核心不变量:方块横轴 = 键盘位置,两者用同一套 midiToX/noteWidth,必然对齐。

/** 白键音级集合(pitch class,C=0)。C D E F G A B */
private val WHITE_PCS = setOf(0, 2, 4, 5, 7, 9, 11)

/** 键盘音域范围(low/high 均为 MIDI 音符号,含两端) */
data class KeyRange(val low: Int, val high: Int)

/** 该 midi 是否白键(按 pitch class,C=0) */
fun isWhite(midi: Int): Boolean = ((midi % 12 + 12) % 12) in WHITE_PCS

/** 该 midi 是否黑键 */
fun isBlack(midi: Int): Boolean = !isWhite(midi)

/** 该音域下的白键 midi 序列(从 low 到 high,含两端,只取白键) */
fun whiteKeys(range: KeyRange): List<Int> {
    val out = mutableListOf<Int>()
    for (m in range.low..range.high) if (isWhite(m)) out.add(m)
    return out
}

/** 该音域下的黑键 midi 序列(每个黑键的左侧白键右沿定位) */
fun blackKeys(range: KeyRange): List<Int> {
    val out = mutableListOf<Int>()
    for (w in whiteKeys(range)) {
        if (w + 1 <= range.high && isBlack(w + 1)) out.add(w + 1)
    }
    return out
}

/** 某 midi 在白键序列中的索引(0-based);非白键返回 -1 */
private fun whiteIdx(midi: Int, range: KeyRange): Int = whiteKeys(range).indexOf(midi)

/**
 * midi → 键盘中心的横坐标(px),相对键区左边缘。
 *  - 白键:自身中心 = (whiteIdx + 0.5) × whiteW
 *  - 黑键:左侧白键右沿(两白键交界)= (whiteIdx(midi-1) + 1) × whiteW  ★关键不变量
 */
fun midiToX(midi: Int, range: KeyRange, whiteW: Float): Float {
    if (isWhite(midi)) {
        return (whiteIdx(midi, range) + 0.5f) * whiteW
    }
    return (whiteIdx(midi - 1, range) + 1) * whiteW
}

/** 某 midi 的方块宽度(px):白键→whiteW,黑键→whiteW×0.6 */
fun noteWidth(midi: Int, whiteW: Float): Float = if (isWhite(midi)) whiteW else whiteW * 0.6f

/** 黑键宽度(px)= 白键宽 × 0.6 */
fun blackKeyWidth(whiteW: Float): Float = whiteW * 0.6f

/** 音域宽度(px)= 白键数 × whiteW */
fun rangeWidth(range: KeyRange, whiteW: Float): Float = whiteKeys(range).size * whiteW

/**
 * 根据曲谱音符自动算键盘音域。
 * 移植自 keyboard.ts computeAutoRange:treble+bass 白键范围并集,居中 C4(MIDI 60)。
 */
fun computeAutoRange(midiNotes: Collection<Int>): KeyRange {
    if (midiNotes.isEmpty()) {
        // 默认 C3-C6(24 白键,覆盖常见曲谱)
        return KeyRange(48, 84)
    }
    val whiteNotes = midiNotes.filter { isWhite(it) }
    val blacks = midiNotes.filter { isBlack(it) }
    // 黑键的左侧白键也要纳入
    val allWhiteMidi = (whiteNotes + blacks.map { it - 1 }).toSet()
    val minWhite = allWhiteMidi.min()
    val maxWhite = allWhiteMidi.max()
    // 以 C4(60)为中心对称扩展,clamp [21,108]
    val center = 60
    var low = minWhite
    var high = maxWhite
    // 对称扩展到 center 两侧
    val below = center - low
    val above = high - center
    val span = maxOf(below, above)
    // 对齐到白键边界(C 系列)
    low = alignToWhite(center - span)
    high = alignToWhite(center + span)
    // clamp 到 MIDI 范围
    low = low.coerceIn(21, 96)
    high = high.coerceIn(36, 108)
    if (low > high) low = high - 12
    return KeyRange(low, high)
}

/** 把 midi 对齐到最近的 ≤ 自身的白键 */
private fun alignToWhite(midi: Int): Int {
    var m = midi
    while (!isWhite(m) && m > 0) m--
    return m
}
