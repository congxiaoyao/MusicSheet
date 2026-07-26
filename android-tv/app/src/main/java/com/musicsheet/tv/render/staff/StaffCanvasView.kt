package com.musicsheet.tv.render.staff

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.ui.theme.ScorePaper

// 五线谱 Canvas 渲染 Composable

/**
 * 渲染单个系统的单谱表(treble 或 bass)到 Canvas。
 * 内部坐标(staff space)按 [targetWidthPx] / layout.width 缩放到画布像素。
 */
@Composable
fun StaffCanvasView(
    piece: Piece,
    modifier: Modifier = Modifier,
    suppressBarLines: Boolean = false,
    highlightIndices: Set<Int> = emptySet(),
    staffTopOverride: Double = STAFF_TOP_PRACTICE,
    backgroundColor: Color = ScorePaper,
) {
    val layout = computeLayout(piece, 1056.0, staffTopOverride)
    val ops = renderStaff(
        StaffRenderInput(piece, layout, suppressBarLines, highlightIndices)
    )
    val density = LocalDensity.current
    val widthPx = with(density) { 1056.dp.toPx() }
    val scale = (widthPx / layout.width).toFloat()
    val heightPx = (layout.height * scale)

    Box(
        modifier = modifier
            .width(1056.dp)
            .height(with(density) { (heightPx.toInt()).toDp() })
            .background(backgroundColor)
    ) {
        Canvas(
            modifier = Modifier
                .width(1056.dp)
                .height(with(density) { (heightPx.toInt()).toDp() })
        ) {
            drawStaffOps(ops, scale, offsetX = 0f, offsetY = 0f)
        }
    }
}
