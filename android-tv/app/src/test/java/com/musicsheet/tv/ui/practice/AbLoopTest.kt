package com.musicsheet.tv.ui.practice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AbLoopTest {

    private val bpb = 4.0

    // ── selectionToRange(beat 换算) ──────────────────────────────

    @Test fun selectionToRange_singleMeasure() {
        // 第 2 小节(startMeasure=2,endMeasure=2):a=2*4=8, b=(2+1)*4=12
        val r = selectionToRange(AbSelection(2, 2), bpb)
        assertEquals(8.0, r.a, 1e-9)
        assertEquals(12.0, r.b, 1e-9)
    }

    @Test fun selectionToRange_multiMeasure() {
        // 第 1-3 小节:a=4, b=16
        val r = selectionToRange(AbSelection(1, 3), bpb)
        assertEquals(4.0, r.a, 1e-9)
        assertEquals(16.0, r.b, 1e-9)
    }

    @Test fun selectionToRange_startOfPiece() {
        val r = selectionToRange(AbSelection(0, 0), bpb)
        assertEquals(0.0, r.a, 1e-9)
        assertEquals(4.0, r.b, 1e-9)
    }

    // ── shouldTriggerAbLoop(触发判定) ───────────────────────────

    @Test fun shouldTrigger_atB() {
        val r = AbRange(4.0, 12.0)
        assertTrue(shouldTriggerAbLoop(12.0, r))
    }

    @Test fun shouldTrigger_justBeforeB() {
        val r = AbRange(4.0, 12.0)
        // 11.9 还没到 B(EPS=1e-6,11.9 < 12-1e-6)
        assertFalse(shouldTriggerAbLoop(11.9, r))
    }

    @Test fun shouldTrigger_pastB() {
        val r = AbRange(4.0, 12.0)
        assertTrue(shouldTriggerAbLoop(12.5, r))
    }

    @Test fun shouldTrigger_beforeA() {
        val r = AbRange(4.0, 12.0)
        assertFalse(shouldTriggerAbLoop(2.0, r))
    }

    // ── intervalDelayMs(间隔计时,用实际播放 BPM = baseBpm × speed) ────────

    @Test fun intervalDelay_zero() {
        assertEquals(0L, intervalDelayMs(0.0, 100.0))
    }

    @Test fun intervalDelay_basic() {
        // 2 拍, 实际 bpm=100: 2 × 60/100 × 1000 = 1200ms
        assertEquals(1200L, intervalDelayMs(2.0, 100.0))
    }

    @Test fun intervalDelay_usesEffectiveBpmWithSpeed() {
        // 调用方传 baseBpm × speed;speed=2x 且 baseBpm=100 → 实际 bpm=200
        // 4 拍: 4×60/200×1000=1200ms(而不是按 baseBpm 算的 2400ms)
        assertEquals(1200L, intervalDelayMs(4.0, 200.0))
    }

    @Test fun intervalDelay_halfBeat() {
        // 0.5 拍 baseBpm=100: 0.5×60/100×1000=300ms
        assertEquals(300L, intervalDelayMs(0.5, 100.0))
    }

    // ── normalizeSelection(穿越自动交换) ────────────────────────

    @Test fun normalize_alreadyOrdered() {
        val sel = AbSelection(2, 5)
        assertEquals(sel, normalizeSelection(sel))
    }

    @Test fun normalize_swapped() {
        val sel = AbSelection(5, 2)
        val norm = normalizeSelection(sel)
        assertEquals(2, norm.startMeasure)
        assertEquals(5, norm.endMeasure)
    }

    @Test fun normalize_singleMeasure() {
        val sel = AbSelection(3, 3)
        assertEquals(sel, normalizeSelection(sel))
    }

    // ── fullPieceSelection ──────────────────────────────────────

    @Test fun fullPieceSelection_basic() {
        val sel = fullPieceSelection(8)
        assertEquals(0, sel.startMeasure)
        assertEquals(7, sel.endMeasure)
    }

    @Test fun fullPieceSelection_singleMeasurePiece() {
        val sel = fullPieceSelection(1)
        assertEquals(0, sel.startMeasure)
        assertEquals(0, sel.endMeasure)
    }

    // ── AbState(状态组合) ───────────────────────────────────────

    @Test fun abState_default() {
        val s = AbState()
        assertFalse(s.on)
        assertEquals(null, s.selection)
        assertEquals(0.0, s.intervalBeats, 1e-9)
    }
}
