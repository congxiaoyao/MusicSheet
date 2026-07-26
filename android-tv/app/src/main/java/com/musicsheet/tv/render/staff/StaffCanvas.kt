package com.musicsheet.tv.render.staff

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas

// Canvas 绘制层:把 DrawOp 列表渲染到 DrawScope。
// 内部坐标系(staff space 单位)→ 画布坐标的缩放与平移由 [scale] 控制。

/** 把 DrawOp 列表绘制到 DrawScope。
 *  @param scale staff space → 像素的缩放(layout 内部坐标 × scale = 画布像素)
 *  @param offsetX/offsetY 内部坐标系原点在画布上的偏移(像素)
 */
fun DrawScope.drawStaffOps(
    ops: List<DrawOp>,
    scale: Float,
    offsetX: Float = 0f,
    offsetY: Float = 0f,
    alpha: Float = 1f,
) {
    val native = drawContext.canvas.nativeCanvas
    for (op in ops) {
        when (op) {
            is DrawOp.Line -> {
                val p = androidPaint(op.stroke, (op.strokeWidth * scale).toFloat(), alpha = alpha)
                native.drawLine(
                    (offsetX + op.x1 * scale).toFloat(),
                    (offsetY + op.y1 * scale).toFloat(),
                    (offsetX + op.x2 * scale).toFloat(),
                    (offsetY + op.y2 * scale).toFloat(),
                    p,
                )
            }
            is DrawOp.Rect -> {
                val l = (offsetX + op.x * scale).toFloat()
                val t = (offsetY + op.y * scale).toFloat()
                val r = (offsetX + (op.x + op.w) * scale).toFloat()
                val b = (offsetY + (op.y + op.h) * scale).toFloat()
                if (op.fill != NONE) {
                    native.drawRect(l, t, r, b, androidPaintFill(op.fill, alpha))
                }
                if (op.stroke != NONE) {
                    native.drawRect(l, t, r, b, androidPaint(op.stroke, (op.strokeWidth * scale).toFloat(),
                        style = android.graphics.Paint.Style.STROKE, alpha = alpha))
                }
            }
            is DrawOp.Polygon -> {
                val pts = op.points
                if (pts.isEmpty()) continue
                val path = android.graphics.Path()
                path.moveTo(
                    (offsetX + pts[0].first * scale).toFloat(),
                    (offsetY + pts[0].second * scale).toFloat(),
                )
                for (i in 1 until pts.size) {
                    path.lineTo(
                        (offsetX + pts[i].first * scale).toFloat(),
                        (offsetY + pts[i].second * scale).toFloat(),
                    )
                }
                path.close()
                native.drawPath(path, androidPaintFill(op.fill, alpha))
            }
            is DrawOp.Glyph -> {
                val align = when (op.anchor) {
                    TextAnchor.START -> android.graphics.Paint.Align.LEFT
                    TextAnchor.MIDDLE -> android.graphics.Paint.Align.CENTER
                    TextAnchor.END -> android.graphics.Paint.Align.RIGHT
                }
                val paint = textPaint(
                    color = op.fill,
                    textSize = (op.fontSize * scale).toFloat(),
                    align = align,
                    typeface = bravuraTypeface,
                    typefaceId = 0,  // Bravura
                    alpha = alpha,
                )
                native.drawText(
                    op.char,
                    (offsetX + op.x * scale).toFloat(),
                    (offsetY + op.y * scale).toFloat(),
                    paint,
                )
            }
            is DrawOp.Text -> {
                val align = when (op.anchor) {
                    TextAnchor.START -> android.graphics.Paint.Align.LEFT
                    TextAnchor.MIDDLE -> android.graphics.Paint.Align.CENTER
                    TextAnchor.END -> android.graphics.Paint.Align.RIGHT
                }
                val paint = textPaint(
                    color = op.fill,
                    textSize = (op.fontSize * scale).toFloat(),
                    align = align,
                    typeface = android.graphics.Typeface.SERIF,
                    typefaceId = 1,  // Serif
                    alpha = alpha,
                )
                native.drawText(
                    op.text,
                    (offsetX + op.x * scale).toFloat(),
                    (offsetY + op.y * scale).toFloat(),
                    paint,
                )
            }
            is DrawOp.Path -> {
                val path = parseComposePath(op.d, scale, offsetX, offsetY)
                if (op.fill != NONE) {
                    drawPath(path, op.fill.toColor().copy(alpha = alpha))
                }
                if (op.stroke != NONE) {
                    drawPath(
                        path, op.stroke.toColor().copy(alpha = alpha),
                        style = Stroke(width = (op.strokeWidth * scale).toFloat(),
                            cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }
            }
            is DrawOp.Circle -> {
                drawCircle(
                    color = op.fill.toColor().copy(alpha = alpha),
                    radius = (op.r * scale).toFloat(),
                    center = Offset(
                        (offsetX + op.cx * scale).toFloat(),
                        (offsetY + op.cy * scale).toFloat(),
                    ),
                )
            }
        }
    }
}

// 字体 typeface(App.onCreate 预加载,渲染层直接复用)
private val bravuraTypeface: android.graphics.Typeface
    get() = com.musicsheet.tv.App.bravuraTypeface

// ── Paint 缓存(阶段1 性能优化)──────────────────────────────────
// 问题:原实现每个 DrawOp 每帧 new 一个 Paint + 设 6 字段,一曲上千 op × 60fps
//      → 每秒 4-5 万短命对象,GC 抖动卡顿(实测一次 GC 释放 17 万对象)。
// 方案:DrawOp 是预计算纯数据,颜色/线宽/样式固定,只有 alpha 变(卡拉OK 三档 1.0/0.48/0.28)。
//      按 (color, strokeWidth, style, alpha桶) 缓存 Paint,命中复用。
//      alpha 量化成桶(三档离散值无精度损失),避免浮点 key 爆炸。
// 安全性:当前代码每个分支都是「new + 设全字段 + 立即用 + 不持有引用」,缓存复用安全。

/** alpha 量化成桶(×100 取整):1.0→100, 0.48→48, 0.28→28。消除浮点 key 爆炸。 */
internal fun alphaBucket(a: Float): Int = (a.coerceIn(0f, 1f) * 100 + 0.5f).toInt()

/** 几何类 Paint(线/矩形/多边形)的 key:color + strokeWidth + style + alpha桶 */
private data class GeomPaintKey(val color: Int, val strokeWidth: Float,
                                val styleOrdinal: Int, val alphaBucket: Int)

/** 文本类 Paint(Glyph/Text)的 key:color + textSize + textAlign + typefaceId + alpha桶 */
private data class TextPaintKey(val color: Int, val textSize: Float,
                                val alignOrdinal: Int, val typefaceId: Int, val alphaBucket: Int)

private val geomPaintCache = android.util.LruCache<GeomPaintKey, android.graphics.Paint>(256)
private val textPaintCache = android.util.LruCache<TextPaintKey, android.graphics.Paint>(256)

internal fun geomPaint(color: Int, strokeWidth: Float,
                      style: android.graphics.Paint.Style, alpha: Float): android.graphics.Paint {
    val key = GeomPaintKey(color, strokeWidth, style.ordinal, alphaBucket(alpha))
    geomPaintCache.get(key)?.let { return it }
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        this.strokeWidth = strokeWidth
        this.style = style
        strokeCap = android.graphics.Paint.Cap.ROUND
        this.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
    }
    geomPaintCache.put(key, p)
    return p
}

internal fun textPaint(color: Int, textSize: Float, align: android.graphics.Paint.Align,
                      typeface: android.graphics.Typeface, typefaceId: Int,
                      alpha: Float): android.graphics.Paint {
    val key = TextPaintKey(color, textSize, align.ordinal, typefaceId, alphaBucket(alpha))
    textPaintCache.get(key)?.let { return it }
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        this.textSize = textSize
        this.typeface = typeface
        this.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        textAlign = align
    }
    textPaintCache.put(key, p)
    return p
}

private fun androidPaint(color: Int, strokeWidth: Float,
                         style: android.graphics.Paint.Style = android.graphics.Paint.Style.FILL,
                         alpha: Float = 1f): android.graphics.Paint =
    geomPaint(color, strokeWidth, style, alpha)

private fun androidPaintFill(color: Int, alpha: Float = 1f): android.graphics.Paint =
    geomPaint(color, 0f, android.graphics.Paint.Style.FILL, alpha)

/** 解析简单 SVG path(支持 M x y / Q mx cy x y),用于连结弧 → Compose Path */
private fun parseComposePath(d: String, scale: Float, offX: Float, offY: Float): Path {
    val path = Path()
    val tokens = d.trim().split(Regex("\\s+"))
    var i = 0
    while (i < tokens.size) {
        when (tokens[i]) {
            "M" -> {
                path.moveTo(
                    (offX + tokens[i + 1].toDouble() * scale).toFloat(),
                    (offY + tokens[i + 2].toDouble() * scale).toFloat(),
                )
                i += 3
            }
            "Q" -> {
                path.quadraticTo(
                    (offX + tokens[i + 1].toDouble() * scale).toFloat(),
                    (offY + tokens[i + 2].toDouble() * scale).toFloat(),
                    (offX + tokens[i + 3].toDouble() * scale).toFloat(),
                    (offY + tokens[i + 4].toDouble() * scale).toFloat(),
                )
                i += 5
            }
            else -> i++
        }
    }
    return path
}

// ARGB int → Compose Color
fun Int.toColor(): Color = Color(this)
