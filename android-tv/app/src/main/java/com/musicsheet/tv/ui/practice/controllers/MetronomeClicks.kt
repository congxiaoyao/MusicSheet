package com.musicsheet.tv.ui.practice.controllers

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * 节拍器「嗒」声的纯规则 + 滚动调度(Player 与 FollowSession 共用)。
 *
 * 拍位→渲染时间统一为:0.06 + (countIn + beat - startBeat) × secPerBeat,
 * 与 SynthEngine.noteOn 使用的「自本次 start() 起的渲染时间轴」一致。
 */
object MetronomeRules {
    const val START_OFFSET_SEC = 0.06
    const val LOOKAHEAD_SEC = 0.5
    const val EPS = 1e-6

    /** 某拍位对应的 synth 渲染时间(秒) */
    fun beatToRenderSec(beat: Double, startBeat: Double, countIn: Double, secPerBeat: Double): Double =
        START_OFFSET_SEC + (countIn + beat - startBeat) * secPerBeat

    /**
     * 这一整数拍要不要响:
     *  - 预备拍区间 [S - C, S) 必响;
     *  - [S, endBeat) 只在节拍器打开时响;
     *  - endBeat 为 null 表示无限走(仅节拍器时钟)。
     */
    fun shouldClick(
        intBeat: Int,
        startBeat: Double,
        countIn: Double,
        endBeat: Double?,
        metroOn: Boolean,
    ): Boolean {
        val b = intBeat.toDouble()
        val lo = startBeat - countIn
        if (b >= lo - EPS && b < startBeat - EPS) return true
        if (b >= startBeat - EPS) {
            if (endBeat != null && b >= endBeat - EPS) return false
            return metroOn
        }
        return false
    }

    /** 重音:拍位是 beatsPerBar 的整数倍(支持负数拍位) */
    fun isAccent(intBeat: Int, beatsPerBar: Double): Boolean {
        if (beatsPerBar <= 0.0) return false
        val q = intBeat.toDouble() / beatsPerBar
        return abs(q - Math.round(q)) <= 1e-6
    }
}

/**
 * 滚动调度器:每帧把未来 lookahead 秒内的整数拍交给回调,每拍只排一次。
 * 不依赖 Android,时间由调用方传入,便于单测。
 */
class MetronomeClickScheduler {
    private var startBeat = 0.0
    private var countIn = 0.0
    private var endBeat: Double? = null
    private var secPerBeat = 0.6
    private var beatsPerBar = 4.0
    private var metroOn = true
    private var nextIntBeat = 0

    /** 重置调度状态;立即排一次可避免第一拍来不及。 */
    fun reset(
        startBeat: Double,
        countIn: Double,
        endBeat: Double?,
        secPerBeat: Double,
        beatsPerBar: Double,
        metroOn: Boolean,
    ) {
        this.startBeat = startBeat
        this.countIn = countIn
        this.endBeat = endBeat
        this.secPerBeat = secPerBeat
        this.beatsPerBar = beatsPerBar
        this.metroOn = metroOn
        val lo = startBeat - countIn
        nextIntBeat = ceil(lo - MetronomeRules.EPS).toInt()
    }

    /** 中途开关节拍器(不影响 count-in 必响规则) */
    fun setMetroOn(on: Boolean) {
        metroOn = on
    }

    /** 从某一时钟拍位之后的下一个整数拍重新开始排(用于清空 pending click 后同步) */
    fun resyncAfter(currentClockBeat: Double) {
        nextIntBeat = floor(currentClockBeat + MetronomeRules.EPS).toInt() + 1
    }

    /**
     * 调度 renderTime ∈ [nowRenderSec, nowRenderSec + lookahead] 内尚未排过的整数拍。
     * @return 本次排入的整数拍列表(测试/调试用)
     */
    fun schedule(
        nowRenderSec: Double,
        lookaheadSec: Double = MetronomeRules.LOOKAHEAD_SEC,
        onSchedule: (startSec: Double, accent: Boolean, intBeat: Int) -> Unit,
    ): List<Int> {
        val out = ArrayList<Int>()
        val limit = nowRenderSec + lookaheadSec
        val parsedEnd = endBeat
        while (true) {
            if (parsedEnd != null && nextIntBeat >= ceil(parsedEnd - MetronomeRules.EPS).toInt()) break
            val renderSec = MetronomeRules.beatToRenderSec(
                nextIntBeat.toDouble(), startBeat, countIn, secPerBeat
            )
            if (renderSec > limit) break
            val b = nextIntBeat
            nextIntBeat++
            // 已经过去的拍不补排
            if (renderSec < nowRenderSec - 1e-3) continue
            if (MetronomeRules.shouldClick(b, startBeat, countIn, parsedEnd, metroOn)) {
                onSchedule(renderSec, MetronomeRules.isAccent(b, beatsPerBar), b)
                out.add(b)
            }
        }
        return out
    }
}
