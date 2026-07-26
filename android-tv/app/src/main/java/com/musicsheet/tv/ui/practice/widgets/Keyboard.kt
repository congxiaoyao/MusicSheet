package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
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
 *  ★ 性能优化:拆成两层 Canvas —— 静态层(基础键+rail+标签,不读 activeKeys)不随 beat 重画;
 *    动态层(active glow + metroPulse 判定线)每帧重画但 drawCall 极少。 */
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

            Canvas(modifier = Modifier.fillMaxWidth().height(height)) {
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to com.musicsheet.tv.ui.theme.KeyRailTop,
                        0.48f to com.musicsheet.tv.ui.theme.KeyRailMid,
                        1f to com.musicsheet.tv.ui.theme.KeyRailBot,
                    ),
                    topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(this.size.width, railPx),
                )
                drawKeyboard(
                    range = range, whiteW = whiteW, offsetX = offsetX, height = h, railPx = railPx,
                    labels = labels, key = key, activeKeys = activeKeys,
                )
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

/** 静态键盘层:rail + 所有基础键(base fill + border + inset + C4点 + 标签)。不读 activeKeys。 */
@Composable
private fun StaticKeyboardCanvas(
    range: KeyRange, whiteW: Float, offsetX: Float,
    heightDp: androidx.compose.ui.unit.Dp, railPx: Float, h: Float,
    labels: KeyLabels, key: KeySig,
) {
    Canvas(modifier = Modifier.fillMaxWidth().height(heightDp)) {
        // rail
        drawRect(
            brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyRailTop,
                0.48f to com.musicsheet.tv.ui.theme.KeyRailMid,
                1f to com.musicsheet.tv.ui.theme.KeyRailBot,
            ),
            topLeft = Offset(0f, 0f), size = androidx.compose.ui.geometry.Size(this.size.width, railPx),
        )
        drawStaticKeyboard(range, whiteW, offsetX, h, railPx, labels, key)
    }
}

/** 动态高亮层:active 键的 glow + metroPulse 判定线。 */
@Composable
private fun HighlightKeyboardCanvas(
    range: KeyRange, whiteW: Float, offsetX: Float,
    heightDp: androidx.compose.ui.unit.Dp, railPx: Float, h: Float,
    activeKeys: Set<ActiveKey>, metroPulse: Boolean,
) {
    Canvas(modifier = Modifier.fillMaxWidth().height(heightDp)) {
        val keyTop = railPx
        val keyH = h - railPx
        // active 白键 glow
        val activeMap = activeKeys.associate { it.midi to it.hand }
        for (midi in whiteKeys(range)) {
            val hand = activeMap[midi] ?: continue
            val x = offsetX + midiToX(midi, range, whiteW) - whiteW / 2f
            if (hand == 'R') drawWhiteKeyGlow(x, keyTop, whiteW - 1f, keyH, isRight = true)
            else drawWhiteKeyGlow(x, keyTop, whiteW - 1f, keyH, isRight = false)
        }
        // active 黑键 glow
        val blackW = blackKeyWidth(whiteW)
        val blackH = (h - railPx) * 0.62f
        for (midi in blackKeys(range)) {
            val hand = activeMap[midi] ?: continue
            val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
            if (hand == 'R') drawBlackKeyGlow(x, railPx, blackW, blackH, isRight = true)
            else drawBlackKeyGlow(x, railPx, blackW, blackH, isRight = false)
        }
        // 判定线(脉冲)
        val hitColor = if (metroPulse) com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.92f)
            else com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.34f)
        val hitY = railPx * 0.5f
        drawLine(hitColor,
            start = Offset(this.size.width * 0.025f, hitY),
            end = Offset(this.size.width * 0.975f, hitY),
            strokeWidth = railPx)
    }
}

private fun DrawScope.drawKeyboard(
    range: KeyRange, whiteW: Float, offsetX: Float, height: Float, railPx: Float,
    labels: KeyLabels, key: KeySig, activeKeys: Set<ActiveKey>,
) {
    val keyTop = railPx
    val keyH = height - railPx
    // 白键(白→微灰渐变 + 边框 + 底内阴影,圆角 0/0/5/5,对齐 keyboard.css .kb-key-w / .glow-R/.glow-L)
    for (midi in whiteKeys(range)) {
        val x = offsetX + midiToX(midi, range, whiteW) - whiteW / 2f
        val activeKey = activeKeys.find { it.midi == midi }
        val active = activeKey != null
        val handColor = activeKey?.hand
        val fill = when {
            active && handColor == 'R' -> androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyWhiteGlowRTop, 1f to com.musicsheet.tv.ui.theme.KeyWhiteGlowRBot)
            active && handColor == 'L' -> androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL0, 0.44f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL1,
                1f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL2)
            else -> androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyWhiteBase0, 0.72f to com.musicsheet.tv.ui.theme.KeyWhiteBase0,
                1f to com.musicsheet.tv.ui.theme.KeyWhiteBase1)
        }
        drawRect(fill, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH))
        // 边线:glow 态用对应手色边,基础态用灰边
        val borderColor = when {
            active && handColor == 'R' -> com.musicsheet.tv.ui.theme.KeyBorderR
            active && handColor == 'L' -> com.musicsheet.tv.ui.theme.KeyBorderL
            else -> com.musicsheet.tv.ui.theme.KeyWhiteBorder
        }
        drawRect(borderColor, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
        // inset 阴影:glow 态顶内凹 + 底边 + 外框;基础态底内阴影 + 顶白边
        when {
            active && handColor == 'R' -> drawWhiteKeyGlow(x, keyTop, whiteW - 1f, keyH, isRight = true)
            active && handColor == 'L' -> drawWhiteKeyGlow(x, keyTop, whiteW - 1f, keyH, isRight = false)
            else -> drawWhiteKeyInset(x, keyTop, whiteW - 1f, keyH)
        }
        // C4 标记(accent 圆点 opacity 0.4,对齐 .kb-center-c)
        if (midi == 60) {
            drawCircle(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.4f), radius = 3f,
                center = Offset(x + whiteW / 2f, height - 12f))
        }
        // 标签
        drawKeyLabel(midi, x + whiteW / 2f, height, labels, key, active)
    }
    // 黑键(在白键之上,深灰渐变 + 内阴影,圆角 0/0/4/4,对齐 keyboard.css .kb-key-b / .glow-R/.glow-L)
    val blackW = blackKeyWidth(whiteW)
    val blackH = (height - railPx) * 0.62f
    for (midi in blackKeys(range)) {
        val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
        val activeKey = activeKeys.find { it.midi == midi }
        val active = activeKey != null
        val handColor = activeKey?.hand
        val fill = when {
            active && handColor == 'R' -> androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyBlackGlowR0, 0.32f to com.musicsheet.tv.ui.theme.KeyBlackGlowR1,
                0.68f to com.musicsheet.tv.ui.theme.KeyBlackGlowR2, 1f to com.musicsheet.tv.ui.theme.KeyBlackGlowR3)
            active && handColor == 'L' -> androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyBlackGlowL0, 0.32f to com.musicsheet.tv.ui.theme.KeyBlackGlowL1,
                0.68f to com.musicsheet.tv.ui.theme.KeyBlackGlowL2, 1f to com.musicsheet.tv.ui.theme.KeyBlackGlowL3)
            else -> androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyBlackBase0, 0.82f to com.musicsheet.tv.ui.theme.KeyBlackBase1,
                1f to com.musicsheet.tv.ui.theme.KeyBlackBase2)
        }
        drawRect(fill, topLeft = Offset(x, railPx), size = Size(blackW, blackH))
        drawRect(com.musicsheet.tv.ui.theme.KeyBlackBorder, topLeft = Offset(x, railPx), size = Size(blackW, blackH),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
        // inset 阴影:glow 态多重 inset;基础态底内阴影 + outer 投影
        when {
            active && handColor == 'R' -> drawBlackKeyGlow(x, railPx, blackW, blackH, isRight = true)
            active && handColor == 'L' -> drawBlackKeyGlow(x, railPx, blackW, blackH, isRight = false)
            else -> drawBlackKeyInset(x, railPx, blackW, blackH)
        }
    }
}

/** 静态键盘(基础态,无高亮):所有键用 base 渐变 + base inset + 标签。 */
private fun DrawScope.drawStaticKeyboard(
    range: KeyRange, whiteW: Float, offsetX: Float, height: Float, railPx: Float,
    labels: KeyLabels, key: KeySig,
) {
    val keyTop = railPx
    val keyH = height - railPx
    // 白键(基础态)
    for (midi in whiteKeys(range)) {
        val x = offsetX + midiToX(midi, range, whiteW) - whiteW / 2f
        drawRect(
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyWhiteBase0, 0.72f to com.musicsheet.tv.ui.theme.KeyWhiteBase0,
                1f to com.musicsheet.tv.ui.theme.KeyWhiteBase1),
            topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH))
        drawRect(com.musicsheet.tv.ui.theme.KeyWhiteBorder, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
        drawWhiteKeyInset(x, keyTop, whiteW - 1f, keyH)
        if (midi == 60) {
            drawCircle(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.4f), radius = 3f,
                center = Offset(x + whiteW / 2f, height - 12f))
        }
        drawKeyLabel(midi, x + whiteW / 2f, height, labels, key, active = false)
    }
    // 黑键(基础态)
    val blackW = blackKeyWidth(whiteW)
    val blackH = (height - railPx) * 0.62f
    for (midi in blackKeys(range)) {
        val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
        drawRect(
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.KeyBlackBase0, 0.82f to com.musicsheet.tv.ui.theme.KeyBlackBase1,
                1f to com.musicsheet.tv.ui.theme.KeyBlackBase2),
            topLeft = Offset(x, railPx), size = Size(blackW, blackH))
        drawRect(com.musicsheet.tv.ui.theme.KeyBlackBorder, topLeft = Offset(x, railPx), size = Size(blackW, blackH),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
        drawBlackKeyInset(x, railPx, blackW, blackH)
    }
}

// 标签 Paint 缓存(避免每帧每键 new Paint,~88次/帧)
private val labelPaintActive = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = android.graphics.Paint.Align.CENTER; textSize = 12f; color = android.graphics.Color.WHITE
}
private val labelPaintDim = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    textAlign = android.graphics.Paint.Align.CENTER; textSize = 12f; color = 0xFF7D8796.toInt()
}

private fun DrawScope.drawKeyLabel(
    midi: Int, cx: Float, height: Float, labels: KeyLabels, key: KeySig, active: Boolean,
) {
    if (labels == KeyLabels.NONE) return
    val pc = midi % 12
    val octave = midi / 12 - 1
    val paint = if (active) labelPaintActive else labelPaintDim
    when (labels) {
        KeyLabels.NAME -> {
            // 只标 C 音(C4/C5)
            if (pc == 0) {
                drawContext.canvas.nativeCanvas.drawText("C$octave", cx, height - 4f, paint)
            }
        }
        KeyLabels.OCTAVE -> {
            if (pc == 0 && (midi == 60 || midi == 72)) {
                drawContext.canvas.nativeCanvas.drawText("C$octave", cx, height - 4f, paint)
            }
        }
        KeyLabels.SOLFEGE -> {
            val note = com.musicsheet.tv.core.model.Note(midi, com.musicsheet.tv.core.model.DurationValue.QUARTER)
            val jp = noteToJianpu(note, key)
            if (jp != null && jp.digit != 0) {
                val s = jp.digit.toString()
                drawContext.canvas.nativeCanvas.drawText(s, cx, height - 4f, paint)
            }
        }
        else -> {}
    }
}
