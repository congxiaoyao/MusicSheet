package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.durationBeats
import com.musicsheet.tv.core.model.noteStartBeats
import com.musicsheet.tv.ui.practice.coords.KeyRange
import com.musicsheet.tv.ui.practice.coords.isBlack
import com.musicsheet.tv.ui.practice.coords.midiToX
import com.musicsheet.tv.ui.practice.coords.noteWidth
import com.musicsheet.tv.ui.practice.coords.highlightMidi
import com.musicsheet.tv.ui.practice.coords.FingeringMode
import com.musicsheet.tv.core.model.KeySig

// 瀑布(下落音符)—— 移植自 Web waterfall.ts
// ★性能关键:单 Canvas drawBehind 直绘,每帧遍历所有 FallNote 重算位置,不用 N 个 Composable。
// 所有视觉 = beat 的纯函数。

// 常量(对齐 waterfall.ts:74-82)
private const val PX_PER_BEAT = 170f       // 每拍下落像素
private const val BLOCK_H_FACTOR = 1.0f    // 方块高 = duration × PX_PER_BEAT × factor。★必须 ≤1.0
private const val BLOCK_H_MIN = 20f        // 最小方块高
private const val VIS_DIST_MAX = 3.5f      // 预看窗口(拍)

/** 下落音符数据。note 保留原始音符(含 accidental),供 cfixed 指法 highlightMidi 映射用 */
data class FallNote(val midi: Int, val beat: Double, val duration: Double, val hand: Char, val note: Note)

/** 从 Piece 解析下落音符。treble→'R', bass→'L'。不合并重复音(保留颤音节奏感) */
fun parseFallNotes(treblePiece: Piece, bassPiece: Piece): List<FallNote> {
    val out = mutableListOf<FallNote>()
    // treble = R
    val trebleStarts = noteStartBeats(treblePiece)
    treblePiece.treble.forEachIndexed { i, n ->
        if (n.midi != null) out.add(FallNote(n.midi, trebleStarts[i], durationBeats(n), 'R', n))
    }
    // bass = L
    val bassStarts = noteStartBeats(bassPiece)
    bassPiece.bass.forEachIndexed { i, n ->
        if (n.midi != null) out.add(FallNote(n.midi, bassStarts[i], durationBeats(n), 'L', n))
    }
    return out
}

/**
 * 瀑布 Canvas 绘制(浮层式:跟随当前乐谱行底,对齐 Web .pa-fall)。
 * @param currentBeat 当前 beat(音频时钟驱动)
 * @param fallNotes 下落音符数据(缓存,不每帧重算)
 * @param range 键盘音域(水平对齐用)
 * @param whiteW 白键宽(水平对齐用)
 * @param handFilter 手过滤('B'/'R'/'L')
 * @param topY 瀑布区上边界在 overlay 内的 y(= 当前行底,动态跟随)
 * @param hitY 判定线 y(= 键盘顶,overlay 内)
 */
@Composable
fun Waterfall(
    currentBeat: Float,
    fallNotes: List<FallNote>,
    range: KeyRange,
    whiteW: Float,
    handFilter: Char,
    topY: Float,
    hitY: Float,
    fingering: FingeringMode,
    key: KeySig,
    /** 跟弹当前步已按对的原始 midi(对应方块画绿) */
    hitMidis: Set<Int> = emptySet(),
    /** 跟弹当前步拍位(与 hitMidis 一起匹配方块) */
    hitStepBeat: Double? = null,
    modifier: Modifier = Modifier,
) {
    // 入场动画:纯 opacity(不用 transform,避免坐标读错导致方块区错位,对齐 Web commit c2b5090)
    val enterAlpha = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        enterAlpha.animateTo(1f, animationSpec = androidx.compose.animation.core.tween(220, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
    }
    Canvas(modifier = modifier
        .fillMaxSize()
        .graphicsLayer { this.alpha = enterAlpha.value }
    ) {
        // 半透明渐变背景(从行底透出谱子,对齐 .pa-fall linear-gradient)
        // 【P2-3】顶部渐隐:Web .pa-fall 的 mask-image 让背景在顶部 40px 内淡出。
        //   ★ 这里**不需要**额外 mask 层 —— FallGrad0 本身就是 0x00F8FAFD(alpha=0),
        //     渐变从完全透明起步已等效实现了淡入,顶部天然无硬边。
        //   (曾试过叠一层 BlendMode.DstOut 做 mask,结果把同一 window 下方已绘制的
        //    谱面纸面一起擦掉了 —— 模拟器截图显示纸面在瀑布区顶部齐平截断,故移除。)
        if (hitY > topY) {
            drawRect(
                brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                    0f to com.musicsheet.tv.ui.theme.FallGrad0,
                    0.38f to com.musicsheet.tv.ui.theme.FallGrad1,
                    0.78f to com.musicsheet.tv.ui.theme.FallGrad2,
                    1f to com.musicsheet.tv.ui.theme.FallGrad3,
                    startY = topY, endY = hitY,
                ),
                topLeft = Offset(0f, topY),
                size = androidx.compose.ui.geometry.Size(size.width, hitY - topY),
            )
            // 对齐 Web .pa-fall 的 overflow:hidden —— 方块只在 [当前行底 topY, 键盘顶 hitY]
            // 区域内可见;之前 Canvas 满屏没裁切,方块在行底上方也继续画,看起来像从屏幕顶端掉下来。
            clipRect(left = 0f, top = topY, right = size.width, bottom = hitY) {
                drawWaterfall(currentBeat.toDouble(), fallNotes, range, whiteW, handFilter, topY, hitY, size.width, fingering, key,
                    hitMidis, hitStepBeat)
            }
        }
    }
}

/** 瀑布区顶部渐隐高度(px),对齐 Web .pa-fall mask-image: linear-gradient(transparent 0, #000 40px)。 */
private const val FALL_MASK_H = 40f

// R/L 瀑布方块渐变 Brush 常量(无 alpha——alpha 由 drawRoundRect 的 alpha 参数按方块独立设,
// 替代原每帧每方块 new Brush.verticalGradient(含 3 个 Color.copy(alpha)))。
// 颜色三元组对齐 Theme/Color.kt:HandRight/Light/Strong,stop 位置固定 0/0.65/1。
internal val RightBlockBrush = androidx.compose.ui.graphics.Brush.verticalGradient(
    0f to com.musicsheet.tv.ui.theme.HandRightLight,
    0.65f to com.musicsheet.tv.ui.theme.HandRight,
    1f to com.musicsheet.tv.ui.theme.HandRightStrong,
)
internal val LeftBlockBrush = androidx.compose.ui.graphics.Brush.verticalGradient(
    0f to com.musicsheet.tv.ui.theme.HandLeftLight,
    0.65f to com.musicsheet.tv.ui.theme.HandLeft,
    1f to com.musicsheet.tv.ui.theme.HandLeftStrong,
)

private fun DrawScope.drawWaterfall(
    beat: Double, notes: List<FallNote>, range: KeyRange, whiteW: Float,
    handFilter: Char, topY: Float, hitY: Float, canvasWidth: Float,
    fingering: FingeringMode, key: KeySig,
    hitMidis: Set<Int>, hitStepBeat: Double?,
) {
    val totalKeysW = whiteKeysCount(range) * whiteW
    val offsetX = (canvasWidth - totalKeysW) / 2f  // 居中对齐键盘
    val cornerR = 4f
    // 顶部 40px mask 渐变淡出(对齐 .pa-fall mask-image:transparent 0,#000 40px):
    // 方块 yTop 接近 topY 时透明度降到 0。maskH = 区域顶 40px 内线性淡入。
    val maskH = FALL_MASK_H
    // 【P2-1】方块音名标签字号(对齐 .wf-note font-size:9px/700),随键宽缩放并 clamp。
    val labelSize = (whiteW * 0.22f).coerceIn(8f, 14f)

    for (n in notes) {
        // 手过滤
        if (handFilter != 'B' && n.hand != handFilter) continue
        val dist = (n.beat - beat).toFloat()  // 未来正,过去负
        // 可见性:dist < VIS_DIST_MAX 且 dist > -max(duration, 0.5)
        if (dist >= VIS_DIST_MAX) continue
        if (dist <= -maxOf(n.duration.toFloat(), 0.5f)) continue

        val bh = maxOf(BLOCK_H_MIN, (n.duration * PX_PER_BEAT * BLOCK_H_FACTOR).toFloat())
        val yTop = hitY - bh - dist * PX_PER_BEAT
        // 完全在可视区外(行底上方 / 键盘下方)直接跳过(裁切兜底,省绘制)。
        if (yTop + bh <= topY || yTop >= hitY) continue
        // 指法映射:cfixed(移调)时把真实 midi 经 highlightMidi 映射到 C 调白键位置。
        // 与键盘高亮同套映射(PracticeScreen activeKeys 也走 highlightMidi),保证方块与琴键落点一致。
        val dispMidi = highlightMidi(n.note, key, fingering) ?: n.midi
        // 水平位置(与键盘同函数)
        val x = offsetX + midiToX(dispMidi, range, whiteW)
        val w = noteWidth(dispMidi, whiteW)
        // 不透明度
        val opacity = if (dist >= 0) {
            minOf(1f, 1f - dist * 0.16f)  // 未来淡入
        } else {
            maxOf(0f, 1f - (-dist / n.duration.toFloat()))  // 过去淡出
        }
        // 顶部 mask:近似 Web mask-image linear-gradient(transparent 0, #000 40px)。
        // 用方块【底边】进入 [topY, topY+maskH] 的进度做整块淡入:
        //   - 底边刚到 topY 时 alpha=0,继续下落 40px 内平滑升到 1 → 不会在跨越 topY 时跳变;
        //   - 长方块底边深在区域内时会直接完整显示(顶端由 clipRect 裁掉),不会被整块藏掉。
        // (之前用"跨 topY 前按底边、跨后按顶边"的写法,跨过 topY 瞬间 alpha 从 1 掉到 0,表现为顶部闪烁。)
        val fadeRef = yTop + bh
        val maskAlpha = ((fadeRef - topY) / maskH).coerceIn(0f, 1f)
        // 命中态
        val active = dist <= 0 && dist > -n.duration.toFloat()
        val scale = 1.0f

        // 画方块(渐变背景 + 圆角 6/6/2/2 + 三重阴影,对齐 waterfall.css .wf-note)
        // x 是白键/黑键中心(offsetX+midiToX),drawWaterfallBlock 的 x 是左上角,故需 -drawW/2 居中。
        // (原实现只减 (drawW-w)/2 补偿缩放,漏了中心→左边缘的 -w/2,导致方块整体右移半个键宽)
        val drawW = w * scale
        val drawX = x - drawW / 2f
        val isHit = hitStepBeat != null && hitMidis.isNotEmpty() &&
            kotlin.math.abs(n.beat - hitStepBeat) <= 1e-3 && n.midi in hitMidis
        // 用预缓存常量 Brush(R/L/绿色各 1),alpha 由 drawWaterfallBlock 内部 drawRoundRect(alpha=) 设。
        drawWaterfallBlock(
            x = drawX, yTop = yTop, w = drawW, h = bh,
            isRight = (n.hand == 'R'),
            active = active,
            opacity = opacity * maskAlpha,
            hit = isHit,
        )
        // 【P2-1】方块音名标签(对齐 Web .wf-note textContent = midiName(mapped)):
        //   白字 + 底部对齐 + 轻投影,cfixed 移调模式下显示的是**映射后**的音名(与琴键落点一致)。
        //   仅当方块高度够放字时画(避免十六分音符等短方块被文字撑爆)。
        val blockAlpha = opacity * maskAlpha
        if (bh >= labelSize + 6f && blockAlpha > 0.05f) {
            wfLabelPaint.textSize = labelSize
            wfLabelPaint.alpha = (blockAlpha * 255f).toInt().coerceIn(0, 255)
            drawContext.canvas.nativeCanvas.drawText(
                blockNoteName(dispMidi), x, yTop + bh - 3f, wfLabelPaint,
            )
        }
    }
}

/** 方块音名 Paint(白字 700 + 轻投影,对齐 .wf-note 的 color/#fff + text-shadow)。 */
private val wfLabelPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = android.graphics.Paint.Align.CENTER
    color = android.graphics.Color.WHITE
    typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
    setShadowLayer(1f, 0f, 1f, android.graphics.Color.argb(61, 34, 40, 51))
}

/** midi → 音名(C4 / G♯4),对齐 Web waterfall.ts midiName(L163-166)。 */
private val WF_NAMES = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")
private fun blockNoteName(midi: Int): String =
    WF_NAMES[((midi % 12) + 12) % 12] + (midi / 12 - 1)

private fun whiteKeysCount(range: KeyRange): Int {
    var c = 0
    for (m in range.low..range.high) if (!isBlack(m)) c++
    return c
}
