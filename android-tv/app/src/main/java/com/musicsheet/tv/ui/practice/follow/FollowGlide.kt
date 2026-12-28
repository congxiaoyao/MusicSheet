package com.musicsheet.tv.ui.practice.follow

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 跟弹画面拍位的滑动计算 + 速度统计。
 * 纯逻辑:时间/伴奏拍位都由调用方传入,不依赖 Android。
 *
 * 两种滑动:
 *  - 按时间:from → to,持续 durationMs。
 *  - 按伴奏时钟:visual = from + (to − from) × (clock − fromClock) / (to − fromClock),截断在 [from, to]。
 */
class FollowGlide {

    companion object {
        const val NEAR_BACKING_BEATS = 0.5
        const val CLOCK_MIN_REMAIN_BEATS = 0.05
        const val FAST_GLIDE_MS = 200.0
        const val SHORT_CLOCK_GLIDE_MS = 80.0
        const val BACKING_STOP_GLIDE_MS = 200.0
        const val MIN_STABLE_GLIDE_MS = 80.0
        const val MAX_STABLE_GLIDE_MS = 3000.0
        const val MAX_SAMPLES = 4
        const val MIN_STABLE_SAMPLES = 3
        const val STABLE_MAX_RATIO = 1.5
    }

    var visualBeat: Double = 0.0
        private set

    /** 最近几次「弹一拍花的时间」(ms/拍) */
    private val samples = ArrayList<Double>(MAX_SAMPLES + 1)
    val speedSamples: List<Double> get() = samples.toList()

    private var lastAdvanceMs: Long? = null
    private var lastAdvanceBeat: Double = 0.0

    private var motion: Motion? = null
    val isGliding: Boolean get() = motion != null

    private sealed interface Motion {
        val from: Double
        val to: Double
    }

    private data class TimeGlide(
        override val from: Double, override val to: Double,
        val startMs: Double, val durationMs: Double,
    ) : Motion

    private data class ClockGlide(
        override val from: Double, override val to: Double,
        val fromClock: Double,
    ) : Motion

    /** 直接落位(不动画),统计保留 */
    fun snap(beat: Double) {
        visualBeat = beat
        motion = null
    }

    /** seek / 回 A / 回开头:落位并清空速度统计 */
    fun reset(beat: Double) {
        snap(beat)
        clearStats()
    }

    fun clearStats() {
        samples.clear()
        lastAdvanceMs = null
        lastAdvanceBeat = 0.0
    }

    /** 显式按时间滑(如回起点 / 初始位置) */
    fun startTimeGlide(from: Double, to: Double, nowMs: Long, durationMs: Double) {
        if (to <= from) {
            snap(to)
            return
        }
        visualBeat = from
        motion = TimeGlide(from, to, nowMs.toDouble(), max(1.0, durationMs))
    }

    /** 显式按伴奏时钟滑(如起始位置 S → 用户第一步) */
    fun startClockGlide(from: Double, to: Double, fromClock: Double) {
        if (to <= from) {
            snap(to)
            return
        }
        visualBeat = from
        motion = ClockGlide(from, to, fromClock)
    }

    /**
     * 前进到下一目标:记录速度样本并选择滑动方式。
     * @param fromStepBeat 刚完成那一步的拍位
     * @param targetBeat 下一目标拍位(下一音或终点)
     * @param backingActive 伴奏时钟是否在走
     * @param backingBeat 当前伴奏拍位(不走时为 null)
     */
    fun beginAdvance(
        fromStepBeat: Double,
        targetBeat: Double,
        nowMs: Long,
        backingActive: Boolean,
        backingBeat: Double?,
    ) {
        recordSample(fromStepBeat, nowMs)
        val start = visualBeat
        if (targetBeat <= start) {
            snap(targetBeat)
            return
        }
        if (backingActive && backingBeat != null && abs(fromStepBeat - backingBeat) <= NEAR_BACKING_BEATS) {
            if (targetBeat - backingBeat > CLOCK_MIN_REMAIN_BEATS) {
                motion = ClockGlide(start, targetBeat, backingBeat)
                return
            }
            // 伴奏已经到达或离目标太近:80ms 快速滑完
            startTimeGlide(start, targetBeat, nowMs, SHORT_CLOCK_GLIDE_MS)
            return
        }
        if (isStable()) {
            val avg = samples.average()
            val beatSpan = max(1e-6, targetBeat - fromStepBeat)
            val dur = (avg * beatSpan).coerceIn(MIN_STABLE_GLIDE_MS, MAX_STABLE_GLIDE_MS)
            startTimeGlide(start, targetBeat, nowMs, dur)
            return
        }
        startTimeGlide(start, targetBeat, nowMs, FAST_GLIDE_MS)
    }

    /**
     * 每帧更新画面拍位。
     * @param backingBeat 当前伴奏拍位;伴奏已停时为 null(自动把时钟滑动转成时间滑动)
     */
    fun update(nowMs: Long, backingBeat: Double?): Double {
        val m = motion ?: return visualBeat
        when (m) {
            is TimeGlide -> {
                val p = if (m.durationMs <= 0) 1.0 else ((nowMs - m.startMs) / m.durationMs).coerceIn(0.0, 1.0)
                visualBeat = m.from + (m.to - m.from) * p
                if (p >= 1.0) {
                    visualBeat = m.to
                    motion = null
                }
            }
            is ClockGlide -> {
                if (backingBeat == null) {
                    onBackingStopped(nowMs, null)
                    return update(nowMs, null)
                }
                val denom = m.to - m.fromClock
                if (denom <= 1e-9) {
                    visualBeat = m.to
                    motion = null
                } else {
                    val p = ((backingBeat - m.fromClock) / denom).coerceIn(0.0, 1.0)
                    visualBeat = m.from + (m.to - m.from) * p
                    if (p >= 1.0) {
                        visualBeat = m.to
                        motion = null
                    }
                }
            }
        }
        return visualBeat
    }

    /** 伴奏中途停下:若正在按时钟滑,改为 200ms 按时间滑完剩余部分。 */
    fun onBackingStopped(nowMs: Long, backingBeat: Double?) {
        val m = motion as? ClockGlide ?: return
        val cur = if (backingBeat != null) {
            val denom = m.to - m.fromClock
            if (denom <= 1e-9) m.to
            else m.from + (m.to - m.from) * ((backingBeat - m.fromClock) / denom).coerceIn(0.0, 1.0)
        } else visualBeat
        visualBeat = min(max(cur, m.from), m.to)
        if (m.to - visualBeat <= 1e-9) {
            visualBeat = m.to
            motion = null
        } else {
            motion = TimeGlide(visualBeat, m.to, nowMs.toDouble(), BACKING_STOP_GLIDE_MS)
        }
    }

    /** 是否稳定:至少 3 个样本且最大/最小 ≤ 1.5 */
    fun isStable(): Boolean {
        if (samples.size < MIN_STABLE_SAMPLES) return false
        val mn = samples.minOrNull() ?: return false
        val mx = samples.maxOrNull() ?: return false
        if (mn <= 0.0) return false
        return mx / mn <= STABLE_MAX_RATIO
    }

    private fun recordSample(completedBeat: Double, nowMs: Long) {
        val prevMs = lastAdvanceMs
        if (prevMs != null) {
            val beatDiff = completedBeat - lastAdvanceBeat
            val elapsed = nowMs - prevMs
            if (beatDiff > 1e-9 && elapsed >= 0) {
                val sample = elapsed.toDouble() / beatDiff
                val avg = if (samples.isEmpty()) null else samples.average()
                if (avg != null && avg > 0.0 && sample > avg * 2.0) {
                    // 卡很久的一次:清空统计且不收录
                    samples.clear()
                } else {
                    samples.add(sample)
                    while (samples.size > MAX_SAMPLES) samples.removeAt(0)
                }
            }
        }
        lastAdvanceMs = nowMs
        lastAdvanceBeat = completedBeat
    }
}
