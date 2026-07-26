package com.musicsheet.tv.ui.practice.widgets

import android.view.Choreographer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember

// FpsMonitor —— 实时 fps + 掉帧检测(挂 Choreographer.FrameCallback)。
// 用法:放 PracticeScreen 根部 <FpsMonitor() />。
// logcat 过滤:adb logcat -s PerfFps:I
@Composable
fun FpsMonitor(tag: String = "PerfFps") {
    val frameCount = remember { mutableLongStateOf(0L) }
    val lastReport = remember { mutableLongStateOf(0L) }
    val lastFrame = remember { mutableLongStateOf(0L) }
    val jankCount = remember { mutableLongStateOf(0L) }

    DisposableEffect(Unit) {
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                frameCount.longValue++
                // 掉帧检测:间隔 > 20ms(60fps=16.67ms,留余量)算一次 jank
                if (lastFrame.longValue > 0) {
                    val intervalMs = (frameTimeNanos - lastFrame.longValue) / 1_000_000.0
                    if (intervalMs > 20.0) jankCount.longValue++
                }
                lastFrame.longValue = frameTimeNanos
                // 每秒报一次
                if (frameTimeNanos - lastReport.longValue >= 1_000_000_000L) {
                    val elapsedSec = (frameTimeNanos - lastReport.longValue) / 1_000_000_000.0
                    val fps = frameCount.longValue / elapsedSec
                    android.util.Log.i(tag,
                        "fps=%.1f frames=%d jank=%d (%.1f%%)".format(
                            fps, frameCount.longValue, jankCount.longValue,
                            jankCount.longValue * 100.0 / frameCount.longValue))
                    frameCount.longValue = 0L
                    jankCount.longValue = 0L
                    lastReport.longValue = frameTimeNanos
                }
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        Choreographer.getInstance().postFrameCallback(callback)
        onDispose {
            Choreographer.getInstance().removeFrameCallback(callback)
        }
    }
}
