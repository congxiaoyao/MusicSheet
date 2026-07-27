package com.musicsheet.tv.ui.practice.coords

// 公共坐标纯函数 —— 钢琴键盘与瀑布下落方块的共同基准。
// 移植自 Web key-coords.ts。纯数学,零 UI 依赖。
// 核心不变量:方块横轴 = 键盘位置,两者用同一套 midiToX/noteWidth,必然对齐。

/** 白键音级集合(pitch class,C=0)。C D E F G A B */
private val WHITE_PCS = setOf(0, 2, 4, 5, 7, 9, 11)

/**
 * 【调试】方块/琴键像素对齐辅助开关。
 * true 时:键盘在每个白键中心画品红竖线,Waterfall 在同坐标画青色竖线。
 * 截图后像素比对「键盘中心线(品红) / 方块中心线(青) / 方块实体」三者是否重合,
 * 精确定位水平偏移来源。定位并修正后改回 false。
 */
const val DEBUG_ALIGN = false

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
 * 严格移植自 keyboard.ts whiteKeyRange:以 CENTER_C(60) 为中心,MIN_WING=7 下限,
 * 按 ceil((maxMidi-60)/1.75)+1 / ceil((60-minMidi)/1.75)+1 非对称需求取最大 wing(对称展开),
 * 首尾白键 = whiteKeyOffset(60, ∓wing)。这样键盘 range 与 Web 完全一致,
 * 且方块 midiToX 依赖同一 range,保证键盘/方块对齐基准与 Web 相同。
 */
fun computeAutoRange(midiNotes: Collection<Int>): KeyRange {
    val minWing = 7
    var needAbove = minWing
    var needBelow = minWing
    if (midiNotes.isNotEmpty()) {
        val maxMidi = midiNotes.max()
        val minMidi = midiNotes.min()
        needAbove = maxOf(needAbove, kotlin.math.ceil((maxMidi - CENTER_C) / 1.75).toInt() + 1)
        needBelow = maxOf(needBelow, kotlin.math.ceil((CENTER_C - minMidi) / 1.75).toInt() + 1)
    }
    val wing = maxOf(needAbove, needBelow)
    val low = whiteKeyOffset(CENTER_C, -wing)
    val high = whiteKeyOffset(CENTER_C, wing)
    return KeyRange(low, high)
}
