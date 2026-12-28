package com.musicsheet.tv.ui.practice.follow

import android.util.Log
import android.view.Choreographer
import com.musicsheet.tv.audio.SynthEngine
import com.musicsheet.tv.ui.practice.AbRange
import com.musicsheet.tv.ui.practice.controllers.MetronomeClickScheduler
import com.musicsheet.tv.ui.practice.controllers.MetronomeRules
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** 跟弹对界面展示的可见状态(不含逐帧拍位;视觉拍位走 beat flow,伴奏线走 backingBeat flow) */
data class FollowFrame(
    val stepIndex: Int = 0,
    val totalSteps: Int = 0,
    val stepBeat: Double = 0.0,
    /** 当前步还没按到的音(连续同音前进后的 150ms 隐藏期内已过滤重复音) */
    val targetNotes: List<PlayableNote> = emptyList(),
    /** 当前步已经按到的音(用于键盘绿色高亮映射) */
    val hitNotes: List<PlayableNote> = emptyList(),
    /** 当前步已经按到的原始 midi(瀑布绿色方块) */
    val hitMidis: Set<Int> = emptySet(),
    /** 淡色键:用户之前开始还没结束的长音 + 伴奏正在响的音 */
    val softNotes: List<PlayableNote> = emptyList(),
    /** 按错且仍按住的原始 midi(红键) */
    val wrongMidis: Set<Int> = emptySet(),
    /** 连续同音前进后 150ms 隐藏期内被隐藏的目标音 midi */
    val hiddenMidis: Set<Int> = emptySet(),
    /** 上一步与当前步共有的音(一直按住时不能显示绿色按对态) */
    val repeatMidis: Set<Int> = emptySet(),
    /** 连续同音隐藏期是否还在进行(调试/测试用) */
    val repeatHideActive: Boolean = false,
)

/**
 * 跟弹会话:组合判定(FollowJudge)、画面滑动(FollowGlide)、拍子时钟(伴奏/节拍器)。
 * 跟弹开启期间用 Choreographer 每帧更新;所有状态只在主线程读写。
 */
class FollowSession(private val synth: SynthEngine) {

    companion object {
        private const val TAG = "FollowSession"
        private const val REPEAT_HIDE_MS = 150L
        private const val TOL = 1e-3
    }

    // ── 回调(由 ViewModel 注入,主线程) ──────────────────────────
    var onBeat: ((Double) -> Unit)? = null
    var onBackingBeat: ((Double?) -> Unit)? = null
    var onFrame: ((FollowFrame) -> Unit)? = null
    var onClockRunningChanged: ((Boolean) -> Unit)? = null
    var onNotice: ((String) -> Unit)? = null
    var onPulse: (() -> Unit)? = null

    // ── 配置(由 ViewModel 在重建/换速/换手/AB 变化时写入) ────────
    private var steps: List<FollowStep> = emptyList()
    private var allNotes: List<PlayableNote> = emptyList()
    private var backingNotes: List<PlayableNote> = emptyList()
    private var userHandFilter: Char = 'B'
    private var beatsPerBar: Double = 4.0
    private var totalBeats: Double = 0.0
    private var countInBeats: Double = 0.0
    private var abRange: AbRange? = null
    private var spb: Double = 0.6
    private var metroOn: Boolean = false

    private var judge = FollowJudge(emptyList())
    private val glide = FollowGlide()
    private val clickScheduler = MetronomeClickScheduler()

    /** 用户刚被放到某个小节开头且还没弹过任何一步时,伴奏从这个小节开头起步(避免跳过另一只手前奏) */
    private var anchorBeat: Double? = null

    private val wrongSet = HashSet<Int>()
    private var hideMidis: Set<Int> = emptySet()
    private var hideUntilMs: Long = 0L
    private var repeatMidis: Set<Int> = emptySet()

    private enum class EndPhase { NONE, WAIT_END }
    private var endPhase = EndPhase.NONE

    // ── 拍子时钟 ────────────────────────────────────────────────
    var clockRunning: Boolean = false
        private set
    private var backingRunning: Boolean = false
    var backingReachedEnd: Boolean = false
        private set
    private var backingStartBeat: Double = 0.0   // S
    private var backingCountIn: Double = 0.0     // C
    private var backingEndBeat: Double = 0.0
    private var clockSpb: Double = 0.6
    private var metroStartBeat: Double = 0.0
    private var lastPulseIntBeat: Int? = null

    private var active: Boolean = false
    private var loopRunning: Boolean = false
    private val frameGen = AtomicLong(0)

    // ── 配置 ────────────────────────────────────────────────────

    fun configure(
        steps: List<FollowStep>,
        allNotes: List<PlayableNote>,
        backingNotes: List<PlayableNote>,
        userHandFilter: Char,
        beatsPerBar: Double,
        totalBeats: Double,
        countInBeats: Double,
        abRange: AbRange?,
        spb: Double,
        metroOn: Boolean,
    ) {
        this.steps = steps
        this.allNotes = allNotes
        this.backingNotes = backingNotes
        this.userHandFilter = userHandFilter
        this.beatsPerBar = beatsPerBar
        this.totalBeats = totalBeats
        this.countInBeats = countInBeats
        this.abRange = abRange
        this.spb = spb
        this.clockSpb = spb
        this.metroOn = metroOn
        this.judge = FollowJudge(steps)
        hideMidis = emptySet()
        hideUntilMs = 0L
        repeatMidis = emptySet()
        endPhase = EndPhase.NONE
    }

    fun hasAnchor(): Boolean = anchorBeat != null

    /** AB 面板「间隔」变更:下次点播放重新走预备拍时使用新的拍数 */
    fun setCountInBeats(beats: Double) {
        countInBeats = beats.coerceAtLeast(0.0)
    }

    fun start(targetBeat: Double, anchorBoundary: Boolean, nowMs: Long = nowMs()) {
        active = true
        startLoop()
        positionAt(targetBeat, anchorBoundary, keepAnchor = false, nowMs = nowMs)
    }

    /** 退出跟弹:停帧循环 + 停拍子时钟(由 ViewModel 再同步 Player) */
    fun exit(nowMs: Long = nowMs()) {
        stopLoop()
        if (clockRunning) stopClockInternal(nowMs)
        active = false
        wrongSet.clear()
        hideMidis = emptySet()
        hideUntilMs = 0L
        repeatMidis = emptySet()
        anchorBeat = null
        onBackingBeat?.invoke(null)
    }

    /**
     * 定位到 targetBeat 及之后的第一步(无则停在已弹完),落位并清空速度统计/抢先记录。
     * @param keepAnchor 换手重建步列表时保留原来的小节开头锚点
     */
    fun positionAt(
        targetBeat: Double,
        anchorBoundary: Boolean,
        keepAnchor: Boolean = false,
        nowMs: Long = nowMs(),
    ) {
        val idx = steps.indexOfFirst { it.beat >= targetBeat - TOL }.let { if (it < 0) steps.size else it }
        judge.moveTo(idx)
        if (anchorBoundary) anchorBeat = targetBeat
        else if (!keepAnchor) anchorBeat = null
        hideMidis = emptySet()
        hideUntilMs = 0L
        repeatMidis = emptySet()
        endPhase = EndPhase.NONE
        val visual = if (idx < steps.size) steps[idx].beat else targetBeat
        glide.reset(visual)
        publishAll(nowMs)
    }

    /** seek(遥控器移动播放头):停伴奏 + 定位 */
    fun seekTo(targetBeat: Double, anchorBoundary: Boolean, nowMs: Long = nowMs()) {
        if (clockRunning) stopClockInternal(nowMs)
        positionAt(targetBeat, anchorBoundary, keepAnchor = false, nowMs = nowMs)
    }

    fun isFinished(): Boolean = judge.finished

    fun currentStepBeat(): Double {
        val cur = judge.currentStep()
        if (cur != null) return cur.beat
        return steps.lastOrNull()?.beat ?: glide.visualBeat
    }

    // ── 拍子时钟控制 ────────────────────────────────────────────

    /** 启动单手伴奏时钟(S=用户当前待按步拍位;锚点小节开头优先),不数拍时为 C */
    fun startBacking(nowMs: Long = nowMs()): Boolean {
        val pending = judge.currentStep() ?: return false
        val s = anchorBeat ?: pending.beat
        val end = abRange?.b ?: totalBeats
        val spbNow = spb
        launchBackingClock(s, countInBeats, end, spbNow)
        // 画面:从 S 出发;若第一步在 S 之后,按时钟滑向第一步(预备拍期间截断在 S)
        val firstPending = judge.currentStep()?.beat
        glide.snap(s)
        if (firstPending != null && firstPending > s + TOL) {
            glide.startClockGlide(s, firstPending, s)
        }
        onClockRunningChanged?.invoke(true)
        Log.i(TAG, "时钟启动(伴奏) S=$s C=$countInBeats end=$end spb=$spbNow " +
            "step=${judge.index + 1}/${steps.size} beat=${pending.beat} 待按=${pending.midis}")
        publishAll(nowMs)
        return true
    }

    /** 启动只有节拍器的拍子时钟(从 0 开始无限走,无预备拍) */
    fun startMetroOnly(nowMs: Long = nowMs()): Boolean {
        if (steps.isEmpty()) return false
        val spbNow = spb
        launchMetroClock(0.0, spbNow)
        onClockRunningChanged?.invoke(true)
        val cur = judge.currentStep()
        Log.i(TAG, "时钟启动(仅节拍器) step=${judge.index + 1}/${steps.size} " +
            "beat=${cur?.beat ?: 0.0} 待按=${cur?.midis ?: emptySet()}")
        publishAll(nowMs)
        return true
    }

    /** 暂停/停止拍子时钟(伴奏和节拍器一起停;用户仍可继续按键) */
    fun stopClock(nowMs: Long = nowMs()) {
        if (!clockRunning) {
            onBackingBeat?.invoke(null)
            return
        }
        stopClockInternal(nowMs)
        publishAll(nowMs)
    }

    /** 开关节拍器(与 Player 同步;只有节拍器在走时关掉它也停时钟) */
    fun setMetroOn(on: Boolean, nowMs: Long = nowMs()) {
        metroOn = on
        if (!clockRunning) return
        if (backingRunning) {
            clickScheduler.setMetroOn(on)
            synth.clearClicks()
            resyncClicks()
            publishAll(nowMs)
        } else if (!on) {
            stopClockInternal(nowMs)
            val cur = judge.currentStep()
            Log.i(TAG, "时钟停止(关闭节拍器) step=${judge.index + 1}/${steps.size} " +
                "beat=${cur?.beat ?: glide.visualBeat} 待按=${cur?.midis ?: emptySet()}")
            publishAll(nowMs)
        }
    }

    /** 变速:时钟在走时按新速度继续;还在预备拍里就重新数预备拍 */
    fun updateTiming(newSpb: Double, nowMs: Long = nowMs()) {
        if (newSpb <= 0.0) return
        if (!clockRunning) {
            spb = newSpb
            clockSpb = newSpb
            return
        }
        spb = newSpb
        if (backingRunning) {
            if (backingReachedEnd) {
                clockSpb = newSpb
                publishAll(nowMs)
                return
            }
            val cb = currentBackingBeat()
            val inCountIn = cb < backingStartBeat - 1e-9
            val cur = judge.currentStep()
            if (inCountIn) {
                val s = backingStartBeat
                val c = backingCountIn
                val end = backingEndBeat
                launchBackingClock(s, c, end, newSpb)
                glide.snap(s)
                if (cur != null && cur.beat > s + TOL) glide.startClockGlide(s, cur.beat, s)
                Log.i(TAG, "变速重数预备拍 S=$s C=$c spb=$newSpb step=${judge.index + 1}/${steps.size} " +
                    "beat=${cur?.beat ?: s} 待按=${cur?.midis ?: emptySet()}")
            } else {
                // 先把按时钟的滑动转成时间滑动,避免新时钟起点略低导致画面倒退
                glide.onBackingStopped(nowMs, cb)
                val end = backingEndBeat
                val s = cb.coerceAtMost((end - 1e-4).coerceAtLeast(0.0))
                launchBackingClock(s, 0.0, end, newSpb)
                Log.i(TAG, "变速继续伴奏 S=$s spb=$newSpb step=${judge.index + 1}/${steps.size} " +
                    "beat=${cur?.beat ?: s} 待按=${cur?.midis ?: emptySet()}")
            }
        } else {
            val cb = max(0.0, currentMetroBeat())
            launchMetroClock(cb, newSpb)
            val cur = judge.currentStep()
            Log.i(TAG, "变速继续节拍器 clock=$cb spb=$newSpb step=${judge.index + 1}/${steps.size} " +
                "beat=${cur?.beat ?: 0.0} 待按=${cur?.midis ?: emptySet()}")
        }
        publishAll(nowMs)
    }

    // ── 按键输入 ────────────────────────────────────────────────

    /**
     * MIDI NoteOn 入口。返回判定结果;预备拍前半段不判定返回 null(仍只高亮)。
     */
    fun onNoteOn(midi: Int, nowMs: Long = nowMs()): JudgeResult? {
        if (!active) return null
        // 伴奏到终点检测(可能在两帧之间刚好到)
        if (clockRunning && backingRunning && !backingReachedEnd) {
            currentBackingBeat()
        }
        // 曲末/AB 末尾的等待期:允许立即回到起点再判定,不吞下一次按键
        if (endPhase == EndPhase.WAIT_END) {
            val range = abRange
            if (range != null) {
                if (clockRunning && backingRunning) {
                    if (!backingReachedEnd) {
                        return JudgeResult.Ignored
                    }
                    triggerAbLoopRestart(backingWasRunning = true, nowMs = nowMs)
                } else {
                    resetForStart(range.a, nowMs)
                }
            } else {
                resetForStart(0.0, nowMs)
            }
        }
        // 预备拍:最后半拍内才正常判定
        if (!judgingAllowed()) {
            publishAll(nowMs)
            return null
        }
        val cur = judge.currentStep() ?: return JudgeResult.Ignored
        val prevBeat = cur.beat
        val result = judge.onNoteOn(midi, nowMs)
        when (result) {
            JudgeResult.Wrong -> {
                wrongSet.add(midi)
                Log.i(TAG, "按错 midi=$midi step=${judge.index + 1}/${steps.size} beat=${cur.beat} 待按=${cur.midis}")
                publishAll(nowMs)
            }
            JudgeResult.Early -> {
                val next = steps.getOrNull(judge.index + 1)
                Log.i(TAG, "抢先 midi=$midi → 下一步 beat=${next?.beat} 待按=${next?.midis} " +
                    "step=${judge.index + 1}/${steps.size} beat=${cur.beat}")
                publishAll(nowMs)
            }
            JudgeResult.Hit -> publishAll(nowMs)
            JudgeResult.Ignored -> publishAll(nowMs)
            is JudgeResult.Advanced -> {
                handleAdvanced(prevBeat, result.completedSteps, nowMs)
                val ns = judge.currentStep()
                val logBeat = ns?.beat ?: (abRange?.b ?: totalBeats)
                Log.i(TAG, "前进${result.completedSteps}步 → step=${judge.index + 1}/${steps.size} " +
                    "beat=$logBeat 待按=${ns?.midis ?: emptySet()}")
                publishAll(nowMs)
            }
        }
        return result
    }

    fun onNoteOff(midi: Int, nowMs: Long = nowMs()) {
        if (wrongSet.remove(midi)) {
            if (active) publishAll(nowMs)
        }
    }

    /** 拔琴/断开时清空红色等临时状态 */
    fun clearTransient(nowMs: Long = nowMs()) {
        wrongSet.clear()
        if (active) publishAll(nowMs)
    }

    // ── 判定推进与结尾处理 ──────────────────────────────────────

    private fun handleAdvanced(prevBeat: Double, completedSteps: Int, nowMs: Long) {
        anchorBeat = null
        val newStep = judge.currentStep()
        val newIdx = judge.index
        // 连续同音:前进后 150ms 内不显示上一步也有的目标键
        val lastCompleted = steps.getOrNull(newIdx - 1)
        if (newStep != null && lastCompleted != null) {
            val common = lastCompleted.midis.intersect(newStep.midis)
            if (common.isNotEmpty()) {
                hideMidis = common
                hideUntilMs = nowMs + REPEAT_HIDE_MS
                repeatMidis = common
            } else {
                hideMidis = emptySet()
                hideUntilMs = 0L
                repeatMidis = emptySet()
            }
        } else {
            hideMidis = emptySet()
            hideUntilMs = 0L
            repeatMidis = emptySet()
        }

        // 用户超前超过一小节 → 伴奏自动停
        if (clockRunning && backingRunning) {
            val bb = currentBackingBeat()
            if (prevBeat - bb > beatsPerBar + 1e-6) {
                val cur = judge.currentStep()
                Log.i(TAG, "用户超前超过一小节: prevBeat=$prevBeat backing=$bb " +
                    "step=${judge.index + 1}/${steps.size} beat=${cur?.beat} 待按=${cur?.midis}")
                autoStopBacking(nowMs)
            }
        }

        val endpoint = abRange?.b ?: totalBeats
        if (newStep == null) {
            handleFinalStepCompleted(prevBeat, endpoint, nowMs)
            return
        }
        val activeBacking = clockRunning && backingRunning
        val bb = if (activeBacking) currentBackingBeat() else null
        glide.beginAdvance(prevBeat, newStep.beat, nowMs, activeBacking, bb)
    }

    private fun handleFinalStepCompleted(prevBeat: Double, endpoint: Double, nowMs: Long) {
        endPhase = EndPhase.WAIT_END
        hideMidis = emptySet()
        hideUntilMs = 0L
        repeatMidis = emptySet()
        if (abRange == null) {
            // 曲末:拍子时钟停下,画面先滑向终点再回起点
            if (clockRunning) stopClockInternal(nowMs)
            glide.beginAdvance(prevBeat, endpoint, nowMs, false, null)
        } else if (clockRunning && backingRunning) {
            // AB + 伴奏:等用户弹完且伴奏到 B 点,再一起回 A
            val bb = currentBackingBeat()
            glide.beginAdvance(prevBeat, endpoint, nowMs, true, bb)
        } else {
            // AB + 伴奏没在走:拍子时钟(仅节拍器)不中断;用户弹完就准备回 A
            glide.beginAdvance(prevBeat, endpoint, nowMs, false, null)
        }
    }

    private fun autoStopBacking(nowMs: Long) {
        // 自动停伴奏时清空抢先记录
        judge.clearEarly()
        stopClockInternal(nowMs)
        val cur = judge.currentStep()
        Log.i(TAG, "伴奏自动停止 step=${judge.index + 1}/${steps.size} beat=${cur?.beat} 待按=${cur?.midis}")
        onNotice?.invoke("伴奏已停，按播放重新进入")
    }

    private fun triggerAbLoopRestart(backingWasRunning: Boolean, nowMs: Long) {
        val range = abRange ?: return
        if (steps.isEmpty()) {
            // 空步列表:不循环、不启动伴奏,避免 已弹完 → 回 A → 又已弹完 死循环
            endPhase = EndPhase.NONE
            if (clockRunning) stopClockInternal(nowMs)
            onNotice?.invoke("这一段没有要弹的音")
            Log.i(TAG, "AB 循环中止:空步列表 step=0/0 beat=${range.a} 待按=[]")
            return
        }
        endPhase = EndPhase.NONE
        judge.moveTo(0)
        hideMidis = emptySet()
        hideUntilMs = 0L
        repeatMidis = emptySet()
        glide.clearStats()
        val firstBeat = judge.currentStep()?.beat ?: range.a
        if (backingWasRunning && clockRunning) {
            // 走完预备拍重新开始
            anchorBeat = range.a
            launchBackingClock(range.a, countInBeats, range.b, spb)
            glide.snap(range.a)
            if (firstBeat > range.a + TOL) glide.startClockGlide(range.a, firstBeat, range.a)
        } else {
            // 伴奏没在走:用户弹完就回 A;只有节拍器在走时不中断
            anchorBeat = range.a
            glide.snap(firstBeat)
        }
        Log.i(TAG, "AB 循环回 A=${range.a} B=${range.b} backing=$backingWasRunning " +
            "step=1/${steps.size} beat=$firstBeat 待按=${judge.currentStep()?.midis ?: emptySet()}")
    }

    /** 回到起点(A 或 0)并准备好下一次判定,不碰正在走的仅节拍器时钟 */
    private fun resetForStart(startBeat: Double, nowMs: Long) {
        endPhase = EndPhase.NONE
        judge.moveTo(0)
        hideMidis = emptySet()
        hideUntilMs = 0L
        repeatMidis = emptySet()
        glide.clearStats()
        anchorBeat = startBeat
        val firstBeat = judge.currentStep()?.beat ?: startBeat
        glide.snap(firstBeat)
    }

    private fun resetAfterPieceEnd(nowMs: Long) {
        resetForStart(0.0, nowMs)
        Log.i(TAG, "曲末回到开头 step=1/${steps.size} beat=${judge.currentStep()?.beat ?: 0.0} " +
            "待按=${judge.currentStep()?.midis ?: emptySet()}")
    }

    // ── 时钟底层实现 ────────────────────────────────────────────

    private fun launchBackingClock(s: Double, c: Double, end: Double, secPerBeat: Double) {
        backingStartBeat = s
        backingCountIn = c
        backingEndBeat = end
        backingReachedEnd = false
        clockSpb = secPerBeat
        spb = secPerBeat
        clockRunning = true
        backingRunning = true
        lastPulseIntBeat = null
        synth.stop()
        synth.start()
        // 只调度起始拍位在 [S, 终点) 的伴奏音
        for (n in backingNotes) {
            if (n.startBeat < s - TOL || n.startBeat >= end - TOL) continue
            val audibleEnd = min(n.endBeat, end)
            val durBeats = audibleEnd - n.startBeat
            if (durBeats > 1e-3) {
                val startSec = MetronomeRules.beatToRenderSec(n.startBeat, s, c, secPerBeat)
                synth.noteOn(n.midi, startSec, durBeats * secPerBeat)
            }
        }
        clickScheduler.reset(
            startBeat = s,
            countIn = c,
            endBeat = end,
            secPerBeat = secPerBeat,
            beatsPerBar = beatsPerBar,
            metroOn = metroOn,
        )
        // 立刻排一次,否则第一拍可能来不及
        scheduleClicks(synth.renderTimeSec())
    }

    private fun launchMetroClock(startClockBeat: Double, secPerBeat: Double) {
        metroStartBeat = startClockBeat
        clockSpb = secPerBeat
        spb = secPerBeat
        backingRunning = false
        backingReachedEnd = false
        clockRunning = true
        lastPulseIntBeat = null
        synth.stop()
        synth.start()
        clickScheduler.reset(
            startBeat = startClockBeat,
            countIn = 0.0,
            endBeat = null,
            secPerBeat = secPerBeat,
            beatsPerBar = beatsPerBar,
            metroOn = true,
        )
        scheduleClicks(synth.renderTimeSec())
    }

    private fun stopClockInternal(nowMs: Long) {
        if (!clockRunning) return
        val wasBacking = backingRunning
        val cb = if (wasBacking) currentBackingBeat() else currentMetroBeat()
        clockRunning = false
        backingRunning = false
        synth.stop()
        lastPulseIntBeat = null
        if (wasBacking) {
            // 伴奏中途停下:按时钟的滑动改为 200ms 时间滑完剩余部分
            glide.onBackingStopped(nowMs, cb)
        }
        backingReachedEnd = false
        val cur = judge.currentStep()
        Log.i(TAG, "时钟停止 step=${judge.index + 1}/${steps.size} " +
            "beat=${cur?.beat ?: glide.visualBeat} 待按=${cur?.midis ?: emptySet()}")
        onBackingBeat?.invoke(null)
        onClockRunningChanged?.invoke(false)
    }

    private fun currentBackingBeat(): Double {
        if (backingReachedEnd) return backingEndBeat
        val raw = backingStartBeat + (synth.audibleTimeSec() - MetronomeRules.START_OFFSET_SEC) / clockSpb - backingCountIn
        if (raw >= backingEndBeat - 1e-9) {
            backingReachedEnd = true
            return backingEndBeat
        }
        return raw
    }

    private fun currentMetroBeat(): Double =
        metroStartBeat + (synth.audibleTimeSec() - MetronomeRules.START_OFFSET_SEC) / clockSpb

    private fun scheduleClicks(nowRenderSec: Double) {
        if (!clockRunning) return
        clickScheduler.schedule(nowRenderSec) { startSec, accent, _ ->
            synth.clickOn(startSec, accent)
        }
    }

    private fun resyncClicks() {
        val cb = if (backingRunning) currentBackingBeat() else currentMetroBeat()
        clickScheduler.resyncAfter(cb)
        scheduleClicks(synth.renderTimeSec())
    }

    private fun judgingAllowed(): Boolean {
        if (steps.isEmpty()) return false
        if (clockRunning && backingRunning && !backingReachedEnd) {
            val cb = currentBackingBeat()
            if (cb < backingStartBeat - 0.5 - 1e-9) return false
        }
        return true
    }

    // ── 帧循环 ──────────────────────────────────────────────────

    private fun startLoop() {
        if (loopRunning) return
        loopRunning = true
        val gen = frameGen.incrementAndGet()
        postFrame(gen)
    }

    private fun stopLoop() {
        loopRunning = false
        frameGen.incrementAndGet()
    }

    private fun postFrame(gen: Long) {
        Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!loopRunning || gen != frameGen.get()) return
                tick(frameTimeNanos / 1_000_000L)
                if (!loopRunning || gen != frameGen.get()) return
                postFrame(gen)
            }
        })
    }

    private fun tick(nowMs: Long) {
        if (!active) return
        if (clockRunning) {
            if (backingRunning) {
                // 检测伴奏到终点(截断在终点等待用户)
                currentBackingBeat()
            }
            scheduleClicks(synth.renderTimeSec())
            detectPulse()
            // 落后超过一小节 → 自动停伴奏
            if (backingRunning && endPhase == EndPhase.NONE) {
                val step = judge.currentStep()
                if (step != null && clockRunning) {
                    val cb = currentBackingBeat()
                    if (cb - step.beat > beatsPerBar + 1e-6) {
                        Log.i(TAG, "用户落后超过一小节: backing=$cb step=${judge.index + 1}/${steps.size} " +
                            "beat=${step.beat} 待按=${step.midis}")
                        autoStopBacking(nowMs)
                    }
                }
            }
        }
        val clockForGlide = if (clockRunning && backingRunning) currentBackingBeat() else null
        glide.update(nowMs, clockForGlide)

        if (endPhase == EndPhase.WAIT_END) {
            val range = abRange
            if (range == null) {
                if (!glide.isGliding) resetAfterPieceEnd(nowMs)
            } else if (clockRunning && backingRunning) {
                val cb = currentBackingBeat()
                if (backingReachedEnd || cb >= range.b - 1e-9) {
                    backingReachedEnd = true
                    triggerAbLoopRestart(backingWasRunning = true, nowMs = nowMs)
                }
            } else {
                if (!glide.isGliding) triggerAbLoopRestart(backingWasRunning = false, nowMs = nowMs)
            }
        }
        publishAll(nowMs)
    }

    private fun detectPulse() {
        val cb = if (backingRunning) currentBackingBeat() else currentMetroBeat()
        val floored = floor(cb + 1e-9).toInt()
        val last = lastPulseIntBeat
        if (last == null) {
            lastPulseIntBeat = floored
            return
        }
        if (floored != last) {
            lastPulseIntBeat = floored
            val click = if (backingRunning) {
                MetronomeRules.shouldClick(floored, backingStartBeat, backingCountIn, backingEndBeat, metroOn)
            } else {
                MetronomeRules.shouldClick(floored, metroStartBeat, 0.0, null, true)
            }
            if (click) onPulse?.invoke()
        }
    }

    // ── 状态发布 ────────────────────────────────────────────────

    private fun publishAll(nowMs: Long) {
        if (!active) return
        onBeat?.invoke(glide.visualBeat)
        emitFrame(nowMs)
        onBackingBeat?.invoke(backingLineBeat())
    }

    private fun emitFrame(nowMs: Long) {
        onFrame?.invoke(buildFrame(nowMs))
    }

    private fun backingLineBeat(): Double? {
        if (!clockRunning || !backingRunning) return null
        val cb = currentBackingBeat()
        // 预备拍期间不画伴奏线
        if (cb < backingStartBeat - 1e-9) return null
        return cb
    }

    private fun buildFrame(nowMs: Long): FollowFrame {
        val step = steps.getOrNull(judge.index)
        val hideActive = step != null && nowMs < hideUntilMs && hideMidis.isNotEmpty()
        val targets = if (step == null) emptyList() else step.notes.filter { n ->
            n.midi !in judge.hit && !(hideActive && n.midi in hideMidis)
        }
        val hitNotes = if (step == null) emptyList() else step.notes.filter { it.midi in judge.hit }
        val curBeat = step?.beat ?: glide.visualBeat
        val soft = ArrayList<PlayableNote>()
        // 用户手(或双手)里起始早于当前步、结束晚于当前步的长音
        for (n in allNotes) {
            if (userHandFilter != 'B' && n.hand != userHandFilter) continue
            if (n.startBeat < curBeat - TOL && n.endBeat > curBeat + TOL) soft.add(n)
        }
        // 伴奏正在响的琴键
        if (clockRunning && backingRunning) {
            val cb = currentBackingBeat()
            if (cb >= backingStartBeat - TOL) {
                for (n in backingNotes) {
                    val audibleEnd = min(n.endBeat, backingEndBeat)
                    if (n.startBeat <= cb + 1e-6 && cb < audibleEnd - 1e-6) soft.add(n)
                }
            }
        }
        return FollowFrame(
            stepIndex = judge.index,
            totalSteps = steps.size,
            stepBeat = step?.beat ?: curBeat,
            targetNotes = targets,
            hitNotes = hitNotes,
            hitMidis = judge.hit.toSet(),
            softNotes = soft,
            wrongMidis = wrongSet.toSet(),
            hiddenMidis = if (hideActive) hideMidis else emptySet(),
            repeatMidis = repeatMidis,
            repeatHideActive = hideActive,
        )
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000L
}
