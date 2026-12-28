package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.render.glyph.Glyph
import com.musicsheet.tv.ui.theme.Accent

// GlowDraw —— Web box-shadow / inset 阴影在 Canvas 上的忠实复刻。
// Canvas 无 CSS box-shadow,这里用两种手段组合:
//   ① outer drop(投影):android Paint.setShadowLayer(blur, dx, dy, color) 画一次实心填充。
//      setShadowLayer 画出的阴影方向语义与 CSS box-shadow 的 x/y 一致(正 y = 向下)。
//   ② inset(内阴影):无法直接画"内"阴影,用「在略缩/略偏的 rect 上叠绘 Stroke」模拟——
//      顶亮边 = rect 顶端 1-2px 渐变填充;底暗边 = rect 底端 1-2px Stroke;
//      内框 = 外缩 0.5-1px 的整圈 Stroke。
// 所有数值(5px/10px/.22 等)直接取自 Web keyboard.css / waterfall.css / score-sheet.css,
// 集中在本文件常量,便于回归锁定。

// ── 瀑布方块阴影常量(对齐 waterfall.css:57-75)──
private const val WF_DROP_BLUR = 11f
private const val WF_DROP_DY = 4f
private const val WF_DROP_ALPHA = 0.135f
private const val WF_TOP_EDGE_ALPHA = 0.18f       // inset 0 1px 0 rgba(255,255,255,.24)
private const val WF_BOT_EDGE_W = 2f              // inset 0 -2px 0
private const val WF_BOT_EDGE_ALPHA = 0.18f
private const val WF_ACTIVE_DROP_BLUR = 18f       // 0 7px 18px
private const val WF_ACTIVE_DROP_DY = 7f
private const val WF_ACTIVE_DROP_ALPHA_R = 0.20f
private const val WF_ACTIVE_DROP_ALPHA_L = 0.19f

// 跟弹按对后的绿色方块
private val HitBlockBrush = Brush.verticalGradient(
    0f to Color(0xFFB7ECD6), 0.65f to Color(0xFF36A483), 1f to Color(0xFF1E735A))
private val HitBlockStrong = Color(0xFF1E735A)
private val HitBlockBase = Color(0xFF36A483)

// ── 琴键 inset 阴影常量(对齐 keyboard.css:135-156)──
// 白键 glow 顶内凹
private const val KW_TOP_INSET_H = 10f            // inset 0 5px 10px → 高 10px 渐变
private const val KW_TOP_INSET_ALPHA_R = 0.24f    // rgba(49,91,157,.22)
private const val KW_TOP_INSET_ALPHA_L = 0.17f    // rgba(143,63,45,.23)
private const val KW_BOT_EDGE_ALPHA_R = 0.24f     // inset 0 -1px 0 rgba(49,91,157,.22)
private const val KW_BOT_EDGE_ALPHA_L = 0.13f     // inset 0 -2px 0 rgba(169,85,56,.17)
private const val KW_OUTER_RING_ALPHA_R = 0.16f   // 0 0 0 1px rgba(79,120,201,.1)
private const val KW_OUTER_RING_ALPHA_L = 0.09f   // 0 0 0 1px rgba(188,96,68,.09)
// 黑键 glow 多重 inset
private const val KB_TOP_INSET_H = 9f             // inset 0 6px 9px
private const val KB_TOP_INSET_ALPHA_R = 0.58f    // rgba(3,9,18,.58)
private const val KB_TOP_INSET_ALPHA_L = 0.56f    // rgba(31,12,8,.56)
private const val KB_INNER_RIM_ALPHA_R = 0.27f    // inset 0 0 0 1px rgba(125,168,225,.27)
private const val KB_INNER_RIM_ALPHA_L = 0.24f    // rgba(231,164,137,.24)
private const val KB_BOT_STRIP_H = 5f             // inset 0 -5px 0
private const val KB_BOT_STRIP_ALPHA_R = 0.48f    // rgba(134,177,232,.48)
private const val KB_BOT_STRIP_ALPHA_L = 0.40f    // rgba(232,159,130,.4)
// 基础键(非高亮)inset
internal const val KW_BASE_BOT_ALPHA = 0.045f      // inset 0 -4px 0 rgba(16,24,40,.045)
internal const val KB_BASE_BOT_ALPHA = 0.32f       // inset 0 -4px 0 rgba(0,0,0,.32)
internal const val KB_BASE_DROP_BLUR = 5f          // 0 3px 5px rgba(0,0,0,.23)
internal const val KB_BASE_DROP_DY = 3f

/**
 * 手画外投影(替代 setShadowLayer——后者在硬件加速 Canvas 上被丢弃)。
 * 用 N 层逐渐放大+变淡的圆角矩形堆叠模拟模糊投影,任何 Canvas 都生效。
 * 中心 dy>0 让投影偏下(模拟 box-shadow y 偏移)。
 *
 * @param layers 模糊层数(越大越柔,默认 4)
 * @param blurRadius 模糊总半径(px)
 * @param dy 向下偏移(px)
 */
internal fun DrawScope.drawDropShadow(
    x: Float, yTop: Float, w: Float, h: Float,
    color: Color, blurRadius: Float, dy: Float, alpha: Float,
    layers: Int = 4,
    cornerX: Float = 6f, cornerY: Float = 2f,
) {
    if (alpha <= 0f || w <= 0f || h <= 0f) return
    for (i in 1..layers) {
        val t = i.toFloat() / layers  // 0.25..1
        val exp = t * blurRadius
        drawRoundRect(
            color = color.copy(alpha = (alpha / layers) * (1f - t * 0.4f)),
            topLeft = Offset(x - exp, yTop - exp + dy),
            size = Size(w + exp * 2, h + exp * 2),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(cornerX + exp, cornerY + exp),
        )
    }
}


/**
 * 瀑布方块:渐变填充 + 三重阴影(resting)+ active 光环。
 * 对齐 waterfall.css .wf-note / .wf-note.R.active / .wf-note.L.active。
 *
 * @param isRight true=右手(蓝),false=左手(橙)
 * @param active 命中态(dist∈(-dur,0])
 */
fun DrawScope.drawWaterfallBlock(
    x: Float, yTop: Float, w: Float, h: Float,
    isRight: Boolean, active: Boolean, opacity: Float,
    hit: Boolean = false,
) {
    val cornerR = androidx.compose.ui.geometry.CornerRadius(6f, 2f)
    val strongColor = when {
        hit -> HitBlockStrong
        isRight -> com.musicsheet.tv.ui.theme.HandRightStrong
        else -> com.musicsheet.tv.ui.theme.HandLeftStrong
    }
    val baseColor = when {
        hit -> HitBlockBase
        isRight -> com.musicsheet.tv.ui.theme.HandRight
        else -> com.musicsheet.tv.ui.theme.HandLeft
    }
    // 用预缓存常量 Brush(R/L/绿色各 1),避免每帧每方块 new Brush.verticalGradient。
    val gradient = when {
        hit -> HitBlockBrush
        isRight -> RightBlockBrush
        else -> LeftBlockBrush
    }

    // ① outer drop 投影(手画多层圆角矩形,替代 setShadowLayer——硬件加速下后者被丢弃)
    val dropBlur = if (active) WF_ACTIVE_DROP_BLUR else WF_DROP_BLUR
    val dropDy = if (active) WF_ACTIVE_DROP_DY else WF_DROP_DY
    val dropAlpha = if (active) {
        (if (isRight) WF_ACTIVE_DROP_ALPHA_R else WF_ACTIVE_DROP_ALPHA_L) * opacity
    } else WF_DROP_ALPHA * opacity
    drawDropShadow(x, yTop, w, h, strongColor, dropBlur, dropDy, dropAlpha, layers = 2)

    // 渐变主体(alpha 由 drawRoundRect 的 alpha 参数设,替代原 Brush 内烘焙 alpha)
    drawRoundRect(
        brush = gradient,
        topLeft = Offset(x, yTop),
        size = Size(w, h),
        cornerRadius = cornerR,
        alpha = opacity,
    )

    // ② inset 顶亮边 inset 0 1px 0 rgba(255,255,255,.24):rect 顶端 1px 白边
    drawRoundRect(
        color = Color.White.copy(alpha = WF_TOP_EDGE_ALPHA * opacity),
        topLeft = Offset(x, yTop),
        size = Size(w, h),
        cornerRadius = cornerR,
        style = Stroke(width = 1f),
    )
    // ③ inset 底暗边 inset 0 -2px 0 rgba(strong,.18):底端 2px Stroke(略下偏)
    drawLine(
        color = strongColor.copy(alpha = WF_BOT_EDGE_ALPHA * opacity),
        start = Offset(x + 2f, yTop + h - 1f),
        end = Offset(x + w - 2f, yTop + h - 1f),
        strokeWidth = WF_BOT_EDGE_W,
    )

    // active:白圈2px + 彩圈4px(对齐 .wf-note.R.active box-shadow)
    if (active) {
        // 白圈 0 0 0 2px rgba(255,255,255,.88) —— 外扩绘制,不要吃掉方块本体边缘。
        drawRoundRect(
            color = Color.White.copy(alpha = 0.88f * opacity),
            topLeft = Offset(x - 1f, yTop - 1f),
            size = Size(w + 2f, h + 2f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(7f, 3f),
            style = Stroke(width = 2f),
        )
        // 彩圈 0 0 0 4px rgba(base,.2)
        drawRoundRect(
            color = baseColor.copy(alpha = 0.2f * opacity),
            topLeft = Offset(x - 3f, yTop - 3f),
            size = Size(w + 6f, h + 6f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(9f, 5f),
            style = Stroke(width = 2f),
        )
    }
}

/**
 * 白键 glow:渐变 + 顶内凹阴影 + 底边 + 外框。
 * 对齐 keyboard.css .kb-key-w.glow-R/.glow-L。
 */
fun DrawScope.drawWhiteKeyGlow(
    x: Float, keyTop: Float, w: Float, keyH: Float,
    isRight: Boolean,
) {
    val strong = if (isRight) com.musicsheet.tv.ui.theme.HandRightStrong
        else com.musicsheet.tv.ui.theme.HandLeftStrong
    val topAlpha = if (isRight) KW_TOP_INSET_ALPHA_R else KW_TOP_INSET_ALPHA_L
    val botAlpha = if (isRight) KW_BOT_EDGE_ALPHA_R else KW_BOT_EDGE_ALPHA_L
    val ringAlpha = if (isRight) KW_OUTER_RING_ALPHA_R else KW_OUTER_RING_ALPHA_L

    // ① inset 顶内凹 inset 0 5px 10px rgba(strong,.22):键顶 10px 渐变(透明→strong)
    drawRect(
        brush = Brush.verticalGradient(
            0f to strong.copy(alpha = topAlpha),
            1f to strong.copy(alpha = 0f),
        ),
        topLeft = Offset(x, keyTop),
        size = Size(w, KW_TOP_INSET_H),
    )
    // 左手额外顶白高光 inset 0 1px 0 rgba(255,255,255,.72)
    if (!isRight) {
        drawRect(
            color = Color.White.copy(alpha = 0.72f),
            topLeft = Offset(x, keyTop),
            size = Size(w, 1f),
        )
    }
    // ② 底边 inset 0 -1px/-2px 0 rgba(strong,.22/.17)
    drawLine(
        color = strong.copy(alpha = botAlpha),
        start = Offset(x, keyTop + keyH - 1f),
        end = Offset(x + w, keyTop + keyH - 1f),
        strokeWidth = if (isRight) 1f else 2f,
    )
    // ③ 外框 0 0 0 1px rgba(base,.1)
    drawRect(
        color = com.musicsheet.tv.ui.theme.Accent.copy(alpha = ringAlpha),
        topLeft = Offset(x - 0.5f, keyTop),
        size = Size(w + 1f, keyH),
        style = Stroke(width = 1f),
    )
}

/**
 * 黑键 glow:渐变 + 多重 inset(暗顶 + 内彩框 + 底彩条)+ 外框。
 * 对齐 keyboard.css .kb-key-b.glow-R/.glow-L。
 */
fun DrawScope.drawBlackKeyGlow(
    x: Float, keyTop: Float, w: Float, blackH: Float,
    isRight: Boolean,
) {
    val baseColor = if (isRight) com.musicsheet.tv.ui.theme.HandRight
        else com.musicsheet.tv.ui.theme.HandLeft
    val rimColor = if (isRight) Color(0xFF7DA8E1) else Color(0xFFE7A489)
    val topAlpha = if (isRight) KB_TOP_INSET_ALPHA_R else KB_TOP_INSET_ALPHA_L
    val rimAlpha = if (isRight) KB_INNER_RIM_ALPHA_R else KB_INNER_RIM_ALPHA_L
    val stripAlpha = if (isRight) KB_BOT_STRIP_ALPHA_R else KB_BOT_STRIP_ALPHA_L

    // ① 暗顶 inset 0 6px 9px rgba(dark,.58):顶 9px 黑色渐变
    drawRect(
        brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = topAlpha),
            1f to Color.Black.copy(alpha = 0f),
        ),
        topLeft = Offset(x, keyTop),
        size = Size(w, KB_TOP_INSET_H),
    )
    // ② 内彩框 inset 0 0 0 1px rgba(rim,.27):整圈 1px Stroke
    drawRect(
        color = rimColor.copy(alpha = rimAlpha),
        topLeft = Offset(x, keyTop),
        size = Size(w, blackH),
        style = Stroke(width = 1f),
    )
    // ③ 左右侧 inset ±2px 0 0 rgba(base,.18)
    drawLine(
        color = baseColor.copy(alpha = 0.18f),
        start = Offset(x + 1f, keyTop),
        end = Offset(x + 1f, keyTop + blackH),
        strokeWidth = 2f,
    )
    drawLine(
        color = baseColor.copy(alpha = 0.18f),
        start = Offset(x + w - 1f, keyTop),
        end = Offset(x + w - 1f, keyTop + blackH),
        strokeWidth = 2f,
    )
    // ④ 底彩条 inset 0 -5px 0 rgba(light,.48)
    val stripColor = if (isRight) Color(0xFF86B1E8) else Color(0xFFE89F82)
    drawRect(
        color = stripColor.copy(alpha = stripAlpha),
        topLeft = Offset(x, keyTop + blackH - KB_BOT_STRIP_H),
        size = Size(w, KB_BOT_STRIP_H),
    )
}

// ── MIDI 实时按键高亮(MIDI 键盘按下反馈,青绿色) ───────────────

/** 白键 MIDI 按下高亮:顶内凹阴影 + 亮边 + 底边 + 外框。 */
fun DrawScope.drawWhiteKeyMidiGlow(x: Float, keyTop: Float, w: Float, keyH: Float) {
    val strong = Color(0xFF176B4F)
    // top inset
    drawRect(
        brush = Brush.verticalGradient(0f to strong.copy(alpha = 0.22f), 1f to strong.copy(alpha = 0f)),
        topLeft = Offset(x, keyTop),
        size = Size(w, KW_TOP_INSET_H),
    )
    // top highlight
    drawRect(
        color = Color.White.copy(alpha = 0.82f),
        topLeft = Offset(x, keyTop),
        size = Size(w, 1f),
    )
    // bottom edge
    drawLine(
        color = strong.copy(alpha = 0.14f),
        start = Offset(x, keyTop + keyH - 1f),
        end = Offset(x + w, keyTop + keyH - 1f),
        strokeWidth = 2f,
    )
    // outer ring
    drawRect(
        color = com.musicsheet.tv.ui.theme.MidiKeyBlack3.copy(alpha = 0.14f),
        topLeft = Offset(x - 0.5f, keyTop),
        size = Size(w + 1f, keyH),
        style = Stroke(width = 1f),
    )
}

/** 黑键 MIDI 按下高亮:暗顶 + 内亮框 + 侧光 + 底彩条。 */
fun DrawScope.drawBlackKeyMidiGlow(x: Float, keyTop: Float, w: Float, blackH: Float) {
    drawRect(
        brush = Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.58f), 1f to Color.Black.copy(alpha = 0f)),
        topLeft = Offset(x, keyTop),
        size = Size(w, KB_TOP_INSET_H),
    )
    drawRect(
        color = Color(0xFF8DE0C1).copy(alpha = 0.28f),
        topLeft = Offset(x, keyTop),
        size = Size(w, blackH),
        style = Stroke(width = 1f),
    )
    val side = com.musicsheet.tv.ui.theme.MidiKeyBlack3.copy(alpha = 0.20f)
    drawLine(side, Offset(x + 1f, keyTop), Offset(x + 1f, keyTop + blackH), strokeWidth = 2f)
    drawLine(side, Offset(x + w - 1f, keyTop), Offset(x + w - 1f, keyTop + blackH), strokeWidth = 2f)
    drawRect(
        color = Color(0xFFA0E9CD).copy(alpha = 0.45f),
        topLeft = Offset(x, keyTop + blackH - KB_BOT_STRIP_H),
        size = Size(w, KB_BOT_STRIP_H),
    )
}

/**
 * 基础白键(非高亮)inset 阴影:底内阴影 + 顶白边。
 * 对齐 keyboard.css .kb-key-w box-shadow。
 */
fun DrawScope.drawWhiteKeyInset(x: Float, keyTop: Float, w: Float, keyH: Float) {
    // inset 0 -4px 0 rgba(16,24,40,.045)
    drawRect(
        brush = Brush.verticalGradient(
            0f to Color(0xFF101828).copy(alpha = 0f),
            1f to Color(0xFF101828).copy(alpha = KW_BASE_BOT_ALPHA),
        ),
        topLeft = Offset(x, keyTop + keyH - 4f),
        size = Size(w, 4f),
    )
    // inset 0 1px 0 #fff
    drawRect(
        color = Color.White,
        topLeft = Offset(x, keyTop),
        size = Size(w, 1f),
    )
}

/**
 * 基础黑键(非高亮)inset + outer 投影。
 * 对齐 keyboard.css .kb-key-b box-shadow。
 */
fun DrawScope.drawBlackKeyInset(x: Float, keyTop: Float, w: Float, blackH: Float) {
    // outer drop 0 3px 5px rgba(0,0,0,.23)(减层到2层,降低 drawCall)
    drawDropShadow(x, keyTop, w, blackH, Color.Black, KB_BASE_DROP_BLUR, KB_BASE_DROP_DY, 0.23f,
        cornerX = 4f, cornerY = 4f, layers = 2)
    // inset 0 -4px 0 rgba(0,0,0,.32)
    drawRect(
        brush = Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0f),
            1f to Color.Black.copy(alpha = KB_BASE_BOT_ALPHA),
        ),
        topLeft = Offset(x, keyTop + blackH - 4f),
        size = Size(w, 4f),
    )
    // inset 0 1px 0 rgba(255,255,255,.08)
    drawRect(
        color = Color.White.copy(alpha = 0.08f),
        topLeft = Offset(x, keyTop),
        size = Size(w, 1f),
    )
}

/**
 * 音符高亮:在已绘音符头上叠绘一个 accent 色的同形 glyph(对齐 Web .note-elem.playing recolor)。
 * 用 Bravura NOTEHEAD_BLACK/HALF/WHOLE 字形,fill=#4F78C9(左右手同色),尺寸=音符头本身。
 *
 * @param duration 音符时值(决定字形:WHOLE/HALF/BLACK)
 * @param cx 符头中心 x(画布像素,已含 scale)
 * @param cy 符头中线 y(画布像素)
 * @param fontSize 字号(= layout.fontSize × scale)
 */
fun DrawScope.drawNoteheadHighlight(
    duration: DurationValue,
    cx: Float, cy: Float, fontSize: Float,
    alpha: Float = 1f,
) {
    val glyph = when (duration) {
        DurationValue.WHOLE -> Glyph.NOTEHEAD_WHOLE
        DurationValue.HALF -> Glyph.NOTEHEAD_HALF
        else -> Glyph.NOTEHEAD_BLACK
    }
    // 复用 StaffCanvas 的 textPaint 缓存(避免每帧 new Paint)
    val paint = com.musicsheet.tv.render.staff.textPaint(
        color = Accent.toArgb(),
        textSize = fontSize,
        align = android.graphics.Paint.Align.CENTER,
        typeface = com.musicsheet.tv.App.bravuraTypeface,
        typefaceId = 0,  // Bravura
        alpha = alpha.coerceIn(0f, 1f),
    )
    // ★ cy = 符头中线 y(= staffBaseY + stepToY(...)),与原始 DrawOp.Glyph 绘制完全同口径:
    //   StaffCanvas.kt 把 op.y 当 baseline 画(Web 用 dominant-baseline=alphabetic,y 也是 baseline),
    //   高亮层必须用同一规则——不加任何垂直偏移,否则高亮 glyph 会比原符头偏低。
    //   (原 cy + fontSize*0.35 是错的,会让蓝色高亮下移约 16px,盖不到原音符头。)
    drawContext.canvas.nativeCanvas.drawText(glyph, cx, cy, paint)
}
