package com.musicsheet.tv.ui.practice.follow

/** 一次按键的判定结果(只按 NoteOn 事件累积,不看当前按住集合) */
sealed interface JudgeResult {
    /** 当前步的某一个音按到了,本步还没集齐 */
    object Hit : JudgeResult
    /** 当前步集齐,前进了 completedSteps 步 */
    data class Advanced(val completedSteps: Int) : JudgeResult
    /** 不属于当前步但属于下一步,记为抢先音 */
    object Early : JudgeResult
    /** 按错(不在当前步/下一步) */
    object Wrong : JudgeResult
    /** 忽略:已弹完、重复按已按到的音等 */
    object Ignored : JudgeResult
}

/**
 * 跟弹判定器。
 * 判定只看「当前是第几步」,不看时间;抢先音在 500ms 内有效。
 */
class FollowJudge(private val steps: List<FollowStep>) {

    companion object {
        const val EARLY_WINDOW_MS = 500L
    }

    var index: Int = 0
        private set
    private val hitSet = mutableSetOf<Int>()
    val hit: Set<Int> get() = hitSet
    val finished: Boolean get() = steps.isEmpty() || index >= steps.size

    /** 当前步之后下一步的抢先音记录:midi -> 按下时刻(ms) */
    private val early = HashMap<Int, Long>()

    fun currentStep(): FollowStep? = steps.getOrNull(index)

    fun currentBeat(): Double = steps.getOrNull(index)?.beat ?: steps.lastOrNull()?.beat ?: 0.0

    fun onNoteOn(midi: Int, nowMs: Long): JudgeResult {
        if (steps.isEmpty() || index >= steps.size) return JudgeResult.Ignored
        val cur = steps[index]
        // 1. 属于当前步且未按到 → 记入 hit
        if (midi in cur.midis && midi !in hitSet) {
            hitSet.add(midi)
            if (cur.midis.all { it in hitSet }) {
                return advance(nowMs)
            }
            return JudgeResult.Hit
        }
        // 2. 属于下一步且还没有未过期的抢先记录 → 记下音和时间
        val next = steps.getOrNull(index + 1)
        if (next != null && midi in next.midis) {
            val prevTime = early[midi]
            if (prevTime == null || nowMs - prevTime > EARLY_WINDOW_MS) {
                early[midi] = nowMs
                return JudgeResult.Early
            }
            // 同音重复抢先按:不算错,也不刷新时间
            return JudgeResult.Ignored
        }
        // 3. 属于当前步但已按到 → 忽略
        if (midi in cur.midis && midi in hitSet) return JudgeResult.Ignored
        // 4. 其他 → 按错
        return JudgeResult.Wrong
    }

    /** 跳到指定步(seek / 回 A / 换手重建步列表时调用)。清空 hit 与抢先记录。 */
    fun moveTo(newIndex: Int) {
        index = newIndex.coerceIn(0, steps.size)
        hitSet.clear()
        early.clear()
    }

    /** 清空抢先记录(自动停伴奏时调用,已按对的 hit 保留) */
    fun clearEarly() {
        early.clear()
    }

    private fun advance(nowMs: Long): JudgeResult {
        var completed = 0
        index++
        completed++
        var curHit = mutableSetOf<Int>()
        val nextStep = steps.getOrNull(index)
        if (nextStep != null) {
            // 500ms 内的抢先音直接算作新一步已按到
            for ((m, t) in early) {
                if (nowMs - t <= EARLY_WINDOW_MS && m in nextStep.midis) curHit.add(m)
            }
            early.clear()
            if (nextStep.midis.all { it in curHit }) {
                // 新一步也被抢先音集齐,继续前进;后续步骤没有抢先记录
                index++
                completed++
                curHit = mutableSetOf()
            }
        } else {
            early.clear()
        }
        hitSet.clear()
        hitSet.addAll(curHit)
        return JudgeResult.Advanced(completed)
    }
}
