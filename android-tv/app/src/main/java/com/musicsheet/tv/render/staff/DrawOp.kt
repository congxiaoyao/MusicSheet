package com.musicsheet.tv.render.staff

import com.musicsheet.tv.core.model.Accidental
import com.musicsheet.tv.render.glyph.advanceSS

// 绘制指令中间表示(IR)——渲染逻辑产出它,Canvas/Compose 绘制层遍历执行。
// 解耦渲染计算与具体绘制后端,使渲染逻辑可单测、可复用(五线谱/缩略图/练琴谱表共用)。

/** 绘制指令(密封类)。坐标均为内部坐标系(staff space 单位),绘制时按缩放比换算。 */
sealed class DrawOp {
    /** 画一条线段 */
    data class Line(val x1: Double, val y1: Double, val x2: Double, val y2: Double,
                    val stroke: Int = INK, val strokeWidth: Double = 1.3) : DrawOp()

    /** 画一个矩形(可填充/描边) */
    data class Rect(val x: Double, val y: Double, val w: Double, val h: Double,
                    val fill: Int = INK, val stroke: Int = NONE, val strokeWidth: Double = 0.0,
                    val rx: Double = 0.0) : DrawOp()

    /** 画一个多边形(填充) */
    data class Polygon(val points: List<Pair<Double, Double>>, val fill: Int = INK) : DrawOp()

    /** 画一个字形(Bravura 字体) */
    data class Glyph(val char: String, val x: Double, val y: Double, val fontSize: Double,
                     val fill: Int = INK, val anchor: TextAnchor = TextAnchor.MIDDLE,
                     val fontFamily: FontFamily = FontFamily.BRAVURA) : DrawOp()

    /** 画文本(衬线体,用于简谱数字) */
    data class Text(val text: String, val x: Double, val y: Double, val fontSize: Double,
                    val fill: Int = INK, val anchor: TextAnchor = TextAnchor.MIDDLE,
                    val fontFamily: FontFamily = FontFamily.SERIF) : DrawOp()

    /** 画路径(SVG path 风格,用于连结弧) */
    data class Path(val d: String, val stroke: Int = INK, val strokeWidth: Double = 1.3,
                    val fill: Int = NONE) : DrawOp()

    /** 画圆点(八度点/附点等) */
    data class Circle(val cx: Double, val cy: Double, val r: Double, val fill: Int = INK) : DrawOp()
}

enum class TextAnchor { START, MIDDLE, END }
enum class FontFamily { BRAVURA, SERIF }

// 颜色常量(ARGB)
const val NONE = 0
const val INK = 0xFF1F2430.toInt()
const val INK_MUTED = 0xFF475569.toInt()
// 练琴页 accent 收口为 practice-brand(对齐 Color.kt Accent #4F78C9)
const val ACCENT = 0xFF4F78C9.toInt()
const val STAFF_INK = 0xFF1E293B.toInt()
// 手色(对齐 waterfall / keyboard 高亮,DrawOp 用 Int ARGB)
const val HAND_RIGHT = 0xFF4F78C9.toInt()
const val HAND_LEFT = 0xFFD37A58.toInt()

// 五线谱渲染常量(对齐 staff.ts)
const val W_STAFF = 0.13
const val W_BARLINE = 0.16
const val W_BARLINE_FINAL = 0.5
const val W_LEDGER = 0.16
const val W_STEM = 0.24
const val INK_HALF_W_RATIO = 0.497
const val HEAD_TANGENT_OFFSET = 0.16
const val BEAM_THICKNESS = 0.5
const val BEAM_GAP = 0.75
const val BEAM_OVERHANG = 3.5
const val STEM_MIN_BEAM = 3.0
const val MAX_BEAM_SLOPE = 1.5
const val STEM_LEN = 3.5

/** 符干宽度(像素),最小 1.5 */
fun stemWidth(ss: Double): Double = maxOf(1.5, W_STEM * ss)

/** 音符头墨迹半宽 */
fun headInkHalfW(whole: Boolean, ss: Double): Double {
    val adv = if (whole) advanceSS("noteheadWhole") else advanceSS("noteheadBlack")
    return adv * INK_HALF_W_RATIO * ss
}
