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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.musicsheet.tv.render.staff.alphaBucket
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
    /** 合并 treble+bass、按开始时间排序并同拍去重(局部 beat),播放头逐帧插值用。 */
    val mergedStarts: DoubleArray = DoubleArray(0),
    val mergedX: DoubleArray = DoubleArray(0),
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
    // #4 大括号/终止线裁切修复:横向 viewBox 左界(= minVisibleX - outerPad,对齐 Web renderScore)。
    //   所有绘制 x 平移 -viewBoxX*scale(替代旧的固定 bracePadPx),使左侧大括号与右侧终止线都在可见区内。
    val viewBoxX: Double = 0.0,
)

@Composable
fun ScoreSheet(
    score: Score,
    lineWidthDp: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
    mode: ScoreMode = ScoreMode.STAFF,
    sheetLayout: ScoreSheetLayout? = null,
    currentBeat: Float = 0f,
    /** 当前有效速度(BPM = baseBpm × speed):播放头提前量按它换算成拍。 */
    bpm: Float = 100f,
    /** 是否播放中:仅播放时启用播放头提前量;暂停/停止即时落位。 */
    isPlaying: Boolean = false,
    /** 遥控器焦点是否在播放头上(绘制高亮焦点框)。 */
    playheadFocused: Boolean = false,
    seekMode: Boolean = false,
    cursorMeasure: Int = 0,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection? = null,
    /** 跟弹模式:播放头在相邻 onset 之间按拍位线性插值,不依赖 isPlaying */
    followMode: Boolean = false,
    /** 跟弹单手伴奏位置(拍位);null=不画(含预备拍期间) */
    backingBeat: Float? = null,
    /** AB 选区模式:播放头按小节吸附到该小节起始小节线 */
    abSelectMeasure: Int? = null,
    /** AB 选区模式播放头下方标签 "A"/"B" */
    abSelectLabel: String? = null,
    /** AB 选区已按下的锚点 A 小节(拖动选 B 时固定显示 A 标记) */
    abSelectAnchorMeasure: Int? = null,
    /** 选区光标在换行处是否停在上一行行尾 */
    abSelectAtRowEnd: Boolean = false,
    /** 锚点 A 是否停在上一行行尾 */
    abSelectAnchorAtRowEnd: Boolean = false,
    // 视口裁剪:滚动偏移 + 视口高度,用于跳过完全离屏的系统。
    scrollOffsetPx: Float = 0f,
    viewportHeightPx: Float = Float.MAX_VALUE,
    /** 【P2-4】是否由本组件画纸面背景/左右边框/投影。
     *  练琴页传 false —— 纸面已由 PracticeScreen 的全高底层承担(避免短曲子纸面不撑满 stage);
     *  独立使用(如缩略图/测试)时传 true 保持自包含。 */
    paperBackground: Boolean = true,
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
            // Web .pa-score-area:无圆角矩形 + 柔和大扩散投影(0 18px 70px rgba(24,32,48,.07)) + 仅左右 1px 边框 + 背景 #fbfcfe
            // 【P2-4】paperBackground=false 时跳过 —— 练琴页由 PracticeScreen 的全高底层统一画。
            .then(
                if (paperBackground) Modifier
                    .shadow(16.dp, RectangleShape, clip = false, ambientColor = Color(0x15182030), spotColor = Color(0x15182030))
                    .background(com.musicsheet.tv.ui.theme.ScoreAreaBg)
                    .drawBehind {
                        // 仅左右两条 1dp 竖边框(不画上下),对齐 Web border-left/right: 1px rgba(220,225,234,.7)
                        val bw = 1.dp.toPx()
                        val bc = com.musicsheet.tv.ui.theme.ScoreAreaBorder
                        drawRect(color = bc, topLeft = Offset(0f, 0f), size = Size(bw, size.height))
                        drawRect(color = bc, topLeft = Offset(size.width - bw, 0f), size = Size(bw, size.height))
                    }
                else Modifier
            ),
    ) {
        val phScale = if (layout.width > 0) (lineWidthPx / layout.width).toFloat() else 1f
        val ss = layout.systems.firstOrNull()?.trebleLayout?.staffSpace ?: 11.5
        // #4 横向平移量 = -viewBoxX * scale(对齐 Web viewBox 左界平移),替代旧固定 ss*1.5,
        //   使左侧大括号墨迹(负坐标)与右侧终止线都进入可见区。
        val bracePadPx = (-layout.viewBoxX * phScale).toFloat()
        val targetPlayhead = remember { PlayheadState() }

        // ★ 分段 ImageBitmap 缓存:每个 system 一张,LRU 回收远离视口的。
        //   重建触发:score/lineWidth/mode/displayScale 变 → 清空全量 recycle。
        //   bitmap 内坐标系以 system 左上角为原点,alpha 不烘焙(渐隐在 drawImage 时按 system 独立设)。
        val bitmapCache = remember { SystemBitmapCache() }
        DisposableEffect(score, lineWidthPx, mode, phScale) {
            onDispose { bitmapCache.clear() }
        }

        // ★ 分段 ImageBitmap 栅格化已落地(替代原逐帧 drawStaticScore):
        //   每个 system 一张 bitmap,blitSystemBitmaps 每帧对可见 system 做 1 次 nativeCanvas.drawBitmap,
        //   替代几百个 drawText/drawRect。alpha 按行级卡拉OK渐隐(当前1.0/过去0.48/未来0.28)独立设。
        //   实测:Drawing 23.0ms → 12.6ms(谱面)、再叠加键盘 → 7.7ms(详见 docs/perf-baseline.md)。

        // 播放头目标:用预计算 merged onsets 查表(不重算 noteStartBeats),位置每帧直接由 beat 插值。
        // 画面拍位上限取「终点 − 0.01」:等于总拍数时找不到所在行会导致播放头消失、方块区跳动。
        val totalBeats = score.meta.totalMeasures * com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
        val maxBeat = (totalBeats - 0.01).coerceAtLeast(0.0)
        val phBeat = currentBeat.toDouble().coerceIn(0.0, maxBeat)
        val msPerBeat = 60000.0 / bpm.coerceAtLeast(1f)
        // 上一帧 beat(由 SideEffect 更新):识别 seek/AB 跳变与 60ms 前瞻窗口内的冻结帧。
        val prevBeatRaw = targetPlayhead.lastBeat
        val prevBeat = prevBeatRaw.toDouble()
        val beatJumped = !prevBeatRaw.isNaN() &&
            (phBeat < prevBeat - 0.05 || phBeat - prevBeat > 0.5)
        val beatAdvanced = prevBeatRaw.isNaN() || phBeat > prevBeat + 1e-4
        SideEffect { targetPlayhead.lastBeat = phBeat.toFloat() }
        val endPad = (layout.systems.firstOrNull()?.trebleLayout?.staffSpace?.toFloat() ?: 11.5f) * 0.95f
        var newTargetPx = 0f
        var newHasTarget = false
        var newSysIdx = -1
        var newTopY = 0f; var newBotY = 0f; var newW = 0f
        if (abSelectMeasure != null && layout.systems.isNotEmpty()) {
            // AB 选区光标:吸附在小节线边界(0..totalMeasures),换行处区分行尾/下一行行首
            val totalMeasures = score.meta.totalMeasures
            val (sysIdx, barIndex) = resolveAbCursorPos(
                layout.systems, abSelectMeasure, abSelectAtRowEnd, totalMeasures
            )
            if (sysIdx >= 0) {
                newSysIdx = sysIdx
                val sys = layout.systems[sysIdx]
                val bl = sys.trebleLayout.barLines
                val barIdx = barIndex.coerceIn(0, (bl.size - 1).coerceAtLeast(0))
                val x0 = if (bl.isNotEmpty()) bl[barIdx] else sys.trebleLayout.staffLeftX
                newHasTarget = true
                newTargetPx = (x0 * phScale).toFloat()
                newTopY = ((sys.yTop + sys.trebleLayout.staffTop) * phScale - endPad).toFloat()
                newBotY = ((sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom) * phScale + endPad).toFloat()
                newW = (sys.trebleLayout.noteHeadHalf * 2 * phScale).toFloat()
            }
        } else if (phBeat >= 0.0 && layout.systems.isNotEmpty()) {
            newSysIdx = layout.systems.indexOfFirst { phBeat >= it.beatStart && phBeat < it.beatEnd }
            if (newSysIdx >= 0 && newSysIdx < layout.onsets.size) {
                val sys = layout.systems[newSysIdx]
                val on = layout.onsets[newSysIdx]
                val beatInSys = phBeat - sys.beatStart
                var x0: Double? = null
                if (followMode) {
                    // 跟弹:相邻两个 mergedStarts 之间按拍位线性插值;行尾停在最后一个音
                    x0 = followInterpolatedX(on, beatInSys)
                } else {
                    val eps = com.musicsheet.tv.core.model.BEAT_EPS
                    // 当前锚点:最后一个 ≤ beatInSys 的 onset(合并表已按时间排序、同拍去重)。
                    var cur = -1
                    for (k in on.mergedStarts.indices) {
                        if (on.mergedStarts[k] <= beatInSys + eps) cur = k else break
                    }
                    if (cur >= 0 && cur < on.mergedX.size) {
                        val anchorStart = on.mergedStarts[cur]
                        val anchorX = on.mergedX[cur]
                        var x = anchorX
                        val next = cur + 1
                        // 播放中:离下一 onset 最后 min(提前量, 本段间隔) 时间内按 beat 线性滑向下一音,
                        // 到 onset 那一刻正好落到新音符上。暂停/seek 跳变/冻结帧直接落锚点。
                        if (isPlaying && !beatJumped && beatAdvanced && next < on.mergedStarts.size) {
                            val nextStart = on.mergedStarts[next]
                            val nextX = on.mergedX[next]
                            val gapMs = (nextStart - anchorStart) * msPerBeat
                            val msToNext = (nextStart - beatInSys) * msPerBeat
                            val windowMs = minOf(PLAYHEAD_LEAD_MS, maxOf(1.0, gapMs))
                            if (msToNext > 0 && msToNext <= windowMs) {
                                val progress = ((windowMs - msToNext) / windowMs).coerceIn(0.0, 1.0)
                                x = anchorX + (nextX - anchorX) * progress
                            }
                        }
                        x0 = x
                    }
                }
                if (x0 != null) {
                    newHasTarget = true
                    newTargetPx = (x0 * phScale).toFloat()
                    newTopY = ((sys.yTop + sys.trebleLayout.staffTop) * phScale - endPad).toFloat()
                    newBotY = ((sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom) * phScale + endPad).toFloat()
                    newW = (sys.trebleLayout.noteHeadHalf * 2 * phScale).toFloat()
                }
            }
        }
        // 伴奏细线位置(与播放头共用插值;预备拍期间调用方传 null)
        var backingPx = Float.NaN
        var backingTopY = 0f
        var backingBotY = 0f
        val backingPh = backingBeat?.toDouble()?.coerceIn(0.0, maxBeat)
        if (backingPh != null && layout.systems.isNotEmpty()) {
            val sysIdx = layout.systems.indexOfFirst { backingPh >= it.beatStart && backingPh < it.beatEnd }
            if (sysIdx >= 0 && sysIdx < layout.onsets.size) {
                val sys = layout.systems[sysIdx]
                val on = layout.onsets[sysIdx]
                val bx = followInterpolatedX(on, backingPh - sys.beatStart)
                if (bx != null) {
                    backingPx = (bx * phScale).toFloat() + bracePadPx
                    backingTopY = ((sys.yTop + sys.trebleLayout.staffTop) * phScale).toFloat()
                    backingBotY = ((sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom) * phScale).toFloat()
                }
            }
        }

        // ★ 单 Canvas:静态谱面(blit)+ AB遮罩 + seek光标 + 播放头 + 高亮。
        //   静态谱面用 drawImage 纹理 blit(每 system 1 次,替代几百个 drawText/drawRect),
        //   其余动态层依赖 currentBeat/abSelection/seekMode 仍每帧画但 drawCall 极少。
        Canvas(
            modifier = Modifier.width(lineWidthDp).height(with(density) { displayHeight.toInt().toDp() }),
        ) {
            val scale = (size.width / layout.width).toFloat()
            val beat = phBeat
            val curSysIdx = if (abSelectMeasure != null && layout.systems.isNotEmpty()) {
                val total = score.meta.totalMeasures
                resolveAbCursorPos(layout.systems, abSelectMeasure, abSelectAtRowEnd, total).first
            } else if (beat > 0 && layout.systems.isNotEmpty()) {
                layout.systems.indexOfFirst { beat >= it.beatStart && beat < it.beatEnd }
            } else -1
            val bufferPx = if (layout.systems.isNotEmpty()) (layout.systems[0].height * scale).toFloat() else 0f
            // 1. 静态谱面:按 system blit ImageBitmap(alpha 按行级渐隐独立设)
            blitSystemBitmaps(bitmapCache, layout, mode, curSysIdx, bracePadPx, phScale,
                scrollOffsetPx, viewportHeightPx, scale, bufferPx, abSelection)
            // 2. AB 遮罩灰矩形(画在静态 bitmap 之上,盖住非选区小节)
            if (abSelection != null) {
                drawAbDimOverlay(layout, abSelection, bracePadPx, scrollOffsetPx, viewportHeightPx, scale, bufferPx)
                if (layout.systems.isNotEmpty()) {
                    drawAbSelectionFrame(layout, abSelection, scale, bracePadPx)
                }
            }
            // 3. AB 圆标 + seek 光标(只画一次;非每帧变但需在静态层之上)
            if (abSelectMeasure != null) {
                // 选区拖动中:A 是按下时的锚点边界(固定);B 是当前光标播放头(下方标签)
                val anchor = abSelectAnchorMeasure
                if (anchor != null && layout.systems.isNotEmpty()) {
                    drawAbMarkAtPosition(layout, anchor, abSelectAnchorAtRowEnd, 'A', scale, bracePadPx)
                }
            } else if (abSelection != null && layout.systems.isNotEmpty()) {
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
            // 3.5 跟弹伴奏位置细线(淡色,画在播放头下层)
            if (!backingPx.isNaN()) {
                drawLine(
                    color = com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.35f),
                    start = Offset(backingPx, backingTopY),
                    end = Offset(backingPx, backingBotY),
                    strokeWidth = 2f,
                )
            }
            // 4. 播放头 + 高亮
            if (newHasTarget && newW > 0) {
                val px = newTargetPx + bracePadPx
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
                if (playheadFocused) {
                    // 焦点态:accent 外发光 + 白描边,让遥控器焦点落在播放头时一眼可见
                    val focusCr = androidx.compose.ui.geometry.CornerRadius(9f, 9f)
                    drawRoundRect(
                        com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.32f),
                        androidx.compose.ui.geometry.Offset(left - 7f, newTopY - 7f),
                        androidx.compose.ui.geometry.Size(newW + 14f, h + 14f), focusCr,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 6f))
                    drawRoundRect(
                        com.musicsheet.tv.ui.theme.Accent,
                        androidx.compose.ui.geometry.Offset(left - 4f, newTopY - 4f),
                        androidx.compose.ui.geometry.Size(newW + 8f, h + 8f), focusCr,
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5f))
                    drawRoundRect(
                        Color.White,
                        androidx.compose.ui.geometry.Offset(left - 1.5f, newTopY - 1.5f),
                        androidx.compose.ui.geometry.Size(newW + 3f, h + 3f),
                        androidx.compose.ui.geometry.CornerRadius(8.5f, 8.5f),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f))
                }
                if (newSysIdx >= 0) {
                    val sys = layout.systems[newSysIdx]
                    val highlightBeat = if (abSelectMeasure != null) {
                        abSelectMeasure.toDouble() * com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
                    } else phBeat
                    val beatInSys = highlightBeat - sys.beatStart
                    highlightStaff(sys, sys.treblePiece, sys.trebleLayout, beatInSys, scale, offsetX = bracePadPx, alpha = 0.92f)
                    highlightStaff(sys, sys.bassPiece, sys.bassLayout, beatInSys, scale, offsetX = bracePadPx,
                        staffBaseY = sys.yTop + sys.bassTranslateY, alpha = 0.92f)
                }
                // AB 选区:播放头下方标出当前是 A 还是 B
                if (abSelectLabel != null) {
                    val cx = px
                    val cy = newBotY + 16f
                    val r = 9.5f
                    drawCircle(com.musicsheet.tv.ui.theme.Accent, r, androidx.compose.ui.geometry.Offset(cx, cy))
                    drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(cx, cy),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5f))
                    abSelectTagPaint.textSize = 11f * scale.coerceIn(0.85f, 1.4f)
                    val fm = abSelectTagPaint.fontMetrics
                    val baseline = cy - (fm.ascent + fm.descent) / 2f
                    drawContext.canvas.nativeCanvas.drawText(abSelectLabel, cx, baseline, abSelectTagPaint)
                }
            }
        }
    }
}

/** AB 选区播放头下方 A/B 标签文字 Paint */
private val abSelectTagPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = android.graphics.Paint.Align.CENTER
    color = android.graphics.Color.WHITE
    typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
}

/** blit Paint 缓存:按 alpha 桶(0-100)复用,避免每帧 new Paint。卡拉OK仅 3 档(100/48/28)。 */
private val blitPaintCache = HashMap<Int, android.graphics.Paint>(4)
private fun blitPaint(alphaBucket: Int): android.graphics.Paint =
    blitPaintCache.getOrPut(alphaBucket) {
        android.graphics.Paint().apply { this.alpha = (alphaBucket * 255 / 100) }
    }

/**
 * 按 system blit 静态谱面 ImageBitmap(替代原逐帧 drawStaticScore 的几百个 drawText/drawRect)。
 *
 * 每帧对每个可见 system:
 * 1. 从 [cache] 取该 system 的 bitmap;未命中则 [recordSystemToBitmap] 栅格化并放入(LRU 自动回收远离视口的)。
 * 2. 预生成当前 system 前后各 ±1 行的 bitmap,减少滚动时的生成抖动。
 * 3. [drawImage] 做 1 次纹理 blit,alpha 按 [curSysIdx] 设行级卡拉OK渐隐(当前1.0/过去0.48/未来0.28)。
 *
 * @param phScale layout 宽 → 屏幕宽 的缩放(= scale,传名不同仅为语义清晰:phScale 是布局期算的)。
 */
private fun DrawScope.blitSystemBitmaps(
    cache: SystemBitmapCache,
    layout: ScoreSheetLayout, mode: ScoreMode, curSysIdx: Int, bracePadPx: Float, phScale: Float,
    scrollOffsetPx: Float, viewportHeightPx: Float, scale: Float, bufferPx: Float,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection?,
) {
    if (layout.systems.isEmpty()) return
    for ((i, sys) in layout.systems.withIndex()) {
        val sysTopOnScreen = (sys.yTop * scale).toFloat() - scrollOffsetPx
        val sysBotOnScreen = ((sys.yTop + sys.height) * scale).toFloat() - scrollOffsetPx
        if (sysBotOnScreen < -bufferPx || sysTopOnScreen > viewportHeightPx + bufferPx) continue
        // 行级卡拉OK渐隐 alpha
        val sysAlpha = when {
            curSysIdx < 0 -> 1f; i == curSysIdx -> 1f; i < curSysIdx -> 0.48f; else -> 0.28f
        }
        // 取/生成 bitmap(未命中则栅格化)。±1 行预生成:减少滚动抖动。
        var bmp = cache.get(i)
        if (bmp == null) {
            bmp = recordSystemToBitmap(layout, mode, scale, bracePadPx, i)
            cache.put(i, bmp)
            // 预生成相邻行(只在它们也未命中时,避免每帧重复尝试)
            for (adj in listOf(i - 1, i + 1)) {
                if (adj in layout.systems.indices && cache.get(adj) == null) {
                    cache.put(adj, recordSystemToBitmap(layout, mode, scale, bracePadPx, adj))
                }
            }
        }
        // 1 次纹理 blit 替代几百个 drawCall。
        // 用 nativeCanvas.drawBitmap(软件位图)替代 Compose drawImage——后者在 MiTV 等弱 GPU 设备上
        // 对软件位图的硬件加速支持不一致。drawBitmap 直接走 native 路径,可靠且 alpha 由 Paint 控制。
        // Paint 按 alpha 桶缓存(卡拉OK仅 3 档:1.0/0.48/0.28),避免每帧 new。
        // ★ dstOffset.y 用全页坐标(sys.yTop*scale),不减 scrollOffsetPx——
        //   PracticeScreen 的 verticalScroll 已处理滚动(Canvas 整体跟随),Canvas 内部用全页坐标。
        //   sysTopOnScreen(含 -scrollOffsetPx)只用于上面的视口裁剪判断。
        val nc = drawContext.canvas.nativeCanvas
        val sysTop = (sys.yTop * scale).toFloat()
        val sysBot = ((sys.yTop + sys.height) * scale).toFloat()
        if (abSelection == null) {
            nc.drawBitmap(bmp.asAndroidBitmap(), 0f, sysTop, blitPaint(alphaBucket(sysAlpha)))
        } else {
            // 选区外半透明(类似非当前行的渐隐),选区内保持完全不透明
            val outsideAlpha = 0.28f
            nc.drawBitmap(bmp.asAndroidBitmap(), 0f, sysTop, blitPaint(alphaBucket(outsideAlpha)))
            val sysStart = sys.startMeasure
            val sysLast = sysStart + sys.measureCount - 1
            val selStart = maxOf(abSelection.startMeasure, sysStart)
            val selEnd = minOf(abSelection.endMeasure, sysLast)
            if (selStart <= selEnd) {
                val bl = sys.trebleLayout.barLines
                if (bl.size >= 2) {
                    val idx1 = (selStart - sysStart).coerceIn(0, bl.size - 1)
                    val idx2 = (selEnd - sysStart + 1).coerceIn(0, bl.size - 1)
                    val x1 = (bl[idx1] * scale).toFloat() + bracePadPx
                    val x2 = (bl[idx2] * scale).toFloat() + bracePadPx
                    if (x2 > x1) {
                        val save = nc.save()
                        nc.clipRect(x1, sysTop, x2, sysBot)
                        nc.drawBitmap(bmp.asAndroidBitmap(), 0f, sysTop, blitPaint(100))
                        nc.restoreToCount(save)
                    }
                }
            }
        }
    }
}

/**
 * AB 遮罩灰矩形:对不在 [abSelection] 选区内的小节画 [AbDim] 灰罩,盖在静态 bitmap 之上。
 * 从原 drawStaticScore 抽出(原来混在静态循环里,现独立为动态层,因 abSelection 非每帧变但需在 bitmap 上)。
 */
private fun DrawScope.drawAbDimOverlay(
    layout: ScoreSheetLayout, abSelection: com.musicsheet.tv.ui.practice.AbSelection,
    bracePadPx: Float, scrollOffsetPx: Float, viewportHeightPx: Float, scale: Float, bufferPx: Float,
) {
    for (sys in layout.systems) {
        val sysTopOnScreen = (sys.yTop * scale).toFloat() - scrollOffsetPx
        val sysBotOnScreen = ((sys.yTop + sys.height) * scale).toFloat() - scrollOffsetPx
        if (sysBotOnScreen < -bufferPx || sysTopOnScreen > viewportHeightPx + bufferPx) continue
        val bassOffY = (sys.yTop + sys.bassTranslateY).toFloat()
        val topY = (sys.yTop + sys.trebleLayout.staffTop) * scale
        val botY = bassOffY * scale + sys.bassLayout.staffBottom * scale
        for (mi in sys.startMeasure until sys.startMeasure + sys.measureCount) {
            val localM = mi - sys.startMeasure
            val barIdx = localM.coerceIn(0, sys.trebleLayout.barLines.size - 2)
            val x1 = sys.trebleLayout.barLines[barIdx] * scale + bracePadPx
            val x2 = sys.trebleLayout.barLines[barIdx + 1] * scale + bracePadPx
            val inSel = mi >= abSelection.startMeasure && mi <= abSelection.endMeasure
            if (!inSel) continue
            // 选中区域像文本选区一样亮起淡蓝底;选区外保持原样(不再压灰)
            drawRect(
                com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.12f),
                androidx.compose.ui.geometry.Offset(x1.toFloat(), topY.toFloat()),
                androidx.compose.ui.geometry.Size((x2 - x1).toFloat(), (botY - topY).toFloat()),
            )
        }
    }
}

/**
 * 录制单个 system 的静态谱面到 [android.graphics.Canvas]。
 *
 * 用 `canvas.translate(0, -(sys.yTop*scale))` 把全页绝对坐标系平移到"以本 system 左上角为原点",
 * 这样 [drawStaticScore] 里所有基于 `sys.yTop` 的绝对坐标计算逻辑无需改动即可复用。
 * bitmap 内坐标系: (0,0) = 本 system 的 yTop,宽度 = layout.width*scale+bracePad*2,高度 = sys.height*scale。
 *
 * alpha 全部 1.0——卡拉OK渐隐(当前1.0/过去0.48/未来0.28)不烘焙进 bitmap,
 * 改由绘制时 [androidx.compose.ui.graphics.drawscope.DrawScope.drawImage] 的 alpha 参数按 system 独立设。
 *
 * @param sysIdx 要录制的 system 索引。
 */
private fun recordOneSystemToCanvas(
    canvas: android.graphics.Canvas,
    layout: ScoreSheetLayout, mode: ScoreMode, scale: Float, bracePadPx: Float,
    sysIdx: Int,
) {
    val sys = layout.systems[sysIdx]
    val i = sysIdx
    val showStaff = mode != ScoreMode.JIANPU
    // 平移到 system 原点:后续所有 offY 仍用 sys.yTop(全页绝对),translate 抵消它。
    val sysTopPx = (sys.yTop * scale).toFloat()
    canvas.save()
    canvas.translate(0f, -sysTopPx)
    if (showStaff) {
        val trebleOffY = ((sys.yTop + sys.trebleLayout.viewBoxYOffset) * scale).toFloat()
        val bassOffY = ((sys.yTop + sys.bassTranslateY) * scale).toFloat()
        drawStaffOpsToCanvas(canvas, layout.trebleOps[i], scale, bracePadPx, trebleOffY, 1f)
        drawStaffOpsToCanvas(canvas, layout.bassOps[i], scale, bracePadPx, bassOffY, 1f)
    }
    if (mode == ScoreMode.BOTH && i < layout.jianpuOps.size) {
        // #2 修复数字带纵向错位:renderDigitBand 生成时 baseline 已含 staffBottom+bandBaselineOffset
        //   (见 computeSheetLayout),ops 内部 y 已是与五线谱同一坐标系的绝对值。
        //   故绘制 offsetY 必须与对应五线谱 ops 一致(treble=yTop+viewBoxYOffset,bass=yTop+bassTranslateY),
        //   不能再叠加 staffBottom+bandBaselineOffset,否则双重累加把数字带推到下一行位置。
        val tBandOffY = ((sys.yTop + sys.trebleLayout.viewBoxYOffset) * scale).toFloat()
        drawStaffOpsToCanvas(canvas, layout.jianpuOps[i], scale, bracePadPx, tBandOffY, 1f)
        if (i < layout.bassJianpuOps.size) {
            val bBandOffY = ((sys.yTop + sys.bassTranslateY) * scale).toFloat()
            drawStaffOpsToCanvas(canvas, layout.bassJianpuOps[i], scale, bracePadPx, bBandOffY, 1f)
        }
    } else if (mode == ScoreMode.JIANPU) {
        val tJpOffY = ((sys.yTop + sys.trebleLayout.jianpuTop) * scale).toFloat()
        drawStaffOpsToCanvas(canvas, layout.jianpuOps[i], scale, bracePadPx, tJpOffY, 1f)
        if (i < layout.bassJianpuOps.size) {
            val bJpOffY = ((sys.yTop + sys.bassTranslateY + sys.bassLayout.jianpuTop) * scale).toFloat()
            drawStaffOpsToCanvas(canvas, layout.bassJianpuOps[i], scale, bracePadPx, bJpOffY, 1f)
        }
    }
    if (showStaff && i < layout.systemLineOps.size) {
        drawStaffOpsToCanvas(canvas, layout.systemLineOps[i], scale, bracePadPx, 0f, 1f)
    }
    drawStaffOpsToCanvas(canvas, listOf(layout.braceOps[i]), scale, bracePadPx, 0f, 1f)
    canvas.restore()
}

/**
 * 栅格化单个 system 为 [ImageBitmap](只在 score/mode/lineWidth 变时调,结果进 [SystemBitmapCache])。
 *
 * 每帧绘制时由 [ScoreSheet] 的 Canvas lambda 调
 * [androidx.compose.ui.graphics.drawscope.DrawScope.drawImage] 做 1 次纹理 blit,
 * 替代几百个 drawText/drawRect/drawRoundRect。
 *
 * @return bitmap,宽度 = layout.width*scale+bracePad*2,高度 = sys.height*scale(均 coerce ≥1 防崩)。
 */
private fun recordSystemToBitmap(
    layout: ScoreSheetLayout, mode: ScoreMode, scale: Float, bracePadPx: Float,
    sysIdx: Int,
): ImageBitmap {
    val sys = layout.systems[sysIdx]
    val w = ((layout.width * scale).toInt() + (bracePadPx * 2).toInt()).coerceAtLeast(1)
    val h = ((sys.height * scale).toInt()).coerceAtLeast(1)
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    recordOneSystemToCanvas(canvas, layout, mode, scale, bracePadPx, sysIdx)
    return bmp.asImageBitmap()
}

/** DrawOp 列表 → android.graphics.Canvas 直接绘制（Picture 录制用，不经过 Compose DrawScope） */
private fun drawStaffOpsToCanvas(
    canvas: android.graphics.Canvas,
    ops: List<DrawOp>,
    scale: Float, offsetX: Float, offsetY: Float, alpha: Float,
) {
    val sc = scale
    for (op in ops) {
        when (op) {
            is DrawOp.Line -> {
                val p = com.musicsheet.tv.render.staff.geomPaint(op.stroke, (op.strokeWidth * sc).toFloat(),
                    android.graphics.Paint.Style.STROKE, alpha)
                canvas.drawLine(
                    (offsetX + (op.x1 * sc).toFloat()), (offsetY + (op.y1 * sc).toFloat()),
                    (offsetX + (op.x2 * sc).toFloat()), (offsetY + (op.y2 * sc).toFloat()), p)
            }
            is DrawOp.Rect -> {
                val l = offsetX + (op.x * sc).toFloat()
                val t = offsetY + (op.y * sc).toFloat()
                val r = offsetX + ((op.x + op.w) * sc).toFloat()
                val b = offsetY + ((op.y + op.h) * sc).toFloat()
                if (op.fill != com.musicsheet.tv.render.staff.NONE) {
                    canvas.drawRect(l, t, r, b,
                        com.musicsheet.tv.render.staff.geomPaint(op.fill, 0f,
                            android.graphics.Paint.Style.FILL, alpha))
                }
                if (op.stroke != com.musicsheet.tv.render.staff.NONE) {
                    canvas.drawRect(l, t, r, b,
                        com.musicsheet.tv.render.staff.geomPaint(op.stroke, (op.strokeWidth * sc).toFloat(),
                            android.graphics.Paint.Style.STROKE, alpha))
                }
            }
            is DrawOp.Glyph -> {
                val align = when (op.anchor) {
                    com.musicsheet.tv.render.staff.TextAnchor.START -> android.graphics.Paint.Align.LEFT
                    com.musicsheet.tv.render.staff.TextAnchor.MIDDLE -> android.graphics.Paint.Align.CENTER
                    com.musicsheet.tv.render.staff.TextAnchor.END -> android.graphics.Paint.Align.RIGHT
                }
                val p = com.musicsheet.tv.render.staff.textPaint(op.fill, (op.fontSize * sc).toFloat(), align,
                    com.musicsheet.tv.App.bravuraTypeface, 0, alpha)
                canvas.drawText(op.char, offsetX + (op.x * sc).toFloat(), offsetY + (op.y * sc).toFloat(), p)
            }
            is DrawOp.Text -> {
                val align = when (op.anchor) {
                    com.musicsheet.tv.render.staff.TextAnchor.START -> android.graphics.Paint.Align.LEFT
                    com.musicsheet.tv.render.staff.TextAnchor.MIDDLE -> android.graphics.Paint.Align.CENTER
                    com.musicsheet.tv.render.staff.TextAnchor.END -> android.graphics.Paint.Align.RIGHT
                }
                val p = com.musicsheet.tv.render.staff.textPaint(op.fill, (op.fontSize * sc).toFloat(), align,
                    android.graphics.Typeface.SERIF, 1, alpha)
                canvas.drawText(op.text, offsetX + (op.x * sc).toFloat(), offsetY + (op.y * sc).toFloat(), p)
            }
            is DrawOp.Circle -> {
                val p = com.musicsheet.tv.render.staff.geomPaint(op.fill, 0f,
                    android.graphics.Paint.Style.FILL, alpha)
                canvas.drawCircle(offsetX + (op.cx * sc).toFloat(), offsetY + (op.cy * sc).toFloat(),
                    (op.r * sc).toFloat(), p)
            }
            is DrawOp.Polygon -> {
                if (op.points.isEmpty()) continue
                val path = android.graphics.Path()
                path.moveTo(
                    (offsetX + (op.points[0].first * sc).toFloat()),
                    (offsetY + (op.points[0].second * sc).toFloat()))
                for (j in 1 until op.points.size) {
                    path.lineTo(
                        (offsetX + (op.points[j].first * sc).toFloat()),
                        (offsetY + (op.points[j].second * sc).toFloat()))
                }
                path.close()
                canvas.drawPath(path, com.musicsheet.tv.render.staff.geomPaint(op.fill, 0f,
                    android.graphics.Paint.Style.FILL, alpha))
            }
            is DrawOp.Path -> {
                // tie 连结弧/简谱弧线:解析 "M x y Q mx my x2 y2" → android.graphics.Path。
                // 与 Compose 路径(StaffCanvas.parseComposePath)共用 parseSvgPath,保证两路绘制像素一致。
                val cmds = com.musicsheet.tv.render.staff.parseSvgPath(op.d)
                if (cmds.isNotEmpty()) {
                    val path = android.graphics.Path()
                    for (cmd in cmds) {
                        when (cmd) {
                            is com.musicsheet.tv.render.staff.SvgPathCmd.M -> path.moveTo(
                                (offsetX + cmd.x * sc).toFloat(),
                                (offsetY + cmd.y * sc).toFloat())
                            is com.musicsheet.tv.render.staff.SvgPathCmd.Q -> path.quadTo(
                                (offsetX + cmd.c1x * sc).toFloat(), (offsetY + cmd.c1y * sc).toFloat(),
                                (offsetX + cmd.x * sc).toFloat(), (offsetY + cmd.y * sc).toFloat())
                        }
                    }
                    if (op.fill != com.musicsheet.tv.render.staff.NONE) {
                        canvas.drawPath(path, com.musicsheet.tv.render.staff.geomPaint(op.fill, 0f,
                            android.graphics.Paint.Style.FILL, alpha))
                    }
                    if (op.stroke != com.musicsheet.tv.render.staff.NONE) {
                        val strokePaint = com.musicsheet.tv.render.staff.geomPaint(op.stroke, (op.strokeWidth * sc).toFloat(),
                            android.graphics.Paint.Style.STROKE, alpha)
                        strokePaint.strokeCap = android.graphics.Paint.Cap.ROUND
                        strokePaint.strokeJoin = android.graphics.Paint.Join.ROUND
                        canvas.drawPath(path, strokePaint)
                    }
                }
            }
        }
    }
}

/** 播放头逐帧状态:记录上一帧 beat(识别 seek/AB 跳变与前瞻冻结帧);
 *  横向位置直接按 beat 插值(对齐 Web updatePlayhead,不用 Animatable 避免启动延迟)。 */
class PlayheadState {
    var lastBeat: Float = Float.NaN
}

/** 播放头提前量(ms):离下一 onset 最后 min(此值,本段间隔) 时间内线性滑向下一音。 */
private const val PLAYHEAD_LEAD_MS = 100.0

/**
 * 跟弹用的线性插值:在相邻两个 mergedStarts 之间按拍位插值 x;行尾没有下一个音时停在最后一个音。
 * beat 是 Float 转来,三连音拍位误差可能超过 BEAT_EPS,锚点查找用 1e-3 容差。
 */
private fun followInterpolatedX(on: SysOnsets, beatInSys: Double): Double? {
    val eps = 1e-3
    var cur = -1
    for (k in on.mergedStarts.indices) {
        if (on.mergedStarts[k] <= beatInSys + eps) cur = k else break
    }
    if (cur < 0 || cur >= on.mergedX.size) return null
    val anchorStart = on.mergedStarts[cur]
    val anchorX = on.mergedX[cur]
    val next = cur + 1
    if (next < on.mergedStarts.size && next < on.mergedX.size) {
        val nextStart = on.mergedStarts[next]
        val gap = nextStart - anchorStart
        if (gap > 1e-9) {
            val p = ((beatInSys - anchorStart) / gap).coerceIn(0.0, 1.0)
            return anchorX + (on.mergedX[next] - anchorX) * p
        }
    }
    return anchorX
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
    val eps = com.musicsheet.tv.core.model.BEAT_EPS
    val onsets = systems.map { sys ->
        val ts = com.musicsheet.tv.core.model.noteStartBeats(sys.treblePiece).toDoubleArray()
        val tx = sys.trebleLayout.noteX.toDoubleArray()
        val bs = com.musicsheet.tv.core.model.noteStartBeats(sys.bassPiece).toDoubleArray()
        val bx = sys.bassLayout.noteX.toDoubleArray()
        // 合并两组 onset:按时间排序,同拍去重(bass 后写覆盖,与旧查找逻辑一致)。
        val pairs = ArrayList<Pair<Double, Double>>(ts.size + bs.size)
        for (i in ts.indices) if (i < tx.size) pairs.add(ts[i] to tx[i])
        for (i in bs.indices) if (i < bx.size) pairs.add(bs[i] to bx[i])
        pairs.sortBy { it.first }
        val ms = ArrayList<Double>()
        val mx = ArrayList<Double>()
        for ((s, x) in pairs) {
            if (ms.isNotEmpty() && kotlin.math.abs(s - ms[ms.size - 1]) <= eps) {
                ms[ms.size - 1] = s; mx[mx.size - 1] = x
            } else {
                ms.add(s); mx.add(x)
            }
        }
        SysOnsets(
            trebleStarts = ts,
            trebleNoteX = tx,
            bassStarts = bs,
            bassNoteX = bx,
            beatStart = sys.beatStart,
            mergedStarts = ms.toDoubleArray(),
            mergedX = mx.toDoubleArray(),
        )
    }
    // #6 totalHeight +16 顶部留白(对齐 Web score-sheet.ts:813: totalHeight = cumY - SYSTEM_GAP + 16)
    val totalHeight = if (systems.isEmpty()) 0.0 else
        systems.last().yTop + systems.last().height + 16.0
    // #4 横向可见边界建模(对齐 Web renderScore :780-787):
    //   minVisibleX = 各系统 brace 墨迹左界最小值;maxVisibleX = 终止线右界(contentRight);
    //   outerPad = maxStaffSpace × 5.0;viewBoxX = minVisibleX - outerPad;
    //   totalWidth = maxVisibleX + outerPad - viewBoxX。绘制时所有 x 平移 -viewBoxX*scale。
    var minVisibleX = Double.MAX_VALUE
    var maxVisibleX = 0.0
    var maxStaffSpace = 0.0
    for (sys in systems) {
        val lay = sys.trebleLayout
        val ss = lay.staffSpace
        if (ss > maxStaffSpace) maxStaffSpace = ss
        // brace 墨迹左界 = (staffLeftX - braceHalfW - ss) - braceHalfW(对齐 Web renderBrace minX)
        val topY = sys.yTop + lay.viewBoxYOffset + lay.staffTop
        val botY = sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom
        val fs = (botY - topY) * 1.02
        val braceHalfW = 0.084 * fs / 2.0
        val braceMinX = lay.staffLeftX - braceHalfW - ss - braceHalfW
        if (braceMinX < minVisibleX) minVisibleX = braceMinX
        if (lay.contentRight > maxVisibleX) maxVisibleX = lay.contentRight
    }
    if (systems.isEmpty()) { minVisibleX = 0.0; maxVisibleX = lineWidth }
    val outerPad = maxStaffSpace * 5.0
    val viewBoxX = minVisibleX - outerPad
    val totalWidth = maxOf(1.0, maxVisibleX + outerPad - viewBoxX)
    return ScoreSheetLayout(systems, totalHeight, trebleOps, bassOps, jianpuOps, bassJianpuOps, braceOps, systemLineOps, onsets, totalWidth, viewBoxX)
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
    alpha: Float = 1f,
) {
    val starts = com.musicsheet.tv.core.model.noteStartBeats(piece)
    val curIdx = com.musicsheet.tv.ui.practice.coords.noteIndexAtBeat(beatInSys, starts, piece.notes)
    if (curIdx < 0) return
    // 和弦:同 chordId 且同一时间位的全部高亮(对齐 Web expand())。逐个用其真实 noteX 重绘 accent 色 glyph。
    // 不能只按 chordId 全行扫描 —— 同 system 内不同小节可能复用同一 chordId,需用 starts 限定同起始拍。
    val ss = layout.staffSpace
    val fs = (layout.fontSize * scale).toFloat()
    val notes = piece.notes
    val chordId = notes[curIdx].chordId
    val indices = if (chordId != null) {
        val headStart = starts.getOrNull(curIdx)
        val eps = com.musicsheet.tv.core.model.BEAT_EPS
        notes.indices.filter { i ->
            if (notes[i].chordId != chordId) return@filter false
            val st = starts.getOrNull(i)
            headStart == null || st == null || kotlin.math.abs(st - headStart) <= eps
        }
    } else listOf(curIdx)
    for (i in indices) {
        val n = notes[i]
        if (n.midi == null) continue
        if (i >= layout.noteX.size) continue
        val cx = (layout.noteX[i] * scale).toFloat() + offsetX
        val pitch = com.musicsheet.tv.core.theory.resolvePitch(n.midi, piece.clef, piece.key, null)
        val cy = (staffBaseY + com.musicsheet.tv.render.staff.stepToY(pitch.step, layout.bottomLineY, ss)) * scale
        drawNoteheadHighlight(n.duration, cx, cy.toFloat(), fs, alpha)
    }
}

/**
 * AB 边界标记:实心 accent 圆 + 白边 + 白字 A/B,贴选区首末行五线顶上方。
 * A 在起始小节左小节线,B 在结束小节右小节线(即边界模型 [start, end+1))。
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAbMark(
    layout: ScoreSheetLayout,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection,
    scale: Float,
    offsetX: Float = 0f,
) {
    drawAbMarkAtPosition(layout, abSelection.startMeasure, false, 'A', scale, offsetX)
    val endSys = layout.systems.firstOrNull {
        abSelection.endMeasure >= it.startMeasure && abSelection.endMeasure < it.startMeasure + it.measureCount
    }
    val endAtRowEnd = endSys != null &&
        abSelection.endMeasure - endSys.startMeasure == endSys.measureCount - 1
    drawAbMarkAtPosition(layout, abSelection.endMeasure + 1, endAtRowEnd, 'B', scale, offsetX)
}

/** 在指定小节线位置画 A/B 标记圆点(支持换行处的行尾位置) */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAbMarkAtPosition(
    layout: ScoreSheetLayout,
    boundary: Int,
    atRowEnd: Boolean,
    label: Char,
    scale: Float,
    offsetX: Float = 0f,
) {
    if (layout.systems.isEmpty()) return
    val total = layout.systems.last().startMeasure + layout.systems.last().measureCount
    val (sysIdx, localBar) = resolveAbCursorPos(layout.systems, boundary, atRowEnd, total)
    if (sysIdx < 0) return
    val r = 9.5f
    val markerGap = 8f
    val endPad = (layout.systems.firstOrNull()?.trebleLayout?.staffSpace?.toFloat() ?: 11.5f) * 0.95f
    val sys = layout.systems[sysIdx]
    val bl = sys.trebleLayout.barLines
    val barIdx = localBar.coerceIn(0, (bl.size - 1).coerceAtLeast(0))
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

/** 选区光标位置解析:全局边界 + 行尾标记 → (system 下标, 行内小节线位置) */
private fun resolveAbCursorPos(
    systems: List<SystemGeom>,
    boundary: Int,
    rowEnd: Boolean,
    totalMeasures: Int,
): Pair<Int, Int> {
    if (systems.isEmpty()) return -1 to 0
    if (rowEnd) {
        val idx = systems.indexOfFirst { it.startMeasure + it.measureCount == boundary }
        if (idx >= 0) return idx to systems[idx].measureCount
    }
    if (boundary >= totalMeasures) {
        val idx = systems.lastIndex
        return idx to systems[idx].measureCount
    }
    val idx = systems.indexOfFirst { boundary >= it.startMeasure && boundary < it.startMeasure + it.measureCount }
    if (idx < 0) return -1 to 0
    return idx to (boundary - systems[idx].startMeasure)
}

/** 选中范围虚线框(每个系统选中的连续小节范围各画一圈,清晰但不喧宾夺主) */
private val abSelectDashEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 5f), 0f)

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAbSelectionFrame(
    layout: ScoreSheetLayout,
    abSelection: com.musicsheet.tv.ui.practice.AbSelection,
    scale: Float,
    offsetX: Float = 0f,
) {
    for (sys in layout.systems) {
        val sysStart = sys.startMeasure
        val sysLast = sysStart + sys.measureCount - 1
        val selStart = maxOf(abSelection.startMeasure, sysStart)
        val selEnd = minOf(abSelection.endMeasure, sysLast)
        if (selStart > selEnd) continue
        val bl = sys.trebleLayout.barLines
        if (bl.size < 2) continue
        val idx1 = (selStart - sysStart).coerceIn(0, bl.size - 1)
        val idx2 = (selEnd - sysStart + 1).coerceIn(0, bl.size - 1)
        val x1 = (bl[idx1] * scale).toFloat() + offsetX
        val x2 = (bl[idx2] * scale).toFloat() + offsetX
        val topY = ((sys.yTop + sys.trebleLayout.staffTop) * scale).toFloat() - 4f
        val botY = ((sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom) * scale).toFloat() + 4f
        if (x2 <= x1 || botY <= topY) continue
        drawRoundRect(
            color = com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.9f),
            topLeft = androidx.compose.ui.geometry.Offset(x1, topY),
            size = androidx.compose.ui.geometry.Size(x2 - x1, botY - topY),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f, 4f),
            style = androidx.compose.ui.graphics.drawscope.Stroke(
                width = 2f,
                pathEffect = abSelectDashEffect,
            ),
        )
    }
}
