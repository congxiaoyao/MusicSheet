package com.musicsheet.tv.render.staff

/**
 * SVG path 字符串解析(仅支持 M/Q 命令,对应 [DrawOp.Path] 实际产出的子集)。
 *
 * ## 背景
 * [DrawOp.Path.d] 是 SVG 风格路径字符串,由 [StaffRenderer](tie 弧) 和 [JianpuRenderer](简谱弧/连结线) 产出,
 * 格式统一为 `"M x1 y1 Q mx my x2 y2"`(moveTo + 1 个 quadraticTo)。
 *
 * ## 为什么抽成纯函数
 * 同一个 d 字符串要被两路绘制消费:
 * - Compose 路径([StaffCanvas] 的 `drawPath`,用 [androidx.compose.ui.graphics.Path])
 * - 原生 Canvas 路径([ScoreSheet] 栅格化时的 `android.graphics.Canvas.drawPath`,用 [android.graphics.Path])
 * 解析逻辑(切 token + 识别命令 + 取坐标)是两路共享的核心,抽成纯数据 [SvgPathCmd] 序列,
 * 各路自己 `when` 分发到对应 Path API。这样保证两路绘制结果像素一致,且纯解析逻辑可单测。
 */
internal sealed class SvgPathCmd {
    /** moveTo(x, y) */
    data class M(val x: Double, val y: Double) : SvgPathCmd()
    /** quadraticBezier(ctrlX, ctrlY, endX, endY) */
    data class Q(val c1x: Double, val c1y: Double, val x: Double, val y: Double) : SvgPathCmd()
}

/**
 * 解析 SVG path 字符串为命令序列。只处理 M/moveTo 与 Q/quadraticTo(项目实际产出的全部命令)。
 *
 * 格式约定(与 [StaffCanvas.parseComposePath] 保持一致):
 * - token 以空白分隔
 * - "M x y" → [SvgPathCmd.M]
 * - "Q x1 y1 x2 y2" → [SvgPathCmd.Q]
 * - 其他命令(若出现)跳过一个 token,不报错(防御性,当前产出不会触发)
 *
 * @param d SVG path 字符串,如 "M 100 200 Q 150 100 200 200"
 * @return 命令序列,保持原顺序。空/非法输入返回空列表。
 */
internal fun parseSvgPath(d: String): List<SvgPathCmd> {
    val tokens = d.trim().split(Regex("\\s+"))
    if (tokens.isEmpty() || tokens[0].isEmpty()) return emptyList()
    val out = ArrayList<SvgPathCmd>(2)  // tie/arc 典型 1M+1Q,预分配避免扩容
    var i = 0
    while (i < tokens.size) {
        when (tokens[i]) {
            "M" -> {
                if (i + 2 >= tokens.size) return out  // 坐标不全,防御性截断
                out.add(SvgPathCmd.M(tokens[i + 1].toDouble(), tokens[i + 2].toDouble()))
                i += 3
            }
            "Q" -> {
                if (i + 4 >= tokens.size) return out
                out.add(SvgPathCmd.Q(
                    tokens[i + 1].toDouble(), tokens[i + 2].toDouble(),
                    tokens[i + 3].toDouble(), tokens[i + 4].toDouble()))
                i += 5
            }
            else -> i++  // 未知命令跳过(防御性)
        }
    }
    return out
}
