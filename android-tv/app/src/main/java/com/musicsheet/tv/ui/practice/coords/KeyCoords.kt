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

/** 88 键钢琴的白键数(A0..C8)。键数封顶值。 */
private const val MAX_WHITE = 52
/** 88 键 MIDI 边界(A0=21, C8=108)。 */
private const val PIANO_LOW = 21
private const val PIANO_HIGH = 108

/**
 * 【P0-1】按容器宽度把键盘"铺满"—— 严格移植 Web keyboard.ts applyKeyWidth(L388-416)。
 *
 * Web 的真实行为:`computeAutoRange`(= whiteKeyRange)只是**初始建议值**,
 * buildKeyboard 在 rAF 后一定会调 applyKeyWidth(whiteW) 用容器宽重算 range,使键盘铺满容器。
 * 之前 Android 只用 computeAutoRange 就定死 range → 键盘比容器窄一大截(左右留白),
 * 且 midiToX 依赖同一 range → 方块横轴与 Web 全不一致。
 *
 * 算法:
 * 1. 期望键数 = ceil(容器宽 / 键宽);> 52 则封顶 52(全 88 键)。
 * 2. 以 CENTER_C 为中心对称展开:half = floor((n-1)/2),low = offset(C4, -half),high = offset(C4, n-1-half)。
 * 3. clamp 到 [21,108],撞边界向另一侧补齐键数。
 *
 * @param containerWidthPx 键区容器宽(px);<=0 时退回 [fallback]
 * @param whiteW 白键宽(px)
 * @param fallback 容器宽不可用时的兜底 range(一般传 computeAutoRange 的结果)
 */
fun fitKeyRange(containerWidthPx: Float, whiteW: Float, fallback: KeyRange): KeyRange {
    if (containerWidthPx <= 0f || whiteW <= 0f) return fallback
    var whiteCount = kotlin.math.ceil(containerWidthPx / whiteW).toInt().coerceAtLeast(1)
    if (whiteCount > MAX_WHITE) whiteCount = MAX_WHITE
    val half = (whiteCount - 1) / 2
    var low = whiteKeyOffset(CENTER_C, -half)
    var high = whiteKeyOffset(CENTER_C, whiteCount - 1 - half)
    if (low < PIANO_LOW) {
        low = PIANO_LOW
        high = whiteKeyOffset(low, whiteCount - 1)
        if (high > PIANO_HIGH) high = PIANO_HIGH
    } else if (high > PIANO_HIGH) {
        high = PIANO_HIGH
        low = whiteKeyOffset(high, -(whiteCount - 1))
        if (low < PIANO_LOW) low = PIANO_LOW
    }
    return KeyRange(low, high)
}
