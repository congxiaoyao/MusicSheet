package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.KeySig
import com.musicsheet.tv.core.theory.noteToJianpu
import com.musicsheet.tv.core.theory.KEYS
import com.musicsheet.tv.ui.practice.coords.KeyRange
import com.musicsheet.tv.ui.practice.coords.blackKeyWidth
import com.musicsheet.tv.ui.practice.coords.blackKeys
import com.musicsheet.tv.ui.practice.coords.isWhite
import com.musicsheet.tv.ui.practice.coords.midiToX
import com.musicsheet.tv.ui.practice.coords.noteWidth
import com.musicsheet.tv.ui.practice.coords.whiteKeys
import com.musicsheet.tv.ui.theme.Accent

// 键盘标注模式
enum class KeyLabels { NAME, SOLFEGE, OCTAVE, NONE }

// 高亮键(midi + 手)
data class ActiveKey(val midi: Int, val hand: Char) // hand: 'R' or 'L'

/** 钢琴键盘组件(Canvas 直绘,对齐 Web keyboard.ts)。
 *  ★ 性能优化(阶段3):静态内容(rail + 所有基础键 base 渐变 + border + inset + C4点 + 标签)栅格化为
 *    1 张 ImageBitmap,每帧只做 1 次 nativeCanvas.drawBitmap blit(替代每帧 ~88 个 drawRect(Brush))。
 *    动态层(active 键 glow + metroPulse 判定线)每帧重画但 drawCall 极少。
 *    实测:叠加谱面优化后 Drawing 7.7ms(详见 docs/perf-baseline.md)。 */
@Composable
fun Keyboard(
    range: KeyRange,
    whiteW: Float,
    labels: KeyLabels = KeyLabels.NAME,
    key: KeySig = KEYS[KeyName.C]!!,
    activeKeys: Set<ActiveKey> = emptySet(),
    metroPulse: Boolean = false,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 140.dp,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(com.musicsheet.tv.ui.theme.KeyboardBg)
            .onSizeChanged { size = it },
    ) {
        if (size.width > 0) {
            val totalW = whiteKeys(range).size * whiteW
            val offsetX = (size.width - totalW) / 2f
            val h = size.height.toFloat()
            val railPx: Float = with(density) { 6.dp.toPx() }

            // ★ 静态键盘 ImageBitmap:rail + 所有基础键(base 渐变 + border + inset + C4点 + 标签)。
            //   只在 range/whiteW/labels/key/尺寸 变时重建,每帧只做 1 次 nativeCanvas.drawBitmap blit。
            //   替代原 drawKeyboard 每帧 ~88 个 drawRect(Brush.verticalGradient)。
            val staticBmp = remember(range, whiteW, labels, key, size) {
                recordStaticKeyboardToBitmap(
                    width = size.width, height = size.height,
                    range = range, whiteW = whiteW, offsetX = offsetX, railPx = railPx,
                    labels = labels, key = key,
                )
            }
            DisposableEffect(range, whiteW, labels, key, size) {
                onDispose { staticBmp.asAndroidBitmap().recycleIfNotRecycled() }
            }

            Canvas(modifier = Modifier.fillMaxWidth().height(height)) {
                // 1. blit 静态键盘 bitmap(1 次纹理 blit)
                drawContext.canvas.nativeCanvas.drawBitmap(staticBmp.asAndroidBitmap(), 0f, 0f, keyboardBlitPaint)
                // 2. 动态层:active 键重新填充 glow 渐变(覆盖静态基础色)+ glow 装饰。
                //   ★ 静态 bitmap 是基础态(白/黑),active 键必须整键重填 glow 渐变才显眼
                //   (对齐基线 drawKeyboard 的 active fill:整个键用 KeyWhiteGlowR/L 渐变)。
                val keyTop = railPx
                val keyH = h - railPx
                val activeMap = activeKeys.associate { it.midi to it.hand }
                var hasActiveWhite = false
                for (midi in whiteKeys(range)) {
                    val hand = activeMap[midi] ?: continue
                    hasActiveWhite = true
                    val x = offsetX + midiToX(midi, range, whiteW) - whiteW / 2f
                    val isRight = hand == 'R'
                    // 整键重填 glow 渐变(覆盖静态基础白色)+ glow border,对齐基线 drawKeyboard active 分支
                    val glowFill = if (isRight) androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to com.musicsheet.tv.ui.theme.KeyWhiteGlowRTop, 1f to com.musicsheet.tv.ui.theme.KeyWhiteGlowRBot)
                    else androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL0, 0.44f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL1,
                        1f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL2)
                    drawRect(glowFill, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH))
                    drawRect(if (isRight) com.musicsheet.tv.ui.theme.KeyBorderR else com.musicsheet.tv.ui.theme.KeyBorderL,
                        topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
                    drawWhiteKeyGlow(x, keyTop, whiteW - 1f, keyH, isRight = isRight)
                }
                // ★ 有 active 白键时,白键 glow 整键重填会盖住黑键——需把黑键重画一遍压住白键边缘
                //   (黑键应始终在白键之上,对齐真实钢琴视觉)。仅在需要时执行,避免无 active 时的开销。
                if (hasActiveWhite) {
                    val blackKeyPaint = gradientPaint(
                        intArrayOf(0xFF242A36.toInt(), 0xFF171C25.toInt(), 0xFF0F131B.toInt()),
                        floatArrayOf(0f, 0.82f, 1f), railPx, (h - railPx) * 0.62f)
                    val blackBotInsetPaint = alphaGradientPaint(0x000000, KB_BASE_BOT_ALPHA,
                        railPx + (h - railPx) * 0.62f - 4f, 4f)
                    drawBlackKeysBaseToCanvas(drawContext.canvas.nativeCanvas,
                        range, whiteW, offsetX, railPx, h, blackKeyPaint, blackBotInsetPaint)
                }
                val blackW = blackKeyWidth(whiteW)
                val blackH = (h - railPx) * 0.62f
                for (midi in blackKeys(range)) {
                    val hand = activeMap[midi] ?: continue
                    val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
                    val isRight = hand == 'R'
                    // 整键重填 glow 渐变(覆盖静态基础黑色)+ glow border
                    val glowFill = if (isRight) androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to com.musicsheet.tv.ui.theme.KeyBlackGlowR0, 0.32f to com.musicsheet.tv.ui.theme.KeyBlackGlowR1,
                        0.68f to com.musicsheet.tv.ui.theme.KeyBlackGlowR2, 1f to com.musicsheet.tv.ui.theme.KeyBlackGlowR3)
                    else androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to com.musicsheet.tv.ui.theme.KeyBlackGlowL0, 0.32f to com.musicsheet.tv.ui.theme.KeyBlackGlowL1,
                        0.68f to com.musicsheet.tv.ui.theme.KeyBlackGlowL2, 1f to com.musicsheet.tv.ui.theme.KeyBlackGlowL3)
                    drawRect(glowFill, topLeft = Offset(x, railPx), size = Size(blackW, blackH))
                    drawRect(if (isRight) com.musicsheet.tv.ui.theme.KeyBlackBorderR else com.musicsheet.tv.ui.theme.KeyBlackBorderL,
                        topLeft = Offset(x, railPx), size = Size(blackW, blackH),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
                    drawBlackKeyGlow(x, railPx, blackW, blackH, isRight = isRight)
                }
                // 3. metroPulse 判定线
                val hitColor = if (metroPulse) com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.92f)
                    else com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.34f)
                val hitY = railPx * 0.5f
                drawLine(hitColor,
                    start = Offset(this.size.width * 0.025f, hitY),
                    end = Offset(this.size.width * 0.975f, hitY),
                    strokeWidth = railPx)
            }
        }
    }
}

/** 键盘 blit Paint(无 alpha 处理,静态层不透明 blit)。 */
private val keyboardBlitPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
/** 安全 recycle(避免重复 recycle 崩溃)。 */
private fun android.graphics.Bitmap.recycleIfNotRecycled() { if (!isRecycled) recycle() }


// 标签 Paint 缓存(避免每帧每键 new Paint;静态键盘栅格化时复用)
private val labelPaintDim = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = android.graphics.Paint.Align.CENTER; textSize = 12f; color = 0xFF7D8796.toInt()
}

// ════════════════════════════════════════════════════════════════════
// 键盘静态层 ImageBitmap 栅格化(阶段3 性能优化)
// 把 rail + 所有基础键(base 渐变 + border + inset + C4点 + 标签)录制成 1 张 bitmap,
// 每帧只做 1 次 nativeCanvas.drawBitmap blit,替代每帧 ~88 个 drawRect(Brush)。
// active 键 glow + metroPulse 判定线仍是动态层(依赖 activeKeys/metroPulse,每帧画)。
// ════════════════════════════════════════════════════════════════════

/** 静态键盘 Paint 缓存(避免每帧每键 new Paint;键数量固定,可全局复用)。 */
private val keyboardFillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
private val keyboardStrokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style = android.graphics.Paint.Style.STROKE; strokeWidth = 1f
}

/** 把 [drawStaticKeyboard] 的逻辑原生翻译到 [android.graphics.Canvas](供 bitmap 录制用)。 */
private fun recordStaticKeyboardToCanvas(
    canvas: android.graphics.Canvas,
    width: Float, height: Float,
    range: KeyRange, whiteW: Float, offsetX: Float, railPx: Float,
    labels: KeyLabels, key: KeySig,
) {
    val keyTop = railPx
    val keyH = height - railPx

    // ★ 渐变 Paint 必须各自独立 + 只设一次 shader——复用同一 paint 反复设 LinearGradient 时,
    //   Android Canvas 从第 2 次起 shader 不生效(实测:黑键除第一个外都变浅灰)。
    //   所有键 y 范围相同,垂直渐变与 x 无关,故每类渐变一个独立 paint 即可服务所有键。
    // rail 渐变 paint
    val railPaint = gradientPaint(intArrayOf(0xFFF5F6F8.toInt(), 0xFFE8ECF2.toInt(), 0xFFD5DCE7.toInt()),
        floatArrayOf(0f, 0.48f, 1f), 0f, railPx)
    // 白键 base 渐变 paint
    val whiteKeyPaint = gradientPaint(intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFFFFF.toInt(), 0xFFF5F6F8.toInt()),
        floatArrayOf(0f, 0.72f, 1f), keyTop, keyH)
    // 白键 inset 底 4px 暗渐变 paint
    val whiteBotInsetPaint = alphaGradientPaint(0x101828, KW_BASE_BOT_ALPHA, keyTop + keyH - 4f, 4f)
    // 黑键 base 渐变 paint
    val blackKeyPaint = gradientPaint(intArrayOf(0xFF242A36.toInt(), 0xFF171C25.toInt(), 0xFF0F131B.toInt()),
        floatArrayOf(0f, 0.82f, 1f), railPx, (height - railPx) * 0.62f)
    // 黑键 inset 底 4px 黑渐变 paint
    val blackBotInsetPaint = alphaGradientPaint(0x000000, KB_BASE_BOT_ALPHA,
        railPx + (height - railPx) * 0.62f - 4f, 4f)

    // ── rail(顶部判定条渐变)──
    canvas.drawRect(0f, 0f, width, railPx, railPaint)

    // ── 白键(基础态:base 渐变 + 灰边 + inset + C4点 + 标签)──
    for (midi in whiteKeys(range)) {
        val x = offsetX + midiToX(midi, range, whiteW) - whiteW / 2f
        canvas.drawRect(x, keyTop, x + whiteW - 1f, keyTop + keyH, whiteKeyPaint)
        keyboardStrokePaint.color = 0xFFD9DEE7.toInt()
        canvas.drawRect(x, keyTop, x + whiteW - 1f, keyTop + keyH, keyboardStrokePaint)
        canvas.drawRect(x, keyTop + keyH - 4f, x + whiteW - 1f, keyTop + keyH, whiteBotInsetPaint)
        keyboardFillPaint.solidColor(android.graphics.Color.WHITE)
        canvas.drawRect(x, keyTop, x + whiteW - 1f, keyTop + 1f, keyboardFillPaint)
        if (midi == 60) {
            keyboardFillPaint.solidColor(android.graphics.Color.argb(102, 0x4F, 0x78, 0xC9))
            canvas.drawCircle(x + whiteW / 2f, height - 12f, 3f, keyboardFillPaint)
        }
        drawKeyLabelToCanvas(canvas, midi, x + whiteW / 2f, height, whiteW, labels, key)
    }

    // ── 黑键(基础态)──复用 drawBlackKeysBaseToCanvas
    drawBlackKeysBaseToCanvas(canvas, range, whiteW, offsetX, railPx, height, blackKeyPaint, blackBotInsetPaint)
}

/**
 * 画所有黑键的基础态(base 渐变 + 边 + outer drop + inset)到原生 Canvas。
 * 供两处复用:
 * 1. [recordStaticKeyboardToCanvas] 录制静态 bitmap 时(黑键作为静态层一部分)。
 * 2. 主 [Keyboard] Composable 动态层——active 白键 glow 整键重填后会盖住黑键,
 *    需在白键 glow 之后再画一遍黑键压住白键边缘(黑键应始终在白键之上)。
 */
private fun drawBlackKeysBaseToCanvas(
    canvas: android.graphics.Canvas,
    range: KeyRange, whiteW: Float, offsetX: Float, railPx: Float, height: Float,
    blackKeyPaint: android.graphics.Paint, blackBotInsetPaint: android.graphics.Paint,
) {
    val blackW = blackKeyWidth(whiteW)
    val blackH = (height - railPx) * 0.62f
    for (midi in blackKeys(range)) {
        val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
        drawDropShadowNative(canvas, x, railPx, blackW, blackH,
            0x000000, KB_BASE_DROP_BLUR, KB_BASE_DROP_DY, 0.23f, layers = 2)
        canvas.drawRect(x, railPx, x + blackW, railPx + blackH, blackKeyPaint)
        keyboardStrokePaint.color = 0xFF111722.toInt()
        canvas.drawRect(x, railPx, x + blackW, railPx + blackH, keyboardStrokePaint)
        canvas.drawRect(x, railPx + blackH - 4f, x + blackW, railPx + blackH, blackBotInsetPaint)
        keyboardFillPaint.solidColor(android.graphics.Color.argb(20, 0xFF, 0xFF, 0xFF))
        canvas.drawRect(x, railPx, x + blackW, railPx + 1f, keyboardFillPaint)
    }
}

/** 白键音名(pc → name)。对齐 Web NAMES_SHARP 的白键项(keyboard.ts midiName)。 */
private val WHITE_NAME: Map<Int, String> = mapOf(
    0 to "C", 2 to "D", 4 to "E", 5 to "F", 7 to "G", 9 to "A", 11 to "B",
)

/** 标签字号随键宽缩放(对齐 Web CSS 字号 ~键宽的 0.28)。clamp [9,16]。 */
private fun labelTextSize(whiteW: Float): Float = (whiteW * 0.28f).coerceIn(9f, 16f)

/** 原生 Canvas 版的 drawKeyLabel(只标基础态,用 dim paint)。 */
private fun drawKeyLabelToCanvas(
    canvas: android.graphics.Canvas, midi: Int, cx: Float, height: Float, whiteW: Float,
    labels: KeyLabels, key: KeySig,
) {
    if (labels == KeyLabels.NONE) return
    val pc = midi % 12
    val octave = midi / 12 - 1
    labelPaintDim.textSize = labelTextSize(whiteW)  // 字号随键宽动态
    when (labels) {
        KeyLabels.NAME -> {
            // 对齐 Web:每个白键都标 name+octave(如 C4/D4/E4…),非只标 C
            val nm = WHITE_NAME[pc]
            if (nm != null) canvas.drawText("$nm$octave", cx, height - 4f, labelPaintDim)
        }
        KeyLabels.OCTAVE -> {
            if (pc == 0 && (midi == 60 || midi == 72)) canvas.drawText("C$octave", cx, height - 4f, labelPaintDim)
        }
        KeyLabels.SOLFEGE -> {
            val note = com.musicsheet.tv.core.model.Note(midi, com.musicsheet.tv.core.model.DurationValue.QUARTER)
            val jp = noteToJianpu(note, key)
            if (jp != null && jp.digit != 0) {
                canvas.drawText(jp.digit.toString(), cx, height - 4f, labelPaintDim)
            }
        }
        else -> {}
    }
}

/** 原生 Canvas 版 drawDropShadow 的独立 paint(避免与渐变 paint 共享导致 shader 状态污染)。 */
private val dropShadowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

/** 原生 Canvas 版 drawDropShadow(N 层圆角矩形模拟模糊投影,对齐 [com.musicsheet.tv.ui.practice.widgets.drawDropShadow])。 */
private fun drawDropShadowNative(
    canvas: android.graphics.Canvas, x: Float, yTop: Float, w: Float, h: Float,
    rgb: Int, blurRadius: Float, dy: Float, alpha: Float, layers: Int = 4,
) {
    if (alpha <= 0f || w <= 0f || h <= 0f) return
    dropShadowPaint.shader = null
    for (i in 1..layers) {
        val t = i.toFloat() / layers
        val exp = t * blurRadius
        val a = ((alpha / layers) * (1f - t * 0.4f))
        dropShadowPaint.color = ((a * 255).toInt() shl 24) or (rgb and 0x00FFFFFF)
        val rect = android.graphics.RectF(x - exp, yTop - exp + dy, x + w + exp, yTop + h + exp)
        canvas.drawRoundRect(rect, 4f + exp, 4f + exp, dropShadowPaint)
    }
}

/** Paint 设为纯色(清掉 shader)。 */
private fun android.graphics.Paint.solidColor(color: Int) {
    shader = null
    this.color = color
}

/** 创建带 N 段纵向渐变的独立 Paint(垂直渐变与 x 无关,一个 paint 服务所有同 y 范围的 rect)。 */
private fun gradientPaint(colors: IntArray, positions: FloatArray, topY: Float, endY: Float): android.graphics.Paint {
    return android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(0f, topY, 0f, topY + endY, colors, positions,
            android.graphics.Shader.TileMode.CLAMP)
    }
}

/** 创建"顶部透明→底部带 alpha"渐变的独立 Paint(模拟 inset 底阴影)。 */
private fun alphaGradientPaint(rgb: Int, bottomAlpha: Float, topY: Float, endY: Float): android.graphics.Paint {
    val bottomArgb = ((bottomAlpha * 255).toInt() shl 24) or (rgb and 0x00FFFFFF)
    return android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(0f, topY, 0f, topY + endY,
            intArrayOf(0x00000000, bottomArgb), floatArrayOf(0f, 1f),
            android.graphics.Shader.TileMode.CLAMP)
    }
}

/**
 * 栅格化静态键盘为 [ImageBitmap](只在 range/whiteW/labels/key/尺寸 变时调)。
 * 尺寸 = 键盘宽 × 高(固定 140dp),bitmap ~2MB。
 */
internal fun recordStaticKeyboardToBitmap(
    width: Int, height: Int,
    range: KeyRange, whiteW: Float, offsetX: Float, railPx: Float,
    labels: KeyLabels, key: KeySig,
): androidx.compose.ui.graphics.ImageBitmap {
    val w = width.coerceAtLeast(1)
    val h = height.coerceAtLeast(1)
    val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    recordStaticKeyboardToCanvas(canvas, w.toFloat(), h.toFloat(),
        range, whiteW, offsetX, railPx, labels, key)
    return bmp.asImageBitmap()
}
