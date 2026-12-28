package com.musicsheet.tv.ui.practice.follow

import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.ui.practice.AbRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FollowLogicTest {

    private fun note(midi: Int, hand: Char, start: Double, end: Double = start + 1.0) =
        PlayableNote(midi, hand, start, end, Note(midi, DurationValue.QUARTER))

    // ── FollowSteps ─────────────────────────────────────────────

    @Test fun buildSteps_bothHandsMergedAtSameBeat() {
        val notes = listOf(
            note(60, 'R', 0.0), note(48, 'L', 0.0), note(62, 'R', 1.0),
        )
        val steps = buildFollowSteps(notes, 'B', null)
        assertEquals(2, steps.size)
        assertEquals(setOf(60, 48), steps[0].midis)
        assertEquals(setOf(62), steps[1].midis)
    }

    @Test fun buildSteps_handFilter() {
        val notes = listOf(note(60, 'R', 0.0), note(48, 'L', 0.0), note(62, 'R', 1.0))
        assertEquals(listOf(setOf(60), setOf(62)), buildFollowSteps(notes, 'R', null).map { it.midis })
        assertEquals(listOf(setOf(48)), buildFollowSteps(notes, 'L', null).map { it.midis })
    }

    @Test fun buildSteps_rangeHalfOpen() {
        val notes = listOf(
            note(60, 'R', 0.0), note(62, 'R', 4.0), note(64, 'R', 8.0),
        )
        val steps = buildFollowSteps(notes, 'B', AbRange(4.0, 8.0))
        assertEquals(listOf(4.0), steps.map { it.beat })
    }

    @Test fun buildSteps_emptyWhenNoNotesForHandOrRange() {
        val notes = listOf(note(60, 'R', 0.0))
        assertTrue(buildFollowSteps(notes, 'L', null).isEmpty())
        assertTrue(buildFollowSteps(notes, 'B', AbRange(4.0, 8.0)).isEmpty())
    }

    @Test fun buildSteps_groupsWithinTolerance() {
        val notes = listOf(note(60, 'R', 1.0), note(64, 'R', 1.0004), note(67, 'R', 1.0015))
        val steps = buildFollowSteps(notes, 'B', null)
        assertEquals(2, steps.size)
        assertEquals(setOf(60, 64), steps[0].midis)
        assertEquals(setOf(67), steps[1].midis)
    }

    // ── FollowJudge ─────────────────────────────────────────────

    private fun stepsOf(vararg chordSets: Set<Int>): List<FollowStep> =
        chordSets.mapIndexed { i, set ->
            FollowStep(i.toDouble(), set.map { note(it, 'R', i.toDouble()) })
        }

    @Test fun judge_chordInAnyOrderAndWrongDoesNotClearHit() {
        val j = FollowJudge(stepsOf(setOf(60, 64), setOf(72)))
        assertEquals(JudgeResult.Hit, j.onNoteOn(60, 0))
        assertEquals(JudgeResult.Wrong, j.onNoteOn(99, 10))
        assertEquals(setOf(60), j.hit)
        assertEquals(0, j.index)
        assertEquals(JudgeResult.Advanced(1), j.onNoteOn(64, 20))
        assertEquals(1, j.index)
        assertEquals(setOf(72), j.currentStep()!!.midis)
    }

    @Test fun judge_repeatHitIgnored_repeatWrongStaysWrong() {
        val j = FollowJudge(stepsOf(setOf(60, 64), setOf(72)))
        assertEquals(JudgeResult.Hit, j.onNoteOn(60, 0))
        assertEquals(JudgeResult.Ignored, j.onNoteOn(60, 5))
        assertEquals(JudgeResult.Wrong, j.onNoteOn(99, 10))
        assertEquals(JudgeResult.Ignored, j.onNoteOn(60, 15))
    }

    @Test fun judge_repeatedSameNoteNeedsSecondPress() {
        val j = FollowJudge(stepsOf(setOf(60, 64), setOf(72)))
        // 先用 value 测试同音连续两步
        val j2 = FollowJudge(stepsOf(setOf(60), setOf(60)))
        assertEquals(JudgeResult.Advanced(1), j2.onNoteOn(60, 0))
        assertEquals(1, j2.index)
        assertEquals(setOf<Int>(), j2.hit)
        assertEquals(JudgeResult.Advanced(1), j2.onNoteOn(60, 100))
        assertTrue(j2.finished)
    }

    @Test fun judge_earlyWithin500msCarriesIntoNextStep() {
        val j = FollowJudge(stepsOf(setOf(60), setOf(64, 67), setOf(72)))
        assertEquals(JudgeResult.Early, j.onNoteOn(64, 1000))
        assertEquals(JudgeResult.Advanced(1), j.onNoteOn(60, 1400))
        assertEquals(1, j.index)
        assertEquals(setOf(64), j.hit)
    }

    @Test fun judge_earlyExpiredAfter500msNeedsRepress() {
        val j = FollowJudge(stepsOf(setOf(60), setOf(64), setOf(72)))
        assertEquals(JudgeResult.Early, j.onNoteOn(64, 1000))
        assertEquals(JudgeResult.Advanced(1), j.onNoteOn(60, 1601))
        assertEquals(1, j.index)
        assertTrue(j.hit.isEmpty())
        assertTrue(!j.finished)
        assertEquals(JudgeResult.Advanced(1), j.onNoteOn(64, 1700))
    }

    @Test fun judge_earlyNoteCanCompleteNextStepImmediately() {
        val j = FollowJudge(stepsOf(setOf(60), setOf(64), setOf(72)))
        assertEquals(JudgeResult.Early, j.onNoteOn(64, 0))
        assertEquals(JudgeResult.Advanced(2), j.onNoteOn(60, 100))
        assertEquals(2, j.index)
        assertEquals(setOf(72), j.currentStep()!!.midis)
    }

    @Test fun judge_earlyChordNotesAllCarry() {
        val j = FollowJudge(stepsOf(setOf(60), setOf(64, 67), setOf(72)))
        assertEquals(JudgeResult.Early, j.onNoteOn(64, 0))
        assertEquals(JudgeResult.Early, j.onNoteOn(67, 50))
        assertEquals(JudgeResult.Advanced(2), j.onNoteOn(60, 100))
        assertEquals(2, j.index)
    }

    @Test fun judge_finishedIgnoredAndMoveToResets() {
        val j = FollowJudge(stepsOf(setOf(60)))
        assertEquals(JudgeResult.Advanced(1), j.onNoteOn(60, 0))
        assertTrue(j.finished)
        assertEquals(JudgeResult.Ignored, j.onNoteOn(60, 10))
        j.moveTo(0)
        assertFalse(j.finished)
        assertEquals(JudgeResult.Advanced(1), j.onNoteOn(60, 20))
    }

    @Test fun judge_emptyStepsIgnored() {
        val j = FollowJudge(emptyList())
        assertTrue(j.finished)
        assertEquals(JudgeResult.Ignored, j.onNoteOn(60, 0))
    }

    // ── FollowGlide ─────────────────────────────────────────────

    @Test fun glide_fast200msThenStop() {
        val g = FollowGlide()
        g.reset(0.0)
        g.beginAdvance(0.0, 1.0, nowMs = 0, backingActive = false, backingBeat = null)
        assertEquals(0.0, g.update(0, null), 1e-9)
        assertEquals(0.5, g.update(100, null), 1e-9)
        assertEquals(1.0, g.update(200, null), 1e-9)
        assertFalse(g.isGliding)
        assertEquals(1.0, g.update(400, null), 1e-9)
    }

    @Test fun glide_initialClockGlideClampsDuringCountIn() {
        val g = FollowGlide()
        g.reset(0.0)
        // 伴奏起始 S=0,第一步在 2.0;预备拍期间 clock<0 → 画面截断在 S
        g.startClockGlide(0.0, 2.0, 0.0)
        assertEquals(0.0, g.update(0, -2.0), 1e-9)
        assertEquals(0.0, g.update(100, -0.5), 1e-9)
        assertEquals(1.0, g.update(200, 1.0), 1e-9)
        assertEquals(2.0, g.update(300, 2.0), 1e-9)
        assertFalse(g.isGliding)
    }

    @Test fun glide_clockModeArrivesWhenBackingReachesTarget() {
        val g = FollowGlide()
        g.reset(4.0)
        // 伴奏在 4.0,当前步 4.0 刚完,下一步 5.0
        g.beginAdvance(4.0, 5.0, nowMs = 0, backingActive = true, backingBeat = 4.0)
        assertEquals(4.0, g.update(100, 4.0), 1e-9)
        assertEquals(4.5, g.update(200, 4.5), 1e-9)
        assertEquals(5.0, g.update(300, 5.0), 1e-9)
        assertFalse(g.isGliding)
    }

    @Test fun glide_clockAlreadyNearTargetUses80ms() {
        val g = FollowGlide()
        g.reset(4.3)
        // 完成步 4.0 与伴奏 4.47 相差 ≤0.5,但伴奏距目标 4.5 不足 0.05 → 80ms 时间滑
        g.beginAdvance(4.0, 4.5, nowMs = 0, backingActive = true, backingBeat = 4.47)
        assertEquals(4.3, g.update(0, 4.47), 1e-9)
        assertEquals(4.5, g.update(80, 4.47), 1e-9)
        assertFalse(g.isGliding)
    }

    @Test fun glide_stableSpeedUsesAverageDuration() {
        val g = FollowGlide()
        g.reset(0.0)
        // 每拍 1000ms,积累 3 个样本(4 次前进到 4.0)
        g.beginAdvance(0.0, 1.0, 0, false, null)
        g.snap(1.0)
        g.beginAdvance(1.0, 2.0, 1000, false, null)
        g.snap(2.0)
        g.beginAdvance(2.0, 3.0, 2000, false, null)
        g.snap(3.0)
        g.beginAdvance(3.0, 4.0, 3000, false, null)
        g.snap(4.0)
        assertTrue(g.isStable())
        // 下一步到 5.0,平均 1000ms/拍 × 1 拍 = 1000ms
        g.beginAdvance(4.0, 5.0, 4000, false, null)
        assertEquals(4.0, g.update(4000, null), 1e-9)
        assertEquals(4.5, g.update(4500, null), 1e-9)
        assertEquals(5.0, g.update(5000, null), 1e-9)
    }

    @Test fun glide_unstableSpeedUses200ms() {
        val g = FollowGlide()
        g.reset(0.0)
        val times = longArrayOf(0, 500, 2000, 2500) // 间隔 500/1500/500
        for (i in 0 until 3) {
            g.beginAdvance(i.toDouble(), (i + 1).toDouble(), times[i], false, null)
            g.snap((i + 1).toDouble())
        }
        g.beginAdvance(3.0, 4.0, times[3], false, null)
        assertFalse(g.isStable())
        assertEquals(3.0, g.update(times[3], null), 1e-9)
        assertEquals(3.5, g.update(times[3] + 100, null), 1e-9)
        assertEquals(4.0, g.update(times[3] + 200, null), 1e-9)
    }

    @Test fun glide_longPauseResetsStatsAndNotRecorded() {
        val g = FollowGlide()
        g.reset(0.0)
        g.beginAdvance(0.0, 1.0, 0, false, null); g.snap(1.0)
        g.beginAdvance(1.0, 2.0, 1000, false, null); g.snap(2.0)
        g.beginAdvance(2.0, 3.0, 2000, false, null); g.snap(3.0)
        g.beginAdvance(3.0, 4.0, 3000, false, null); g.snap(4.0)
        assertTrue(g.isStable())
        // 卡了很久(10000ms > 2 × 平均 1000)
        g.beginAdvance(4.0, 5.0, 12000, false, null)
        assertTrue("长停顿后统计应清空", g.speedSamples.isEmpty())
        assertFalse(g.isStable())
        // 清空后一次前进仍是 200ms 快滑
        g.snap(5.0)
        g.beginAdvance(5.0, 6.0, 12500, false, null)
        assertEquals(5.0, g.update(12500, null), 1e-9)
        assertEquals(6.0, g.update(12700, null), 1e-9)
    }

    @Test fun glide_retargetMidwayStartsFromCurrentVisualNoBacktrack() {
        val g = FollowGlide()
        g.reset(0.0)
        g.beginAdvance(0.0, 1.0, 0, false, null) // 200ms
        assertEquals(0.5, g.update(100, null), 1e-9)
        // 动画未完成就完成下一步,目标 2.0
        g.beginAdvance(1.0, 2.0, 100, false, null)
        // 从当前画面位置 0.5 直接滑向 2.0,不跳回 1.0、不倒退
        val v1 = g.update(100, null)
        assertTrue(v1 >= 0.5 - 1e-9)
        val v2 = g.update(200, null)
        assertTrue(v2 >= v1)
        assertEquals(2.0, g.update(1000, null), 1e-9)
    }

    @Test fun glide_backingStopsConvertsTo200msNotStuck() {
        val g = FollowGlide()
        g.reset(4.0)
        g.beginAdvance(4.0, 5.0, 0, true, 4.0)
        assertEquals(4.4, g.update(100, 4.4), 1e-9)
        // 伴奏停在 4.4
        g.onBackingStopped(100, 4.4)
        assertEquals(4.4, g.update(100, null), 1e-9)
        assertEquals(4.7, g.update(200, null), 1e-9)
        assertEquals(5.0, g.update(300, null), 1e-9)
        assertFalse(g.isGliding)
    }
}
