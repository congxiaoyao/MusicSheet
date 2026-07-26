package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.render.ScoreMode
import com.musicsheet.tv.render.SystemGeom
import com.musicsheet.tv.render.planSystems
import com.musicsheet.tv.render.staff.DrawOp
import com.musicsheet.tv.render.staff.drawStaffOps
import com.musicsheet.tv.render.staff.renderStaff
import com.musicsheet.tv.render.staff.StaffRenderInput
import com.musicsheet.tv.ui.theme.ScorePaper

// 谱表 widget(多行谱,静态渲染)—— 移植自 Web score-sheet.ts
// 阶段 4:静态渲染 + 滚动容器。播放头/高亮/卡拉OK渐隐在阶段 6 实现。

/** 预计算所有系统的 DrawOps(几何缓存,只在曲谱/模式变化时重算) */
/** 预计算的 onset 查找表(避免每帧重算 noteStartBeats + 遍历)。
 *  trebleStarts/bassStarts: 绝对 beat;trebleNoteX/bassNoteX: 内部坐标 x。 */
data class SysOnsets(
    val trebleStarts: DoubleArray,
    val trebleNoteX: DoubleArray,
    val bassStarts: DoubleArray,
    val bassNoteX: DoubleArray,
    val beatStart: Double,  // 系统起始 beat(局部 beat 偏移用)
)

data class ScoreSheetLayout(
    val systems: List<SystemGeom>,
    val totalHeight: Double,
    val trebleOps: List<List<DrawOp>>,  // 每个系统的 treble 五线谱 DrawOps
    val bassOps: List<List<DrawOp>>,     // 每个系统的 bass 五线谱 DrawOps
    val jianpuOps: List<List<DrawOp>>,   // 每个系统的 treble 简谱 DrawOps(both 数字带 / jianpu 纯档)
    val bassJianpuOps: List<List<DrawOp>>, // 每个系统的 bass 简谱 DrawOps(jianpu 纯档用)
    val braceOps: List<DrawOp>,           // 每个系统的连谱号 brace(staff/both 跨 treble+bass;jianpu 跨简谱区)
    val systemLineOps: List<List<DrawOp>>, // 每个系统的贯穿竖线(跨 treble顶→bass底,对齐 Web systemLines)
    val onsets: List<SysOnsets>,          // 预计算的 onset 查找表(每系统一个,避免每帧重算)
    val width: Double,
)

@Composable
fun ScoreSheet(
    score: Score,
    lineWidthDp: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    mode: ScoreMode = ScoreMode.STAFF,
    sheetLayout: ScoreSheetLayout? = null,
    currentBeat: Float = 0f,
    seekMode: Boolean = false,
    cursorMeasure: Int = 0,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection? = null,
    // 视口裁剪:滚动偏移 + 视口高度,用于跳过完全离屏的系统。
    scrollOffsetPx: Float = 0f,
    viewportHeightPx: Float = Float.MAX_VALUE,
) {
    val density = LocalDensity.current
    val lineWidthPx = with(density) { lineWidthDp.toPx() }
    val layout = sheetLayout ?: remember(score, lineWidthPx, mode) {
        computeSheetLayout(score, lineWidthPx.toDouble())
    }
    val displayScale = if (layout.width > 0) lineWidthPx / layout.width.toFloat() else 1f
    val displayHeight = (layout.totalHeight * displayScale).toFloat()

    Box(
        modifier = modifier
            .width(lineWidthDp)
            .height(with(density) { displayHeight.toInt().toDp() })
            .shadow(18.dp, RoundedCornerShape(8.dp))
            .clip(RoundedCornerShape(8.dp))
            .border(width = 1.dp, color = com.musicsheet.tv.ui.theme.ScoreAreaBorder, shape = RoundedCornerShape(8.dp))
            .background(ScorePaper),
    ) {
        val phScale = if (layout.width > 0) (lineWidthPx / layout.width).toFloat() else 1f
        val ss = layout.systems.firstOrNull()?.trebleLayout?.staffSpace ?: 11.5
        val bracePadPx = (ss * 1.5 * phScale).toFloat()
        val targetPlayhead = remember { PlayheadState() }

        // 播放头目标:用预计算 onsets 查表(不重算 noteStartBeats)
        val phBeat = currentBeat.toDouble()
        val endPad = 7f
        var newTargetPx = targetPlayhead.x.value
        var newHasTarget = false
        var newSysIdx = -1
        var newTopY = 0f; var newBotY = 0f; var newW = 0f
        if (phBeat > 0 && layout.systems.isNotEmpty()) {
            newSysIdx = layout.systems.indexOfFirst { phBeat >= it.beatStart && phBeat < it.beatEnd }
            if (newSysIdx >= 0 && newSysIdx < layout.onsets.size) {
                val sys = layout.systems[newSysIdx]
                val on = layout.onsets[newSysIdx]
                val beatInSys = phBeat - sys.beatStart
                val eps = com.musicsheet.tv.core.model.BEAT_EPS
                var bestX0 = -1.0; var bestStart = Double.NEGATIVE_INFINITY
                for (k in on.trebleStarts.indices) {
                    if (on.trebleStarts[k] <= beatInSys + eps && on.trebleStarts[k] > bestStart && k < on.trebleNoteX.size) {
                        bestStart = on.trebleStarts[k]; bestX0 = on.trebleNoteX[k]
                    }
                }
                for (k in on.bassStarts.indices) {
                    if (on.bassStarts[k] <= beatInSys + eps && on.bassStarts[k] >= bestStart - eps && k < on.bassNoteX.size) {
                        bestStart = on.bassStarts[k]; bestX0 = on.bassNoteX[k]
                    }
                }
                if (bestX0 >= 0) {
                    newHasTarget = true
                    newTargetPx = (bestX0 * phScale).toFloat()
                    newTopY = ((sys.yTop + sys.trebleLayout.staffTop) * phScale - endPad).toFloat()
                    newBotY = ((sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom) * phScale + endPad).toFloat()
                    newW = (sys.trebleLayout.noteHeadHalf * 2 * phScale).toFloat()
                }
            }
        }
        LaunchedEffect(newTargetPx, newHasTarget, newSysIdx, layout) {
            if (!newHasTarget) return@LaunchedEffect
            if (newSysIdx != targetPlayhead.lastSys) {
                targetPlayhead.x.snapTo(newTargetPx); targetPlayhead.lastSys = newSysIdx
            } else {
                targetPlayhead.x.animateTo(newTargetPx,
                    androidx.compose.animation.core.tween(150, easing = androidx.compose.animation.core.LinearEasing))
            }
        }

        // ★ 单 Canvas:静态谱面 + 播放头 + 高亮(保留 onset 预计算 + Paint 缓存优化,
        //   不拆 Canvas 层——MiTV 弱 GPU 上多 Canvas 层的 RenderNode 开销 > 静态层不重画的节省)
        Canvas(
            modifier = Modifier.width(lineWidthDp).height(with(density) { displayHeight.toInt().toDp() }),
        ) {
            val scale = (size.width / layout.width).toFloat()
            val beat = currentBeat.toDouble()
            val curSysIdx = if (beat > 0 && layout.systems.isNotEmpty())
                layout.systems.indexOfFirst { beat >= it.beatStart && beat < it.beatEnd } else -1
            val bufferPx = if (layout.systems.isNotEmpty()) (layout.systems[0].height * scale).toFloat() else 0f
            // 静态谱面
            drawStaticScore(layout, mode, curSysIdx, bracePadPx, abSelection, seekMode, cursorMeasure,
                score, scrollOffsetPx, viewportHeightPx, scale, bufferPx)
            // 播放头 + 高亮
            if (newHasTarget && newW > 0) {
                val px = targetPlayhead.x.value + bracePadPx
                val left = px - newW / 2f
                val h = newBotY - newTopY
                val cr = androidx.compose.ui.geometry.CornerRadius(7f * scale, 7f * scale)
                drawDropShadow(left, newTopY, newW, h, com.musicsheet.tv.ui.theme.Accent, 12f * scale, 0f, 0.12f,
                    cornerX = 7f * scale, cornerY = 7f * scale)
                drawRoundRect(com.musicsheet.tv.ui.theme.PlayheadFill,
                    androidx.compose.ui.geometry.Offset(left, newTopY), androidx.compose.ui.geometry.Size(newW, h), cr)
                drawRoundRect(com.musicsheet.tv.ui.theme.PlayheadWhiteRing,
                    androidx.compose.ui.geometry.Offset(left - 0.5f, newTopY), androidx.compose.ui.geometry.Size(newW + 1f, h), cr,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
                drawRoundRect(com.musicsheet.tv.ui.theme.PlayheadBorder,
                    androidx.compose.ui.geometry.Offset(left, newTopY), androidx.compose.ui.geometry.Size(newW, h), cr,
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f))
                if (newSysIdx >= 0) {
                    val sys = layout.systems[newSysIdx]
                    val beatInSys = phBeat - sys.beatStart
                    highlightStaff(sys, sys.treblePiece, sys.trebleLayout, beatInSys, scale, offsetX = bracePadPx)
                    highlightStaff(sys, sys.bassPiece, sys.bassLayout, beatInSys, scale, offsetX = bracePadPx,
                        staffBaseY = sys.yTop + sys.bassTranslateY)
                }
            }
        }
    }
}

/** 绘制静态谱面(系统循环 + AB + seek)。从 Canvas lambda 内调用。 */
private fun DrawScope.drawStaticScore(
    layout: ScoreSheetLayout, mode: ScoreMode, curSysIdx: Int, bracePadPx: Float,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection?, seekMode: Boolean, cursorMeasure: Int,
    score: Score, scrollOffsetPx: Float, viewportHeightPx: Float, scale: Float, bufferPx: Float,
) {
    for ((i, sys) in layout.systems.withIndex()) {
        val sysTopOnScreen = (sys.yTop * scale).toFloat() - scrollOffsetPx
        val sysBotOnScreen = ((sys.yTop + sys.height) * scale).toFloat() - scrollOffsetPx
        if (sysBotOnScreen < -bufferPx || sysTopOnScreen > viewportHeightPx + bufferPx) continue
        val sysAlpha = when {
            curSysIdx < 0 -> 1f; i == curSysIdx -> 1f; i < curSysIdx -> 0.48f; else -> 0.28f
        }
        val showStaff = mode != ScoreMode.JIANPU
        val bassOffY = (sys.yTop + sys.bassTranslateY).toFloat()
        if (showStaff) {
            val trebleOffY = (sys.yTop + sys.trebleLayout.viewBoxYOffset).toFloat()
            drawStaffOps(layout.trebleOps[i], scale, bracePadPx, (trebleOffY * scale).toFloat(), sysAlpha)
            drawStaffOps(layout.bassOps[i], scale, bracePadPx, (bassOffY * scale).toFloat(), sysAlpha)
        }
        if (mode == ScoreMode.BOTH && i < layout.jianpuOps.size) {
            val tBandOffY = (sys.yTop + sys.trebleLayout.staffBottom + sys.trebleBandBaselineOffset).toFloat()
            drawStaffOps(layout.jianpuOps[i], scale, bracePadPx, (tBandOffY * scale).toFloat(), sysAlpha)
            if (i < layout.bassJianpuOps.size) {
                val bBandOffY = (sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom + sys.bassBandBaselineOffset).toFloat()
                drawStaffOps(layout.bassJianpuOps[i], scale, bracePadPx, (bBandOffY * scale).toFloat(), sysAlpha)
            }
        } else if (mode == ScoreMode.JIANPU) {
            val tJpOffY = (sys.yTop + sys.trebleLayout.jianpuTop).toFloat()
            drawStaffOps(layout.jianpuOps[i], scale, bracePadPx, (tJpOffY * scale).toFloat(), sysAlpha)
            if (i < layout.bassJianpuOps.size) {
                val bJpOffY = (sys.yTop + sys.bassTranslateY + sys.bassLayout.jianpuTop).toFloat()
                drawStaffOps(layout.bassJianpuOps[i], scale, bracePadPx, (bJpOffY * scale).toFloat(), sysAlpha)
            }
        }
        if (showStaff && i < layout.systemLineOps.size) {
            drawStaffOps(layout.systemLineOps[i], scale, bracePadPx, 0f, sysAlpha)
        }
        drawStaffOps(listOf(layout.braceOps[i]), scale, bracePadPx, 0f, sysAlpha)
        if (abSelection != null) {
            val topY = (sys.yTop + sys.trebleLayout.staffTop) * scale
            val botY = bassOffY * scale + sys.bassLayout.staffBottom * scale
            for (mi in sys.startMeasure until sys.startMeasure + sys.measureCount) {
                if (mi >= abSelection.startMeasure && mi <= abSelection.endMeasure) continue
                val localM = mi - sys.startMeasure
                val barIdx = localM.coerceIn(0, sys.trebleLayout.barLines.size - 2)
                val x1 = sys.trebleLayout.barLines[barIdx] * scale + bracePadPx
                val x2 = sys.trebleLayout.barLines[barIdx + 1] * scale + bracePadPx
                drawRect(com.musicsheet.tv.ui.theme.AbDim,
                    androidx.compose.ui.geometry.Offset(x1.toFloat(), topY.toFloat()),
                    androidx.compose.ui.geometry.Size((x2 - x1).toFloat(), (botY - topY).toFloat()))
            }
        }
    }
    if (abSelection != null && layout.systems.isNotEmpty()) {
        drawAbMark(layout, abSelection, scale, bracePadPx)
    }
    if (seekMode && layout.systems.isNotEmpty()) {
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
        val cursorBeat = cursorMeasure * bpb
        val sysIdx = layout.systems.indexOfFirst { cursorBeat >= it.beatStart && cursorBeat < it.beatEnd }
        if (sysIdx >= 0) {
            val sys = layout.systems[sysIdx]
            val localMeasure = cursorMeasure - sys.startMeasure
            val barIdx = localMeasure.coerceIn(0, sys.trebleLayout.barLines.size - 2)
            val x1 = sys.trebleLayout.barLines[barIdx] * scale + bracePadPx
            val x2 = sys.trebleLayout.barLines[barIdx + 1] * scale + bracePadPx
            val topY = (sys.yTop + sys.trebleLayout.staffTop) * scale
            val botY = (sys.yTop + sys.trebleLayout.staffBottom) * scale
            drawRect(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.25f),
                androidx.compose.ui.geometry.Offset(x1.toFloat(), topY.toFloat()),
                androidx.compose.ui.geometry.Size((x2 - x1).toFloat(), (botY - topY).toFloat()))
        }
    }
}

/** 播放头横向插值状态(Animatable 在 remember 中存活,横向 150ms 线性平滑;换行瞬移) */
class PlayheadState {
    val x = androidx.compose.animation.core.Animatable(0f)
    var lastSys: Int = -1  // 上一次播放头所在系统,用于换行 snap 判断(对齐 Web lastPhSys)
}

/** 预计算谱表布局(所有系统的几何 + DrawOps) */
fun computeSheetLayout(score: Score, lineWidth: Double): ScoreSheetLayout {
    val systems = planSystems(score, lineWidth)
    android.util.Log.i("ScoreSheet", "planSystems: ${systems.size} systems, totalMeasures=${score.meta.totalMeasures}, " +
        "measuresPerSys=${systems.joinToString { "${it.measureCount}" }}, totalHeight=${(if (systems.isEmpty()) 0.0 else systems.last().yTop + systems.last().height).toInt()}")
    // ★ suppressBarLines=true:禁止单谱表画自己的短小节线,改由 systemLineOps 画贯穿 treble→bass 的大谱表竖线
    //   (对齐 Web score-sheet.ts:513-514 suppressBarLines + :657-707 systemLines)
    val trebleOps = systems.map { sys ->
        renderStaff(StaffRenderInput(sys.treblePiece, sys.trebleLayout, suppressBarLines = true))
    }
    val bassOps = systems.map { sys ->
        renderStaff(StaffRenderInput(sys.bassPiece, sys.bassLayout, suppressBarLines = true))
    }
    // #3 数字带:both 档用 renderDigitBand(0.7缩放,只数字+八度点+临时记号,不画减时线)
    //   纯 jianpu 档仍用 renderJianpu(完整简谱)。这里预计算 digit band(jianpuOps 复用,绘制层按 mode 选)。
    val jianpuOps = systems.map { sys ->
        com.musicsheet.tv.render.jianpu.renderDigitBand(sys.treblePiece, sys.trebleLayout, sys.trebleLayout.staffBottom + sys.trebleBandBaselineOffset)
    }
    val bassJianpuOps = systems.map { sys ->
        com.musicsheet.tv.render.jianpu.renderDigitBand(sys.bassPiece, sys.bassLayout, sys.bassLayout.staffBottom + sys.bassBandBaselineOffset)
    }
    // 连谱号 brace:每系统一个 DrawOp(staff/both 跨 treble 五线顶→bass 五线底;jianpu 跨简谱区)
    val braceOps = systems.map { sys -> renderBraceOp(sys) }
    // 贯穿系统竖线:每系统一组,跨 treble 五线第一线 → bass 五线第五线(对齐 Web systemLines :657-707)
    val systemLineOps = systems.mapIndexed { idx, sys -> renderSystemLinesOp(sys, idx, systems.size) }
    // 预计算 onset 查找表(避免每帧重算 noteStartBeats + 遍历)
    val onsets = systems.map { sys ->
        SysOnsets(
            trebleStarts = com.musicsheet.tv.core.model.noteStartBeats(sys.treblePiece).toDoubleArray(),
            trebleNoteX = sys.trebleLayout.noteX.toDoubleArray(),
            bassStarts = com.musicsheet.tv.core.model.noteStartBeats(sys.bassPiece).toDoubleArray(),
            bassNoteX = sys.bassLayout.noteX.toDoubleArray(),
            beatStart = sys.beatStart,
        )
    }
    // #6 totalHeight +16 顶部留白(对齐 Web score-sheet.ts:813: totalHeight = cumY - SYSTEM_GAP + 16)
    val totalHeight = if (systems.isEmpty()) 0.0 else
        systems.last().yTop + systems.last().height + 16.0
    val width = systems.firstOrNull()?.trebleLayout?.width ?: lineWidth
    return ScoreSheetLayout(systems, totalHeight, trebleOps, bassOps, jianpuOps, bassJianpuOps, braceOps, systemLineOps, onsets, width)
}

/**
 * 连谱号 brace DrawOp(对齐 Web score-sheet.ts renderBrace:301-321)。
 * 字号 = 跨度 × 1.02,墨迹中心对准跨度中心,x 在起始线左外侧 1 staff space。
 * 跨度:staff 档 = treble 五线第一线 → bass 五线第五线;jianpu 档 = 简谱区(本函数按 staff/both 几何,
 *  纯 jianpu 由调用方走简谱分支另算)。
 */
private fun renderBraceOp(sys: SystemGeom): DrawOp {
    val layout = sys.trebleLayout
    val ss = layout.staffSpace
    // #4 topY 含 viewBoxYOffset(对齐 Web braceTopY = trebleStaffTopY)
    val topY = sys.yTop + layout.viewBoxYOffset + layout.staffTop
    // brace 跨度底 = bass 五线底(对齐 Web bassStaffBotY),用 bassTranslateY 而非含简谱区的 height
    val botY = sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom
    val targetH = botY - topY
    val fs = targetH * 1.02
    val cy = (topY + botY) / 2
    val baselineY = cy + fs / 2
    val braceHalfW = 0.084 * fs / 2
    val x = layout.staffLeftX - braceHalfW - ss * 1.0
    return DrawOp.Glyph(
        char = com.musicsheet.tv.render.glyph.Glyph.BRACE,
        x = x, y = baselineY, fontSize = fs, fill = com.musicsheet.tv.render.staff.INK,
        anchor = com.musicsheet.tv.render.staff.TextAnchor.MIDDLE,
    )
}

/**
 * 贯穿系统竖线(大谱表小节线):跨 treble 五线第一线 → bass 五线第五线。
 * 对齐 Web score-sheet.ts:657-707 systemLines。
 *
 * - 起始线:staffLeftX
 * - 中间小节线:barLines[1..n-1]
 * - 终止线(粗+左细):仅整曲【最后一个系统】的末尾画;非末系统的末位画普通细线
 *
 * @param sysIndex 当前系统索引 @param systemCount 总系统数
 */
private fun renderSystemLinesOp(sys: SystemGeom, sysIndex: Int, systemCount: Int): List<DrawOp> {
    val layout = sys.trebleLayout
    val ss = layout.staffSpace
    val ops = mutableListOf<DrawOp>()
    // 线顶/底:treble 五线第一线 → bass 五线第五线(绝对坐标),延伸半个 staff 线宽
    val lineExtend = com.musicsheet.tv.render.staff.W_STAFF * ss / 2
    // #4 lineTop 含 viewBoxYOffset(对齐 Web lineTop = trebleStaffTopY - lineExtend)
    val lineTop = sys.yTop + layout.viewBoxYOffset + layout.staffTop - lineExtend
    val lineBot = sys.staffBotY + lineExtend
    val bl = layout.barLines
    val isLastSystem = sysIndex == systemCount - 1
    val thinW = com.musicsheet.tv.render.staff.W_BARLINE * ss
    val thickW = com.musicsheet.tv.render.staff.W_BARLINE_FINAL * ss
    // 起始线(staffLeftX)
    ops.add(DrawOp.Line(layout.staffLeftX, lineTop, layout.staffLeftX, lineBot,
        com.musicsheet.tv.render.staff.INK, thinW))
    // 中间小节线 + 末线
    for (i in 1 until bl.size) {
        val isEnd = i == bl.size - 1
        if (isEnd && isLastSystem) {
            // 整曲末行终止线:粗线(contentRight)+ 左细线(x - 0.75ss)
            val x = layout.contentRight
            ops.add(DrawOp.Line(x, lineTop, x, lineBot, com.musicsheet.tv.render.staff.INK, thickW))
            ops.add(DrawOp.Line(x - 0.75 * ss, lineTop, x - 0.75 * ss, lineBot,
                com.musicsheet.tv.render.staff.INK, thinW))
        } else {
            ops.add(DrawOp.Line(bl[i], lineTop, bl[i], lineBot, com.musicsheet.tv.render.staff.INK, thinW))
        }
    }
    return ops
}

/**
 * 高亮某谱表当前发声音符(accent 圆点覆盖音符头)。对齐 Web updateHighlight(treble+bass 都画)。
 * @param sysBaseOffY 该谱表所在 system 的 yTop(treble)或 bass 基线 y(bass)
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.highlightStaff(
    sys: SystemGeom,
    piece: com.musicsheet.tv.core.model.Piece,
    layout: com.musicsheet.tv.render.staff.Layout,
    beatInSys: Double,
    scale: Float,
    offsetX: Float = 0f,
    staffBaseY: Double = sys.yTop,
) {
    val starts = com.musicsheet.tv.core.model.noteStartBeats(piece)
    val curIdx = com.musicsheet.tv.ui.practice.coords.noteIndexAtBeat(beatInSys, starts, piece.notes)
    if (curIdx < 0) return
    // 和弦:同 chordId 全部高亮(对齐 Web expand())。逐个用其真实 noteX 重绘 accent 色 glyph。
    val ss = layout.staffSpace
    val fs = (layout.fontSize * scale).toFloat()
    val notes = piece.notes
    val chordId = notes[curIdx].chordId
    val indices = if (chordId != null) {
        notes.indices.filter { notes[it].chordId == chordId }
    } else listOf(curIdx)
    for (i in indices) {
        val n = notes[i]
        if (n.midi == null) continue
        if (i >= layout.noteX.size) continue
        val cx = (layout.noteX[i] * scale).toFloat() + offsetX
        val pitch = com.musicsheet.tv.core.theory.resolvePitch(n.midi, piece.clef, piece.key, null)
        val cy = (staffBaseY + com.musicsheet.tv.render.staff.stepToY(pitch.step, layout.bottomLineY, ss)) * scale
        drawNoteheadHighlight(n.duration, cx, cy.toFloat(), fs)
    }
}

/**
 * AB 边界标记:实心 accent 圆 + 白边 + 白字 A/B,贴选区首末行五线顶上方(对齐 makeAbMark:864-894)。
 * A 锚首小节起始线,B 锚末小节终止线。
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAbMark(
    layout: ScoreSheetLayout,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection,
    scale: Float,
    offsetX: Float = 0f,
) {
    val r = 9.5f
    val markerGap = 8f
    val endPad = 7f
    fun draw(label: Char, measureIdx: Int, barOffset: Int) {
        val sysIdx = layout.systems.indexOfFirst { measureIdx in it.startMeasure until it.startMeasure + it.measureCount }
        if (sysIdx < 0) return
        val sys = layout.systems[sysIdx]
        val local = measureIdx - sys.startMeasure
        val bl = sys.trebleLayout.barLines
        val barIdx = (local + barOffset).coerceIn(0, bl.size - 1)
        val cx = (bl[barIdx] * scale).toFloat() + offsetX
        val staffTopY = ((sys.yTop + sys.trebleLayout.staffTop) * scale).toFloat()
        val cy = staffTopY - endPad - markerGap - r
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = 11f * scale
            color = android.graphics.Color.WHITE
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        drawCircle(com.musicsheet.tv.ui.theme.Accent, r, androidx.compose.ui.geometry.Offset(cx, cy))
        drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(cx, cy), style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.8f * scale))
        drawContext.canvas.nativeCanvas.drawText(label.toString(), cx, cy + 3.7f * scale, paint)
    }
    draw('A', abSelection.startMeasure, 0)
    draw('B', abSelection.endMeasure, 1)
}
