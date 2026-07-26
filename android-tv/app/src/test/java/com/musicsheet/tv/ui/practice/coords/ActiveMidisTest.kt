package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveMidisTest {

    private fun q(midi: Int?) = Note(midi, DurationValue.QUARTER)
    private fun e(midi: Int?) = Note(midi, DurationValue.EIGHTH)

    // ── noteIndexAtBeat(命中区间) ────────────────────────────────

    @Test fun noteIndexAtBeat_inRange() {
        // 4 个四分音符:starts=[0,1,2,3]
        val notes = List(4) { q(60 + it) }
        val starts = listOf(0.0, 1.0, 2.0, 3.0)
        assertEquals(0, noteIndexAtBeat(0.0, starts, notes))
        assertEquals(0, noteIndexAtBeat(0.5, starts, notes))
        assertEquals(1, noteIndexAtBeat(1.0, starts, notes))
        assertEquals(2, noteIndexAtBeat(2.9, starts, notes))
    }

    @Test fun noteIndexAtBeat_gap() {
        // 2 个四分(0-1),间隙(1-2),1 个四分(2-3)
        val notes = listOf(q(60), q(64))
        val starts = listOf(0.0, 2.0)
        // beat 1.5 在间隙,无音
        assertEquals(-1, noteIndexAtBeat(1.5, starts, notes))
        assertEquals(0, noteIndexAtBeat(0.5, starts, notes))
        assertEquals(1, noteIndexAtBeat(2.5, starts, notes))
    }

    @Test fun noteIndexAtBeat_empty() {
        assertEquals(-1, noteIndexAtBeat(0.0, emptyList(), emptyList()))
    }

    // ── collectChordMidis(和弦扩展) ─────────────────────────────

    @Test fun collectChordMidis_singleNote() {
        val notes = listOf(q(60), q(62), q(64))
        assertEquals(listOf(60), collectChordMidis(notes, 0))
    }

    @Test fun collectChordMidis_chord() {
        val notes = listOf(
            q(60).let { it.copy(chordId = "c1") },
            q(64).let { it.copy(chordId = "c1") },
            q(67).let { it.copy(chordId = "c1") },
            q(72),
        )
        val midis = collectChordMidis(notes, 0)
        assertEquals(setOf(60, 64, 67), midis.toSet())
    }

    @Test fun collectChordMidis_restReturnsEmpty() {
        val notes = listOf(q(null))  // 休止
        assertTrue(collectChordMidis(notes, 0).isEmpty())
    }

    // ── computeActiveMidis(手过滤 + 共享区间) ───────────────────

    @Test fun computeActiveMidis_both() {
        val treble = ActiveStaffInput(listOf(q(60)), listOf(0.0), 'R')
        val bass = ActiveStaffInput(listOf(q(48)), listOf(0.0), 'L')
        val active = computeActiveMidis(0.0, listOf(treble, bass), 'B')
        assertEquals(2, active.size)
        assertTrue(active.any { it.midi == 60 && it.hand == 'R' })
        assertTrue(active.any { it.midi == 48 && it.hand == 'L' })
    }

    @Test fun computeActiveMidis_rightHandOnly() {
        val treble = ActiveStaffInput(listOf(q(60)), listOf(0.0), 'R')
        val bass = ActiveStaffInput(listOf(q(48)), listOf(0.0), 'L')
        val active = computeActiveMidis(0.0, listOf(treble, bass), 'R')
        assertEquals(1, active.size)
        assertEquals(60, active[0].midi)
        assertEquals('R', active[0].hand)
    }

    @Test fun computeActiveMidis_chordExpansion() {
        // beat 0 时和弦(3 音)应全部激活
        val notes = listOf(
            q(60).copy(chordId = "c1"),
            q(64).copy(chordId = "c1"),
            q(67).copy(chordId = "c1"),
        )
        val treble = ActiveStaffInput(notes, listOf(0.0, 0.0, 0.0), 'R')
        val active = computeActiveMidis(0.0, listOf(treble), 'B')
        assertEquals(3, active.size)
        assertTrue(active.all { it.hand == 'R' })
    }

    @Test fun computeActiveMidis_beatProgression() {
        // 验证 beat 推进时激活的音切换
        val notes = listOf(q(60), q(62), q(64))  // 0-1, 1-2, 2-3
        val treble = ActiveStaffInput(notes, listOf(0.0, 1.0, 2.0), 'R')
        assertEquals(60, computeActiveMidis(0.5, listOf(treble), 'B')[0].midi)
        assertEquals(62, computeActiveMidis(1.5, listOf(treble), 'B')[0].midi)
        assertEquals(64, computeActiveMidis(2.5, listOf(treble), 'B')[0].midi)
        // beat 3.5 无音
        assertTrue(computeActiveMidis(3.5, listOf(treble), 'B').isEmpty())
    }
}
