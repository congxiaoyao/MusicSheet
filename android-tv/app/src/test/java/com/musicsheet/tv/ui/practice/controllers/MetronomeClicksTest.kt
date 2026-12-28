package com.musicsheet.tv.ui.practice.controllers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetronomeClicksTest {

    // ── 响哪些拍 ────────────────────────────────────────────────

    @Test fun clicks_countInAlwaysAndAfterOnlyWhenMetroOn() {
        // S=1.0, C=2 → 预备拍 [-1, 1): 整数拍 -1,0
        assertTrue(MetronomeRules.shouldClick(-1, 1.0, 2.0, 8.0, false))
        assertTrue(MetronomeRules.shouldClick(0, 1.0, 2.0, 8.0, false))
        assertFalse(MetronomeRules.shouldClick(1, 1.0, 2.0, 8.0, false)) // S 之后节拍器关
        assertTrue(MetronomeRules.shouldClick(1, 1.0, 2.0, 8.0, true))
        assertFalse(MetronomeRules.shouldClick(8, 1.0, 2.0, 8.0, true)) // 终点不含
        assertFalse(MetronomeRules.shouldClick(-2, 1.0, 2.0, 8.0, true)) // 预备拍区间外
    }

    @Test fun clicks_nonIntegerStartBeat() {
        // S=1.5, C=1 → 预备拍 [0.5, 1.5): 只有整数拍 1;之后 2,3...
        assertFalse(MetronomeRules.shouldClick(0, 1.5, 1.0, 4.0, true))
        assertTrue(MetronomeRules.shouldClick(1, 1.5, 1.0, 4.0, false))
        assertTrue(MetronomeRules.shouldClick(2, 1.5, 1.0, 4.0, true))
        assertTrue(MetronomeRules.shouldClick(3, 1.5, 1.0, 4.0, true))
        assertFalse(MetronomeRules.shouldClick(4, 1.5, 1.0, 4.0, true))
    }

    @Test fun clicks_zeroCountInStartsRightAtS() {
        // C=0,S=2.0:预备拍为空,2.0 起按节拍器开关
        assertFalse(MetronomeRules.shouldClick(1, 2.0, 0.0, 8.0, true))
        assertFalse(MetronomeRules.shouldClick(2, 2.0, 0.0, 8.0, false))
        assertTrue(MetronomeRules.shouldClick(2, 2.0, 0.0, 8.0, true))
        assertTrue(MetronomeRules.shouldClick(3, 2.0, 0.0, 8.0, true))
    }

    @Test fun clicks_negativeStartBeatCountIn() {
        // S=0, C=2 → 预备拍 [-2, 0): 整数拍 -2,-1
        assertTrue(MetronomeRules.shouldClick(-2, 0.0, 2.0, 4.0, false))
        assertTrue(MetronomeRules.shouldClick(-1, 0.0, 2.0, 4.0, false))
        assertFalse(MetronomeRules.shouldClick(-3, 0.0, 2.0, 4.0, false))
    }

    @Test fun clicks_accentHandlesNegativeBeats() {
        assertTrue(MetronomeRules.isAccent(0, 4.0))
        assertTrue(MetronomeRules.isAccent(4, 4.0))
        assertTrue(MetronomeRules.isAccent(-4, 4.0))
        assertFalse(MetronomeRules.isAccent(-1, 4.0))
        assertFalse(MetronomeRules.isAccent(3, 4.0))
        assertTrue(MetronomeRules.isAccent(-3, 3.0))
    }

    // ── 滚动调度 ────────────────────────────────────────────────

    @Test fun scheduler_schedulesFutureWindowOnceEach() {
        val s = MetronomeClickScheduler()
        s.reset(startBeat = 0.0, countIn = 0.0, endBeat = 8.0, secPerBeat = 1.0, beatsPerBar = 4.0, metroOn = true)
        val scheduled = ArrayList<Triple<Double, Boolean, Int>>()
        // 立刻排一次:render 0..0.5 → 只含 beat0（render=0.06）
        s.schedule(0.0) { sec, acc, beat -> scheduled.add(Triple(sec, acc, beat)) }
        assertEquals(listOf(0), scheduled.map { it.third })
        assertTrue(scheduled[0].second)
        assertEquals(0.06, scheduled[0].first, 1e-9)
        // 下一帧同样窗口不应重复排 beat0
        s.schedule(0.1) { sec, acc, beat -> scheduled.add(Triple(sec, acc, beat)) }
        assertEquals(listOf(0), scheduled.map { it.third })
        // 推进到 0.45 → 窗口到 0.95,beat1 render=1.06 仍不排
        s.schedule(0.45) { sec, acc, beat -> scheduled.add(Triple(sec, acc, beat)) }
        assertEquals(listOf(0), scheduled.map { it.third })
        // 推进到 0.6 → 窗口到 1.1 → 排 beat1
        s.schedule(0.6) { sec, acc, beat -> scheduled.add(Triple(sec, acc, beat)) }
        assertEquals(listOf(0, 1), scheduled.map { it.third })
        assertFalse(scheduled[1].second)
    }

    @Test fun scheduler_respectsCountInAndMetroOff() {
        val s = MetronomeClickScheduler()
        // S=1,C=2 → 初始 next=-1,render: -1→0.06, 0→1.06, 1→2.06
        s.reset(startBeat = 1.0, countIn = 2.0, endBeat = 3.0, secPerBeat = 1.0, beatsPerBar = 4.0, metroOn = false)
        val beats = ArrayList<Int>()
        var now = 0.0
        while (now <= 3.0) {
            s.schedule(now) { _, _, beat -> beats.add(beat) }
            now += 0.5
        }
        // 预备拍 -1,0 必响;S 之后节拍器关,1,2 不响
        assertEquals(listOf(-1, 0), beats)
    }

    @Test fun scheduler_metroOnAfterS() {
        val s = MetronomeClickScheduler()
        s.reset(startBeat = 1.0, countIn = 2.0, endBeat = 4.0, secPerBeat = 1.0, beatsPerBar = 4.0, metroOn = true)
        val beats = ArrayList<Int>()
        var now = 0.0
        while (now <= 4.0) {
            s.schedule(now) { _, _, beat -> beats.add(beat) }
            now += 0.5
        }
        assertEquals(listOf(-1, 0, 1, 2, 3), beats)
    }

    @Test fun scheduler_resyncAfterSkipsCurrentInteger() {
        val s = MetronomeClickScheduler()
        s.reset(startBeat = 0.0, countIn = 0.0, endBeat = 8.0, secPerBeat = 1.0, beatsPerBar = 4.0, metroOn = true)
        s.resyncAfter(2.3)
        val out = ArrayList<Int>()
        s.schedule(0.0, lookaheadSec = 10.0) { _, _, beat -> out.add(beat) }
        assertEquals(listOf(3, 4, 5, 6, 7), out)
    }
}
