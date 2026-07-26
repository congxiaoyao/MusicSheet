package com.musicsheet.tv.render.staff

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.ui.theme.ScorePaper

// 曲谱库卡片缩略图:前两小节五线谱,小尺寸 Canvas 渲染。
// 移植自 Web library.ts:87-106 thumbSvg。

@Composable
fun ScoreThumbnail(
    score: Score,
    modifier: Modifier = Modifier,
    height: androidx.compose.ui.unit.Dp = 110.dp,
) {
    // 取前两小节(或更少)
    val thumbMeasures = minOf(2, score.meta.totalMeasures)
    val piece = remember(score) {
        if (thumbMeasures == 0) null
        else rangeToPiece(score, 0, thumbMeasures, ActiveStaff.TREBLE)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .background(ScorePaper)
    ) {
        if (piece == null || piece.notes.isEmpty()) {
            // 空曲谱占位(后续在卡片层处理文字)
            return@Box
        }
        val layout = remember(piece) { computeLayout(piece, 560.0, STAFF_TOP_PRACTICE) }
        // 裁掉简谱区:只保留五线谱部分(viewBoxYOffset 到 staffBottom + 少量留白)
        val cropTop = layout.viewBoxYOffset
        val cropBottom = layout.staffBottom + 8
        val cropHeight = cropBottom - cropTop
        val ops = remember(piece, layout) {
            renderStaff(StaffRenderInput(piece, layout, suppressBarLines = false))
        }
        val density = LocalDensity.current
        Canvas(modifier = Modifier.fillMaxSize()) {
            val wPx = size.width
            val scale = (wPx / layout.width).toFloat()
            // 垂直裁剪:只画 cropTop..cropBottom 区间
            drawStaffOps(ops, scale, offsetX = 0f, offsetY = (-cropTop * scale).toFloat())
        }
    }
}
