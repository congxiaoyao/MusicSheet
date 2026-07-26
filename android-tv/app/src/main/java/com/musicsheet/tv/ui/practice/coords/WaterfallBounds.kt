package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.render.SystemGeom

// 瀑布浮层边界计算 —— 提取自 PracticeScreen 的协调逻辑,使其可单测(对齐 Web practice-app.ts updateBounds)。
//
// 核心:瀑布区上边界 fallTop 跟随"当前系统行底"(行底 = topPad + (yTop+height)*scale − scroll),
// 下边界 = 键盘顶。换行瞬间新行在视口下方、行底 y 会突变成一个大值(>1.5×键盘高),此时钳到上一帧
// 已知值,防止瀑布区塌陷到键盘以下;scrollState 每帧推进后实时值回归,钳制只影响本帧。

/**
 * 算瀑布区上边界(overlay 坐标)。
 *
 * @param curSysIdx 当前系统索引(<0 表示未播放,返回 0)
 * @param systems 系统几何列表
 * @param scale 显示宽/内部宽(谱面等比缩放)
 * @param topPadPx 谱表列顶部 padding(px)
 * @param scrollPx 当前滚动偏移(scrollState.value,px)
 * @param lastLineBottomPx 上一帧的行底(用于换行突跳钳制);<=0 表示无历史
 * @param keyboardTopPx 键盘顶 y(= 舞台高 − 键盘高),瀑布下边界
 * @param keyboardHeightPx 键盘高(用于算钳制阈值 1.5×)
 * @return fallTop 瀑布上边界(已 clamp 到 [0, keyboardTopPx-20])
 */
fun computeFallTop(
    curSysIdx: Int,
    systems: List<SystemGeom>,
    scale: Float,
    topPadPx: Float,
    scrollPx: Float,
    lastLineBottomPx: Float,
    keyboardTopPx: Float,
    keyboardHeightPx: Float,
): Float {
    val rawLineBottomPx = if (curSysIdx >= 0 && systems.isNotEmpty()) {
        val sys = systems[curSysIdx]
        topPadPx + ((sys.yTop + sys.height) * scale).toFloat() - scrollPx
    } else 0f
    val clampThreshold = keyboardHeightPx * 1.5f
    val lineBottomPx = if (lastLineBottomPx > 0 && kotlin.math.abs(rawLineBottomPx - lastLineBottomPx) > clampThreshold) {
        lastLineBottomPx
    } else rawLineBottomPx
    val fallMargin = 20f
    return lineBottomPx.coerceIn(0f, (keyboardTopPx - fallMargin).coerceAtLeast(0f))
}

/**
 * 提词器滚动目标(对齐 Web computeScrollTarget:1103-1114):把当前系统 treble 五线第一线(staffTopY)
 * 锚定到视口顶下方 currentTopPad(=90dp),而非 yTop/bbox-top。锚 staffTopY 消除字体度量虚高漂移。
 *
 * @return 目标 scrollTop(内容坐标 px),已 clamp 到 [0, maxScroll]。
 *   lastSysIdx:换行才滚闸门——仅当系统变化(sysIdx != lastSysIdx)才返回有效目标,否则返回 null(不滚)。
 */
fun computeTeleprompterScrollTarget(
    curSysIdx: Int,
    systems: List<SystemGeom>,
    scale: Float,
    topPadPx: Float,
    currentTopPadPx: Float,
    maxScroll: Int,
    lastSysIdx: Int,
): Int? {
    if (curSysIdx < 0 || curSysIdx == lastSysIdx || systems.isEmpty() || maxScroll <= 0) return null
    val sys = systems[curSysIdx]
    val targetContentPx = topPadPx + (sys.staffTopY * scale).toFloat() - currentTopPadPx
    return targetContentPx.toInt().coerceIn(0, maxScroll)
}
