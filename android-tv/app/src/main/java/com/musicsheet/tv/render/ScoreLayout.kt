package com.musicsheet.tv.render

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.render.staff.Layout
import com.musicsheet.tv.render.staff.STAFF_TOP_PRACTICE
import com.musicsheet.tv.render.staff.computeLayout

// 多系统(多行)排版 —— 移植自 Web score-sheet.ts planSystems / renderScore
// 把整曲按密度贪心装箱成多行(系统),每行渲染一个 Piece 窗口。

/** 密度预设 */
enum class Density(val minBarW: Double, val noteWFactor: Double, val shortBonus: Double) {
    COMPACT(100.0, 12.0, 50.0),
    NORMAL(150.0, 24.0, 80.0),
    LOOSE(200.0, 34.0, 120.0),
}

/** 单个系统(一行)的几何与数据 */
data class SystemGeom(
    val startMeasure: Int,
    val measureCount: Int,
    val treblePiece: Piece,
    val bassPiece: Piece,
    val trebleLayout: Layout,
    val bassLayout: Layout,
    val yTop: Double,
    val height: Double,
    val staffTopY: Double,
    val staffBotY: Double,
    val beatStart: Double,
    val beatEnd: Double,
    /** bass 组在行内的绘制偏移(对齐 Web bassTranslateY):= treble.staffBottom + staffGap - bass.staffTop。
     *  ScoreSheet 用 sys.yTop + bassTranslateY 定位 bass 组。原 systemGap(含简谱区的错误基准)已废弃。 */
    val bassTranslateY: Double = 0.0,
    /** 该行各小节的理想宽度(供 applyDensityBars 按比例分配 barWidth)。对齐 Web SystemPlan.idealWidths。 */
    val idealWidths: List<Double> = emptyList(),
    /** treble/bass 数字带 baseline 相对各自 staffBottom 的下偏移(对齐 Web bandBaselineOffset,含低音避让)。 */
    val trebleBandBaselineOffset: Double = 0.0,
    val bassBandBaselineOffset: Double = 0.0,
)

/** 谱面模式 */
enum class ScoreMode { STAFF, JIANPU, BOTH }

/**
 * 把整曲排版成多系统。贪心装箱:每小节理想宽度累积超过 lineWidth 就换行。
 * 移植自 planSystems(score-sheet.ts:131-155)。
 */
fun planSystems(
    score: Score,
    lineWidth: Double,
    density: Density = Density.COMPACT,
    staffTopOverride: Double = STAFF_TOP_PRACTICE,
): List<SystemGeom> {
    val total = score.meta.totalMeasures
    val bpb = beatsPerBar(score.meta.time)
    val systems = mutableListOf<SystemGeom>()
    // #10 lineWidth clamp 口径(对齐 Web score-sheet.ts:947):
    //   装箱(切行)按真实容器宽(lineWidth clamp 到 [640,1200],不抬到 1056);
    //   computeLayout 内部布局宽 = maxOf(clampedLine, 1056)(layout.ts 口径)。
    //   两者解耦:窄容器切行更早(行内小节更少),但内部布局宽恒 ≥1056(音符不拥挤)。
    val clampedLine = lineWidth.coerceIn(640.0, 1200.0)
    val layoutWidth = maxOf(clampedLine, 1056.0)
    // #8 hasShort 口径:≤ 十六分音符的时值触发 shortBonus(对齐 Web SHORT_DUR_MAX_BEATS)
    val shortDurMaxBeats = com.musicsheet.tv.core.model.durationBeats(
        com.musicsheet.tv.core.model.Note(null, com.musicsheet.tv.core.model.DurationValue.SIXTEENTH))

    var cursor = 0
    while (cursor < total) {
        // 贪心:从 cursor 起累积小节,直到理想宽度超过 clampedLine
        var count = 0
        var accumWidth = 0.0
        val idealWs = mutableListOf<Double>()
        while (cursor + count < total) {
            val m = score.measures[cursor + count]
            val all = m.treble + m.bass
            val noteCount = all.size
            val hasShort = all.any { com.musicsheet.tv.core.model.durationBeats(it) <= shortDurMaxBeats }
            val idealW = density.minBarW + noteCount * density.noteWFactor + (if (hasShort) density.shortBonus else 0.0)
            if (count > 0 && accumWidth + idealW > clampedLine) break
            accumWidth += idealW
            idealWs.add(idealW)
            count++
        }
        if (count == 0) { count = 1; idealWs.add(density.minBarW.toDouble()) }  // 至少 1 小节

        val endMeasure = (cursor + count).coerceAtMost(total)
        val realCount = endMeasure - cursor

        // 算这一行的 treble/bass Piece + Layout(用 layoutWidth ≥1056)
        val treblePiece = rangeToPiece(score, cursor, realCount, ActiveStaff.TREBLE)
        val bassPiece = rangeToPiece(score, cursor, realCount, ActiveStaff.BASS)
        var trebleLayout = computeLayout(treblePiece, layoutWidth, staffTopOverride)
        var bassLayout = computeLayout(bassPiece, layoutWidth, staffTopOverride)
        // #2 applyDensityBars:按理想宽度比例分配 barWidth(音密小节更宽),重算 barLines/noteX
        //   两组用同一套 trebleIdeal(idealWs),保证小节线 x 对齐(对齐 Web :494-496)
        trebleLayout = applyDensityBars(treblePiece, trebleLayout, idealWs)
        bassLayout = applyDensityBars(bassPiece, bassLayout, idealWs)

        // 系统高度:对齐 Web score-sheet.ts:611-716 的 bassTranslateY 模型。
        val ss = trebleLayout.staffSpace
        val STAFF_GAP_SS = 8.4
        val antiOverlap = computeAntiOverlapGap(treblePiece, bassPiece, trebleLayout, bassLayout, STAFF_GAP_SS * ss)
        val staffGapPx = maxOf(STAFF_GAP_SS * ss, antiOverlap)
        // #4 -tTop 变换:treble 可见区顶 = -viewBoxYOffset(高音加线扩展区)。
        //   bassTranslateY 基准用 trebleStaffBotY = -tTop + staffBottom = viewBoxYOffset + staffBottom
        //   (对齐 Web :614, tTop = -viewBoxYOffset - jpPad, staff 档 jpPad=0)
        val tTop = -trebleLayout.viewBoxYOffset  // staff 档 visTop = -viewBoxYOffset
        var bassTranslateY = (-tTop + trebleLayout.staffBottom) + staffGapPx - bassLayout.staffTop
        // #3 数字带 baseline 偏移(对齐 Web bandBaselineOffset,只避让本谱表符头,紧贴五线下方)
        val trebleBandOff = com.musicsheet.tv.render.jianpu.bandBaselineOffset(treblePiece, trebleLayout)
        val bassBandOff = com.musicsheet.tv.render.jianpu.bandBaselineOffset(bassPiece, bassLayout)
        // #7 both 档 treble 数字带 vs bass 谱表防重叠(修正:bass 顶用「五线上方最高墨迹」含向上连梁/符干,
        //   而非仅 bass.staffTop) —— bass 高音符的向上连梁会伸进两谱表间空隙,压住 treble 数字带。
        //   扫描 bass 已渲染 DrawOp 取五线上方最高墨迹,作为 bass 实际顶界参与防重叠,重叠则下推 bass。
        val bassStaffOps = com.musicsheet.tv.render.staff.renderStaff(
            com.musicsheet.tv.render.staff.StaffRenderInput(bassPiece, bassLayout, suppressBarLines = true))
        val bassInkAbove = com.musicsheet.tv.render.jianpu.highestStaffInkAbove(bassStaffOps, bassLayout.staffTop)
        val tBandBottom = (-tTop + trebleLayout.staffBottom + trebleBandOff +
            com.musicsheet.tv.render.jianpu.maxDownExtentForBand(treblePiece))
        // bass 实际顶界 = bass 五线第一线 - 五线上方最高墨迹(连梁/符干)
        val bassTopAbs = bassTranslateY + bassLayout.staffTop - bassInkAbove
        val bandOverlap = tBandBottom + 4.0 - bassTopAbs  // 4px 安全间距
        if (bandOverlap > 0) bassTranslateY += bandOverlap
        // 行高 = bassTranslateY + bBot(对齐 Web :716)。bBot = bass.staffBottom + 加线余量(ss*2)
        val totalHeight = maxOf(
            bassTranslateY + bassLayout.staffBottom + ss * 3.2,
            bassTranslateY + bassLayout.staffBottom + bassBandOff +
                com.musicsheet.tv.render.jianpu.maxDownExtentForBand(bassPiece) + ss * 1.4
        )

        val yTop = if (systems.isEmpty()) 0.0 else systems.last().let { it.yTop + it.height + SYSTEM_GAP }
        // #4 staffTopY 含 viewBoxYOffset(对齐 Web trebleStaffTopY = -tTop + staffTop = viewBoxYOffset + staffTop)
        val staffTopY = yTop + trebleLayout.viewBoxYOffset + trebleLayout.staffTop
        // staffBotY = treble 可见顶 + (bassStaffBotY - trebleStaffTopY)。对齐 Web:用 bassTranslateY + bass.staffBottom
        val staffBotY = yTop + bassTranslateY + bassLayout.staffBottom
        val beatStart = cursor * bpb
        val beatEnd = endMeasure * bpb

        systems.add(SystemGeom(
            cursor, realCount, treblePiece, bassPiece, trebleLayout, bassLayout,
            yTop, totalHeight, staffTopY, staffBotY, beatStart, beatEnd, bassTranslateY, idealWs,
            trebleBandOff, bassBandOff,
        ))
        cursor = endMeasure
    }
    return systems
}

private const val SYSTEM_GAP = 6.0

/**
 * 密度驱动小节宽度分配(对齐 Web score-sheet.ts:234-260 applyDensityBars)。
 * 等宽 computeLayout 后,按各小节理想宽度(idealWidths)比例分配 contentWidth:
 *   音密的小节(idealW 大)分到更宽的空间,音稀的小节更窄。重算 barLines/noteX。
 *
 * @param idealWidths 该行各小节的理想宽度(来自 planSystems 装箱时的估算,按 treble+ bass 音符数)
 */
fun applyDensityBars(
    piece: com.musicsheet.tv.core.model.Piece,
    layout: com.musicsheet.tv.render.staff.Layout,
    idealWidths: List<Double>,
): com.musicsheet.tv.render.staff.Layout {
    val measures = layout.barLines.size - 1  // 小节数
    if (measures <= 0 || idealWidths.isEmpty()) return layout
    val contentLeft = layout.contentLeft
    val contentWidth = layout.contentWidth
    val bpb = com.musicsheet.tv.core.model.beatsPerBar(piece.time)
    // 按比例分配:barWidths[k] = contentWidth × idealWidths[k] / ΣidealWidths
    val totalIdeal = idealWidths.take(measures).sum().let { if (it > 0) it else 1.0 }
    val barWidths = DoubleArray(measures) { k ->
        val ideal = idealWidths.getOrElse(k) { idealWidths.last() }
        contentWidth * (ideal / totalIdeal)
    }
    // barLines[k] = contentLeft + 前k个小节宽度之和
    val barLines = DoubleArray(measures + 1)
    barLines[0] = contentLeft
    for (k in 0 until measures) barLines[k + 1] = barLines[k] + barWidths[k]
    // 重算 noteX(复用 positionInBar 同款公式:拍位起点 + 符头半宽 offset)
    val noteHeadHalf = layout.noteHeadHalf
    val noteInkHalf = com.musicsheet.tv.render.staff.NOTE_INK_HALF
    val starts = com.musicsheet.tv.core.model.noteStartBeats(piece)
    val noteX = DoubleArray(piece.notes.size)
    for (i in piece.notes.indices) {
        val startBeat = starts[i]
        val barIdx = com.musicsheet.tv.core.model.measureOfBeat(startBeat, bpb).coerceIn(0, measures - 1)
        val dur = com.musicsheet.tv.core.model.durationBeats(piece.notes[i])
        val rawBeatInBar = startBeat - barIdx * bpb
        val beatInBar = minOf(maxOf(0.0, rawBeatInBar), maxOf(0.0, bpb - dur))
        val roomToBarEnd = barWidths[barIdx] * (1 - beatInBar / bpb) - noteInkHalf
        val offset = minOf(noteHeadHalf, roomToBarEnd)
        noteX[i] = barLines[barIdx] + beatInBar / bpb * barWidths[barIdx] + offset
    }
    return layout.copy(barLines = barLines.toList(), noteX = noteX.toList())
}

