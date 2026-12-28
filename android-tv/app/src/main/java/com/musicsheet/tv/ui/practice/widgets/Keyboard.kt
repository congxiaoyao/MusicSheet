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

// 高亮键(midi + 手 + 是否淡色)
data class ActiveKey(val midi: Int, val hand: Char, val soft: Boolean = false) // hand: 'R' or 'L'

// 按错的红键配色
private val WrongWhiteBrush = androidx.compose.ui.graphics.Brush.verticalGradient(
    0f to Color(0xFFFFF4F3), 0.55f to Color(0xFFFFD9D5), 1f to Color(0xFFF6B3AC))
private val WrongWhiteBorder = Color(0xFFD9534F)
private const val WRONG_WHITE_LABEL_COLOR = 0xFF5A1410.toInt()
private val WrongBlackBrush = androidx.compose.ui.graphics.Brush.verticalGradient(
    0f to Color(0xFF3A1515), 0.32f to Color(0xFF5A1F1D), 0.68f to Color(0xFF8E2E29), 1f to Color(0xFFC94842))
private val WrongBlackBorder = Color(0xFFE07A72)
private const val WRONG_BLACK_LABEL_COLOR = 0xFFFFE8E5.toInt()
private val WrongWhiteGlowColor = Color(0xFFD9534F)
private val WrongBlackGlowColor = Color(0xFFE87A72)
private const val SOFT_ALPHA = 0.35f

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
    /** MIDI 电钢琴实时按下的键/跟弹按对的键(已映射到屏幕键 midi),青绿色高亮。 */
    pressedMidis: Set<Int> = emptySet(),
    /** 按错的键(已映射到屏幕键 midi),红色高亮直到松开。 */
    wrongMidis: Set<Int> = emptySet(),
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
                // Web .kb-keyboard box-shadow: 0 -18px 40px rgba(28,37,54,.075)。Canvas 不能画容器外阴影，
                // 这里在键床顶端内侧补一层向上的柔和暗部，减少谱面/键盘之间的硬切口。
                drawRect(
                    brush = androidx.compose.ui.graphics.Brush.verticalGradient(
                        0f to Color(0xFF1C2536).copy(alpha = 0.055f),
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = railPx * 4.0f,
                    ),
                    topLeft = Offset(0f, 0f),
                    size = androidx.compose.ui.geometry.Size(this.size.width, railPx * 4.0f),
                )
                // 1. blit 静态键盘 bitmap(1 次纹理 blit)
                drawContext.canvas.nativeCanvas.drawBitmap(staticBmp.asAndroidBitmap(), 0f, 0f, keyboardBlitPaint)
                // 2. 动态层:active 键重新填充 glow 渐变(覆盖静态基础色)+ glow 装饰。
                //   ★ 静态 bitmap 是基础态(白/黑),active 键必须整键重填 glow 渐变才显眼
                //   (对齐基线 drawKeyboard 的 active fill:整个键用 KeyWhiteGlowR/L 渐变)。
                val keyTop = railPx
                val keyH = h - railPx
                // 同一个键既有硬提示又有淡色提示时保留硬提示
                val activeMap = HashMap<Int, ActiveKey>()
                for (ak in activeKeys) {
                    val old = activeMap[ak.midi]
                    if (old == null || (old.soft && !ak.soft)) activeMap[ak.midi] = ak
                }
                val pressedSet = pressedMidis
                val wrongSet = wrongMidis
                val litWhiteMidis = ArrayList<Int>()
                for (midi in whiteKeys(range)) {
                    val ak = activeMap[midi]
                    val isPressed = midi in pressedSet
                    val isWrong = midi in wrongSet
                    if (!isWrong && !isPressed && ak == null) continue
                    litWhiteMidis.add(midi)
                    val x = offsetX + midiToX(midi, range, whiteW) - whiteW / 2f
                    if (isWrong) {
                        // 按错的键:红色高亮直到松开(优先级最高)
                        drawRect(WrongWhiteBrush, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH))
                        drawRect(WrongWhiteBorder, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6f))
                        drawRect(WrongWhiteGlowColor.copy(alpha = 0.18f),
                            topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH * 0.3f))
                    } else if (isPressed) {
                        // MIDI 实时按键:青绿高亮(优先级高于播放提示色)
                        val fill = androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to com.musicsheet.tv.ui.theme.MidiKeyWhiteTop,
                            0.55f to com.musicsheet.tv.ui.theme.MidiKeyWhiteMid,
                            1f to com.musicsheet.tv.ui.theme.MidiKeyWhiteBot,
                        )
                        drawRect(fill, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH), alpha = 1f)
                        drawRect(com.musicsheet.tv.ui.theme.MidiKeyBorder,
                            topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.4f))
                        drawWhiteKeyMidiGlow(x, keyTop, whiteW - 1f, keyH)
                    } else if (ak != null) {
                        val isRight = ak.hand == 'R'
                        val a = if (ak.soft) SOFT_ALPHA else 1f
                        // 整键重填 glow 渐变(覆盖静态基础白色)+ glow border,对齐基线 drawKeyboard active 分支
                        val glowFill = if (isRight) androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to com.musicsheet.tv.ui.theme.KeyWhiteGlowRTop, 1f to com.musicsheet.tv.ui.theme.KeyWhiteGlowRBot)
                        else androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL0, 0.44f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL1,
                            1f to com.musicsheet.tv.ui.theme.KeyWhiteGlowL2)
                        drawRect(glowFill, topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH), alpha = a)
                        if (isRight) {
                            // TV 远距离下 Web 的浅蓝高亮容易被白键底吞掉；补一层极淡整键蓝罩，保证蓝色方块落到白键时白键明确变蓝。
                            drawRect(com.musicsheet.tv.ui.theme.HandRight.copy(alpha = 0.10f * a),
                                topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH))
                        }
                        drawRect((if (isRight) com.musicsheet.tv.ui.theme.KeyBorderR else com.musicsheet.tv.ui.theme.KeyBorderL).copy(alpha = a),
                            topLeft = Offset(x, keyTop), size = Size(whiteW - 1f, keyH),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.4f))
                        if (!ak.soft) drawWhiteKeyGlow(x, keyTop, whiteW - 1f, keyH, isRight = isRight)
                    }
                    // ★ glow 整键重填会覆盖静态层画好的键面标注 —— 必须重绘一次。
                    //   用 active 专用深色(ACTIVE_KEY_LABEL_COLOR),在 glow 渐变底上比原灰色更清晰。
                    //   (模拟器截图证据:点亮的 F2 键标注消失,而相邻未点亮键标注正常。)
                    if (labels != KeyLabels.NONE) {
                        drawKeyLabelToCanvas(drawContext.canvas.nativeCanvas, midi,
                            x + whiteW / 2f, h, whiteW, labels, key, railPx,
                            active = !isWrong && !isPressed, midiPressed = isPressed, wrong = isWrong)
                    }
                }
                // ★ 有高亮白键时,白键 glow 整键重填会盖住黑键——需把黑键重画一遍压住白键边缘
                //   (黑键应始终在白键之上,对齐真实钢琴视觉)。仅在需要时执行,避免无高亮时的开销。
                //   ★ 性能:只重画**与高亮白键横向相交**的黑键(每个白键最多牵连左右 2 个)。
                val dirtyBlacks = if (litWhiteMidis.isNotEmpty()) {
                    val bw = blackKeyWidth(whiteW)
                    blackKeys(range).filter { bm ->
                        val bx = offsetX + midiToX(bm, range, whiteW) - bw / 2f
                        litWhiteMidis.any { wm ->
                            val wx = offsetX + midiToX(wm, range, whiteW) - whiteW / 2f
                            // 区间相交判定:[bx, bx+bw] ∩ [wx, wx+whiteW]
                            bx < wx + whiteW && bx + bw > wx
                        }
                    }
                } else emptyList()
                if (dirtyBlacks.isNotEmpty()) {
                    val blackKeyPaint = gradientPaint(
                        intArrayOf(0xFF242A36.toInt(), 0xFF171C25.toInt(), 0xFF0F131B.toInt()),
                        floatArrayOf(0f, 0.82f, 1f), railPx, (h - railPx) * 0.62f)
                    val blackBotInsetPaint = alphaGradientPaint(0x000000, KB_BASE_BOT_ALPHA,
                        railPx + (h - railPx) * 0.62f - 4f, 4f)
                    // ★ 必需传 labels/key —— 本次重画会覆盖静态 bitmap 上这些黑键的区域,
                    //   不重绘文字就会把它们的标注抹掉。
                    drawBlackKeysBaseToCanvas(drawContext.canvas.nativeCanvas,
                        range, whiteW, offsetX, railPx, h, blackKeyPaint, blackBotInsetPaint,
                        labels, key, activeMidis = activeMap.keys + pressedSet + wrongSet, only = dirtyBlacks)
                }
                val blackW = blackKeyWidth(whiteW)
                val blackH = (h - railPx) * 0.62f
                for (midi in blackKeys(range)) {
                    val ak = activeMap[midi]
                    val isPressed = midi in pressedSet
                    val isWrong = midi in wrongSet
                    if (!isWrong && !isPressed && ak == null) continue
                    val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
                    if (isWrong) {
                        drawRect(WrongBlackBrush, topLeft = Offset(x, railPx), size = Size(blackW, blackH))
                        drawRect(WrongBlackBorder, topLeft = Offset(x, railPx), size = Size(blackW, blackH),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.2f))
                        drawRect(WrongBlackGlowColor.copy(alpha = 0.28f),
                            topLeft = Offset(x, railPx), size = Size(blackW, blackH * 0.35f))
                        if (labels != KeyLabels.NONE) {
                            drawKeyLabelToCanvas(drawContext.canvas.nativeCanvas, midi,
                                x + blackW / 2f, h, whiteW, labels, key, railPx,
                                active = false, midiPressed = false, wrong = true)
                        }
                    } else if (isPressed) {
                        val fill = androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to com.musicsheet.tv.ui.theme.MidiKeyBlack0,
                            0.32f to com.musicsheet.tv.ui.theme.MidiKeyBlack1,
                            0.68f to com.musicsheet.tv.ui.theme.MidiKeyBlack2,
                            1f to com.musicsheet.tv.ui.theme.MidiKeyBlack3,
                        )
                        drawRect(fill, topLeft = Offset(x, railPx), size = Size(blackW, blackH))
                        drawRect(com.musicsheet.tv.ui.theme.MidiKeyBlackBorder,
                            topLeft = Offset(x, railPx), size = Size(blackW, blackH),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
                        drawBlackKeyMidiGlow(x, railPx, blackW, blackH)
                        if (labels != KeyLabels.NONE) {
                            drawKeyLabelToCanvas(drawContext.canvas.nativeCanvas, midi,
                                x + blackW / 2f, h, whiteW, labels, key, railPx,
                                active = true, midiPressed = true)
                        }
                    } else if (ak != null) {
                        val isRight = ak.hand == 'R'
                        val a = if (ak.soft) SOFT_ALPHA else 1f
                        // 整键重填 glow 渐变(覆盖静态基础黑色)+ glow border
                        val glowFill = if (isRight) androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to com.musicsheet.tv.ui.theme.KeyBlackGlowR0, 0.32f to com.musicsheet.tv.ui.theme.KeyBlackGlowR1,
                            0.68f to com.musicsheet.tv.ui.theme.KeyBlackGlowR2, 1f to com.musicsheet.tv.ui.theme.KeyBlackGlowR3)
                        else androidx.compose.ui.graphics.Brush.verticalGradient(
                            0f to com.musicsheet.tv.ui.theme.KeyBlackGlowL0, 0.32f to com.musicsheet.tv.ui.theme.KeyBlackGlowL1,
                            0.68f to com.musicsheet.tv.ui.theme.KeyBlackGlowL2, 1f to com.musicsheet.tv.ui.theme.KeyBlackGlowL3)
                        drawRect(glowFill, topLeft = Offset(x, railPx), size = Size(blackW, blackH), alpha = a)
                        drawRect((if (isRight) com.musicsheet.tv.ui.theme.KeyBlackBorderR else com.musicsheet.tv.ui.theme.KeyBlackBorderL).copy(alpha = a),
                            topLeft = Offset(x, railPx), size = Size(blackW, blackH),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1f))
                        if (!ak.soft) drawBlackKeyGlow(x, railPx, blackW, blackH, isRight = isRight)
                        if (labels != KeyLabels.NONE) {
                            drawKeyLabelToCanvas(drawContext.canvas.nativeCanvas, midi,
                                x + blackW / 2f, h, whiteW, labels, key, railPx,
                                active = true, midiPressed = false)
                        }
                    }
                }
                // 3. metroPulse 判定线
                //   【P2-2】对齐 Web .pr-hit:默认 opacity:0(不可见),仅 .pulse 时亮起。
                //   旧实现无论如何都画 alpha=0.34 的线 → 键盘顶多了一条 Web 上不存在的常亮蓝线。
                if (metroPulse) {
                    val hitY = railPx * 0.5f
                    val startX = offsetX.coerceAtLeast(0f)
                    val endX = (offsetX + totalW).coerceAtMost(this.size.width)
                    // 对齐 Web .pr-hit.pulse:只点亮 6px 键床压边 + 轻微上方 glow,避免变成一条突兀粗蓝线。
                    drawLine(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.09f),
                        start = Offset(startX, hitY - railPx * 0.45f),
                        end = Offset(endX, hitY - railPx * 0.45f),
                        strokeWidth = railPx * 1.15f)
                    drawLine(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.34f),
                        start = Offset(startX, hitY),
                        end = Offset(endX, hitY),
                        strokeWidth = railPx)
                    drawLine(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.18f),
                        start = Offset(startX, hitY),
                        end = Offset(endX, hitY),
                        strokeWidth = 1.5f)
                }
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

    // Web .kb-keys:键区底色是横向轻微暗边渐变,不是纯 #eef1f5。先铺底再画键,让左右裁切边更自然。
    val keysBgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(
            0f, 0f, width, 0f,
            intArrayOf(0xFFE5E9F0.toInt(), 0xFFF0F2F6.toInt(), 0xFFF0F2F6.toInt(), 0xFFE5E9F0.toInt()),
            floatArrayOf(0f, 0.12f, 0.88f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, keyTop, width, height, keysBgPaint)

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
        drawKeyLabelToCanvas(canvas, midi, x + whiteW / 2f, height, whiteW, labels, key, railPx)
    }

    // ── 黑键(基础态 + 标注)──复用 drawBlackKeysBaseToCanvas
    drawBlackKeysBaseToCanvas(canvas, range, whiteW, offsetX, railPx, height,
        blackKeyPaint, blackBotInsetPaint, labels, key)

    // Web .kb-keyboard::after:键床压边下方 7px 微亮/暗渐隐,用普通 alpha 近似 mix-blend-mode:difference。
    val topOverlay = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = android.graphics.LinearGradient(
            0f, keyTop, 0f, keyTop + 7f,
            intArrayOf(
                android.graphics.Color.argb(30, 255, 255, 255),
                android.graphics.Color.argb(12, 255, 255, 255),
                android.graphics.Color.argb(0, 255, 255, 255),
            ),
            floatArrayOf(0f, 0.52f, 1f),
            android.graphics.Shader.TileMode.CLAMP,
        )
    }
    canvas.drawRect(0f, keyTop, width, keyTop + 7f, topOverlay)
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
    labels: KeyLabels? = null, key: KeySig? = null,
    /** 当前点亮的黑键(仅影响标注颜色；glow 本体由调用方在之后重填)。 */
    activeMidis: Set<Int>? = null,
    /** 只画这些黑键(null = 全部)。动态层重画时只需处理与 active 白键横向相交的少数黑键。 */
    only: List<Int>? = null,
) {
    val blackW = blackKeyWidth(whiteW)
    val blackH = (height - railPx) * 0.62f
    for (midi in (only ?: blackKeys(range))) {
        val x = offsetX + midiToX(midi, range, whiteW) - blackW / 2f
        drawDropShadowNative(canvas, x, railPx, blackW, blackH,
            0x000000, KB_BASE_DROP_BLUR, KB_BASE_DROP_DY, 0.23f, layers = 2)
        canvas.drawRect(x, railPx, x + blackW, railPx + blackH, blackKeyPaint)
        keyboardStrokePaint.color = 0xFF111722.toInt()
        canvas.drawRect(x, railPx, x + blackW, railPx + blackH, keyboardStrokePaint)
        canvas.drawRect(x, railPx + blackH - 4f, x + blackW, railPx + blackH, blackBotInsetPaint)
        keyboardFillPaint.solidColor(android.graphics.Color.argb(20, 0xFF, 0xFF, 0xFF))
        canvas.drawRect(x, railPx, x + blackW, railPx + 1f, keyboardFillPaint)
        // 【P0-3】黑键也要标注(对齐 Web appendLabel 对白键/黑键无差别处理)。
        //   仅当传入 labels/key 时执行——动态层重画黑键(压住 active 白键 glow)时不需重绘文字。
        if (labels != null && key != null) {
            drawKeyLabelToCanvas(canvas, midi, x + blackW / 2f, height, whiteW, labels, key, railPx,
                active = activeMidis?.contains(midi) == true)
        }
    }
}

/** 12 音级音名(含黑键升号),对齐 Web keyboard.ts NAMES_SHARP。 */
private val NAMES_SHARP = arrayOf("C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B")

/** 唱名音节,对齐 Web keyboard.ts SOLFEGE_SYLLABLES。 */
private val SOLFEGE_SYLLABLES = arrayOf("do", "re", "mi", "fa", "sol", "la", "si")

/** 标签字号随键宽缩放(对齐 Web CSS 字号 ~键宽的 0.28)。clamp [9,16]。 */
private fun labelTextSize(whiteW: Float): Float = (whiteW * 0.28f).coerceIn(9f, 16f)

/**
 * 原生 Canvas 版的 drawKeyLabel(只标基础态,用 dim paint)。
 *
 * 【P0-3】三种模式严格对齐 Web keyboard.ts appendLabel(L223-237):
 * - NAME:**每个键(含黑键)** 都标 `name+octave`(C4 / C♯4 / D4…)。旧实现只查白键表,黑键无标注。
 * - OCTAVE:**每个** C 键标 `C{octave}`。旧实现只在 midi==60||72 标,导致只有两个八度有标。
 * - SOLFEGE:标唱名**音节**(do/re/mi,黑键带 ♯/♭ 前缀)。旧实现标的是简谱数字 1..7,文案完全不同。
 */
private fun drawKeyLabelToCanvas(
    canvas: android.graphics.Canvas, midi: Int, cx: Float, height: Float, whiteW: Float,
    labels: KeyLabels, key: KeySig, railPx: Float, active: Boolean = false,
    midiPressed: Boolean = false, wrong: Boolean = false,
) {
    if (labels == KeyLabels.NONE) return
    val pc = ((midi % 12) + 12) % 12
    val octave = midi / 12 - 1
    val isBlackKey = !com.musicsheet.tv.ui.practice.coords.isWhite(midi)
    labelPaintDim.textSize = labelTextSize(whiteW)
    // 黑键标注画在黑键内(底部偏上),用浅色以在深底上可读；白键标注画在白键底部。
    val baseY = if (isBlackKey) blackLabelBaselineY(height, railPx) else height - 4f
    labelPaintDim.color = when {
        wrong -> if (isBlackKey) WRONG_BLACK_LABEL_COLOR else WRONG_WHITE_LABEL_COLOR
        midiPressed -> if (isBlackKey) MIDI_BLACK_LABEL_COLOR else MIDI_WHITE_LABEL_COLOR
        active -> if (isBlackKey) 0xFFE6EEFF.toInt() else ACTIVE_KEY_LABEL_COLOR
        isBlackKey -> BLACK_KEY_LABEL_COLOR
        else -> WHITE_KEY_LABEL_COLOR
    }
    when (labels) {
        KeyLabels.NAME -> {
            // 对齐 Web:每个键(白键+黑键)都标 name+octave
            canvas.drawText("${NAMES_SHARP[pc]}$octave", cx, baseY, labelPaintDim)
        }
        KeyLabels.OCTAVE -> {
            // 对齐 Web:每个 C 键都标(不限于 C4/C5)
            if (pc == 0) canvas.drawText("C$octave", cx, baseY, labelPaintDim)
        }
        KeyLabels.SOLFEGE -> {
            val sf = midiSolfege(midi, key)
            if (sf.isNotEmpty()) canvas.drawText(sf, cx, baseY, labelPaintDim)
        }
        else -> {}
    }
}

/** 白键标注色(对齐 Web .kb-klabel 的灰)。 */
private const val WHITE_KEY_LABEL_COLOR = 0xFF7D8796.toInt()
/** 黑键标注色(深底上需浅色才可读)。 */
private const val BLACK_KEY_LABEL_COLOR = 0xFFB8C0CC.toInt()
/** active(点亮)键的标注色 —— glow 渐变底上需更深/更实才看得清。 */
private const val ACTIVE_KEY_LABEL_COLOR = 0xFF2A3342.toInt()
/** MIDI 按键高亮键的标注色(白键深绿字 / 黑键浅绿白字)。 */
private const val MIDI_WHITE_LABEL_COLOR = 0xFF173C30.toInt()
private const val MIDI_BLACK_LABEL_COLOR = 0xFFEAFFF6.toInt()

/** 黑键标注基线 y。blackBot = railPx + (height-railPx)*0.62,标注贴黑键底部内侧 5px。 */
private fun blackLabelBaselineY(height: Float, railPx: Float): Float {
    val blackBot = railPx + (height - railPx) * 0.62f
    return blackBot - 5f
}

/**
 * midi → 首调唱名(do/re/mi,黑键带 ♯/♭ 前缀)。
 * 严格对齐 Web keyboard.ts midiSolfege(L66-71):noteToJianpu 取 digit + accidental,
 * digit 映射到 SOLFEGE_SYLLABLES,accidental 前置 ♯/♭ 字形。
 */
private fun midiSolfege(midi: Int, key: KeySig): String {
    val note = com.musicsheet.tv.core.model.Note(midi, com.musicsheet.tv.core.model.DurationValue.QUARTER)
    val jp = noteToJianpu(note, key) ?: return ""
    if (jp.digit == 0) return ""
    val acc = when (jp.accidental) {
        com.musicsheet.tv.core.model.Accidental.SHARP -> "♯"
        com.musicsheet.tv.core.model.Accidental.FLAT -> "♭"
        else -> ""
    }
    return acc + SOLFEGE_SYLLABLES[jp.digit - 1]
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
