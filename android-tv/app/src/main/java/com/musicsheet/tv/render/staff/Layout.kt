package com.musicsheet.tv.render.staff

import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.core.model.measureOfBeat
import com.musicsheet.tv.core.model.noteStartBeats
import com.musicsheet.tv.core.model.totalBeats
import com.musicsheet.tv.core.model.durationBeats
import com.musicsheet.tv.core.model.noteValueBeats
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.theory.resolvePitch
import com.musicsheet.tv.render.glyph.advanceSS

// 共享布局:统一坐标系 —— 移植自 Web layout.ts
// 五线谱与简谱共用同一套 x 坐标与小节线。

/** 单系统布局结果(一个谱表行:treble 或 bass) */
data class Layout(
    val width: Double,
    val height: Double,
    val fontSize: Double,
    val staffSpace: Double,
    val staffTop: Double,
    val staffBottom: Double,
    val bottomLineY: Double,
    /** SVG viewBox 的 y 起点(0 或负值):极端高音时顶部向上扩展 */
    val viewBoxYOffset: Double,
    val contentLeft: Double,
    val contentRight: Double,
    val contentWidth: Double,
    val staffLeftX: Double,
    val clefX: Double,
    val keyStartX: Double,
    val timeSigX: Double,
    val hasKey: Boolean,
    val barLines: List<Double>,
    /** 每个音符的中心 x */
    val noteX: List<Double>,
    /** 每个音符的格子宽度 */
    val noteSlotW: List<Double>,
    val noteHeadHalf: Double,
    val isFull: Boolean,
    val jianpuTop: Double,
    val jianpuBaseline: Double,
    val jianpuBottom: Double,
)

// ── 几何常量(对齐 layout.ts:64-115) ────────────────────────────
// SMuFL:1 em(font-size) = 4 staff space。字号减半(原 92)等比缩放缓解短时值横向拥挤。
const val FONT = 46.0
const val SS = FONT / 4.0   // = 23,真实 staff space(线间距)

private const val NOTE_PAD = 0.5 * SS
val NOTE_HEAD_HALF = advanceSS("noteheadBlack") / 2 * SS + NOTE_PAD
val NOTE_INK_HALF = advanceSS("noteheadBlack") * 0.497 * SS + 1.5
private val FINAL_BAR_INSET = (0.75 + 0.16 / 2) * SS
const val PAD_LEFT = 8.0
private const val PAD_RIGHT = 12.0
const val STAFF_TOP_EDIT = 75.0
const val STAFF_TOP_PRACTICE = 60.0
private val JIANPU_GAP = 34.5
private val CLEF_W = 3.0 * SS
private val KEY_PER_GLYPH = 0.95 * SS
private val KEY_GAP = 0.5 * SS
private val KEY_TO_TIMESIG = 0.35 * SS
private val TIMESIG_W = 1.8 * SS
private val GAP_AFTER_PREFIX = 0.5 * SS
private val CLEF_GAP = 0.92 * SS
private const val JIANPU_HEIGHT = 74.0

private val SLOT_MIN: Map<DurationValue, Double> = mapOf(
    DurationValue.WHOLE to 6.0, DurationValue.HALF to 4.2, DurationValue.QUARTER to 3.2,
    DurationValue.EIGHTH to 2.8, DurationValue.SIXTEENTH to 2.7, DurationValue.THIRTYSECOND to 2.6,
)

/** step → y 坐标(1 step = 半个线距 = staffSpace/2) */
fun stepToY(step: Int, bottomLineY: Double, staffSpace: Double): Double =
    bottomLineY - step * staffSpace / 2.0

/**
 * 计算单系统布局。移植自 computeLayout(layout.ts:117-246)。
 * TV 版简化:去掉了编辑态的 nextSlot/hover/chordAnchor(只读渲染)。
 */
fun computeLayout(
    piece: Piece,
    containerWidth: Double,
    staffTopOverride: Double = STAFF_TOP_PRACTICE,
): Layout {
    val fontSize = FONT
    val staffSpace = SS
    val width = maxOf(containerWidth, 1056.0)

    val staffTop = staffTopOverride
    val bottomLineY = staffTop + 4 * staffSpace
    val staffBottom = bottomLineY

    val keyCount = maxOf(piece.key.sharps.size, piece.key.flats.size)
    val keyW = if (keyCount > 0) keyCount * KEY_PER_GLYPH else 0.0
    val keyToTime = if (keyCount > 0) KEY_TO_TIMESIG else KEY_GAP
    val prefixW = CLEF_GAP + CLEF_W + keyW + keyToTime + TIMESIG_W

    val contentLeft = PAD_LEFT + prefixW + GAP_AFTER_PREFIX
    val contentRight = width - PAD_RIGHT
    val contentWidth = contentRight - contentLeft
    val bpb = beatsPerBar(piece.time)

    val clefX = PAD_LEFT + CLEF_GAP + CLEF_W / 2
    val keyStartX = PAD_LEFT + CLEF_GAP + CLEF_W + KEY_GAP
    val timeSigX = PAD_LEFT + CLEF_GAP + CLEF_W + keyW + keyToTime + TIMESIG_W / 2

    val measures = piece.measureCount
    val barWidth = (contentWidth - FINAL_BAR_INSET) / measures
    val barLines = List(measures + 1) { contentLeft + it * barWidth }

    val starts = noteStartBeats(piece)
    val noteX = ArrayList<Double>(piece.notes.size)
    val noteSlotW = ArrayList<Double>(piece.notes.size)
    for (i in piece.notes.indices) {
        val startBeat = starts[i]
        val barIdx = minOf(measureOfBeat(startBeat, bpb), measures - 1)
        val (x, slotW) = positionInBar(piece.notes, startBeat, barIdx, barWidth, bpb, i, barLines)
        noteX.add(x)
        noteSlotW.add(slotW)
    }

    val jianpuTop0 = staffBottom + JIANPU_GAP
    val baseHeight = jianpuTop0 + JIANPU_HEIGHT + 20

    // 动态高度:按实际音域扩展顶部(高音加线)+ 底部(低音加线让简谱下移)
    val headHalf = advanceSS("noteheadBlack") / 2 * staffSpace
    val pad = 2 * staffSpace
    val steps = piece.notes.mapNotNull { n ->
        if (n.midi != null) resolvePitch(n.midi, piece.clef, piece.key, n.accidental).step else null
    }
    val maxStep = if (steps.isNotEmpty()) steps.max() else 8
    val minStep = if (steps.isNotEmpty()) steps.min() else 0
    val topNoteY = bottomLineY - maxStep * staffSpace / 2
    var viewBoxYOffset = 0.0
    if (topNoteY - headHalf - pad < 0) {
        viewBoxYOffset = kotlin.math.ceil(pad + headHalf - topNoteY)
    }
    val lowLedgerStep = if (minStep < 0) (if (minStep % 2 == 0) minStep else minStep - 1) else null
    val lowLedgerY = if (lowLedgerStep != null) bottomLineY - lowLedgerStep * staffSpace / 2 else staffBottom
    var dynamicJianpuTop = jianpuTop0
    if (lowLedgerStep != null && lowLedgerY + pad > staffBottom) {
        dynamicJianpuTop = lowLedgerY + pad
    }
    // 简谱区域高度:单音默认。TV 版简化简谱渲染(只做数字+八度点,不做多声部占高精算)
    val needHalf = 37.0
    val dynamicJianpuBaseline = dynamicJianpuTop + needHalf
    val dynamicJianpuBottom = dynamicJianpuTop + needHalf * 2
    val height = baseHeight + viewBoxYOffset + (dynamicJianpuTop - jianpuTop0) + (needHalf * 2 - JIANPU_HEIGHT)

    val totalNow = totalBeats(piece)
    val capBeats = bpb * measures
    val isFull = totalNow >= capBeats - 1e-6

    return Layout(
        width, height, fontSize, staffSpace,
        staffTop, staffBottom, bottomLineY, viewBoxYOffset,
        contentLeft, contentRight, contentWidth, PAD_LEFT,
        clefX, keyStartX, timeSigX, keyCount > 0,
        barLines, noteX, noteSlotW, NOTE_HEAD_HALF, isFull,
        dynamicJianpuTop, dynamicJianpuBaseline, dynamicJianpuBottom,
    )
}

/** 把某个音符放进它所在的小节:符头锚定「拍位起点 + 符头半宽」。移植自 positionInBar。 */
private fun positionInBar(
    notes: List<com.musicsheet.tv.core.model.Note>,
    startBeat: Double, barIdx: Int, barWidth: Double, bpb: Double,
    noteIdx: Int, barLines: List<Double>,
): Pair<Double, Double> {
    val note = notes[noteIdx]
    val dur = durationBeats(note)
    val rawBeatInBar = startBeat - barIdx * bpb
    val beatInBar = minOf(maxOf(0.0, rawBeatInBar), maxOf(0.0, bpb - dur))
    val slotW = slotWidthFor(note.duration, bpb, barWidth)
    val roomToBarEnd = barWidth * (1 - beatInBar / bpb) - NOTE_INK_HALF
    val offset = minOf(NOTE_HEAD_HALF, roomToBarEnd)
    val x = barLines[barIdx] + beatInBar / bpb * barWidth + offset
    return x to slotW
}

private fun slotWidthFor(duration: DurationValue, bpb: Double, barWidth: Double): Double {
    val ratio = noteValueBeats(duration, false) / bpb
    val minW = (SLOT_MIN[duration] ?: 3.2) * SS
    return maxOf(barWidth * ratio, minW)
}
