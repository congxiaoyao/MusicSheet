package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.theory.KEYS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FingeringTest {

    private val keyC = KEYS[KeyName.C]!!
    private val keyG = KEYS[KeyName.G]!!
    private val keyD = KEYS[KeyName.D]!!
    private fun n(midi: Int?) = Note(midi, DurationValue.QUARTER)

    // ── follow 模式(恒等) ────────────────────────────────────────

    @Test fun follow_identity() {
        // follow 直接返回原 midi
        assertEquals(60, highlightMidi(n(60), keyC, FingeringMode.FOLLOW))
        assertEquals(67, highlightMidi(n(67), keyG, FingeringMode.FOLLOW))
        assertEquals(61, highlightMidi(n(61), keyD, FingeringMode.FOLLOW))  // 黑键也原样
    }

    @Test fun follow_restReturnsNull() {
        assertNull(highlightMidi(n(null), keyC, FingeringMode.FOLLOW))
    }

    // ── cfixed 模式(首调映射到 C 大调白键) ──────────────────────

    @Test fun cfixed_cMajor() {
        // C 大调 cfixed:do=C4(60),应映射到 C 大调白键(自身)
        // midi 60(C4) = do = digit 1 → whiteKeyOffset(60, 0) = 60
        assertEquals(60, highlightMidi(n(60), keyC, FingeringMode.CFIXED))
        // midi 67(G4) = sol = digit 5 → whiteKeyOffset(60, 4) = 67
        assertEquals(67, highlightMidi(n(67), keyC, FingeringMode.CFIXED))
    }

    @Test fun cfixed_gMajor() {
        // G 大调:G4(67) = do = digit 1 → whiteKeyOffset(60, 0) = 60(C4)
        // 即 G 大调的主音在 cfixed 下显示为 C4 位置
        assertEquals(60, highlightMidi(n(67), keyG, FingeringMode.CFIXED))
        // G 大调 A4(69) = re = digit 2 → whiteKeyOffset(60, 1) = 62(D4)
        assertEquals(62, highlightMidi(n(69), keyG, FingeringMode.CFIXED))
    }

    @Test fun cfixed_octaveDots() {
        // C 大调 C5(72) = 高八度 do,octaveDots=1 → 60 + 12 = 72
        val result = highlightMidi(n(72), keyC, FingeringMode.CFIXED)
        // digit 1, octaveDots 1 → whiteKeyOffset(60,0) + 12 = 72
        assertEquals(72, result)
    }

    @Test fun cfixed_restReturnsNull() {
        assertNull(highlightMidi(n(null), keyC, FingeringMode.CFIXED))
    }

    // ── whiteKeyOffset ──────────────────────────────────────────

    @Test fun whiteKeyOffset_basic() {
        // 从 C4(60) 偏移 0 = C4
        assertEquals(60, whiteKeyOffset(60, 0))
        // 偏移 1 = D4(62)
        assertEquals(62, whiteKeyOffset(60, 1))
        // 偏移 2 = E4(64)
        assertEquals(64, whiteKeyOffset(60, 2))
        // 偏移 7 = C5(72,跨八度)
        assertEquals(72, whiteKeyOffset(60, 7))
    }

    @Test fun whiteKeyOffset_negative() {
        // 从 C4(60) 偏移 -1 = B3(59)
        assertEquals(59, whiteKeyOffset(60, -1))
        // 偏移 -7 = C3(48)
        assertEquals(48, whiteKeyOffset(60, -7))
    }

    // ── MIDI 实时按键 → 屏幕键映射 ───────────────────────────────

    @Test fun mapPressed_follow_identity() {
        assertEquals(emptySet<Int>(), mapPressedMidis(emptySet(), keyC, FingeringMode.FOLLOW))
        // follow:和弦 + 黑键都按原 midi 高亮
        assertEquals(setOf(60, 64, 61), mapPressedMidis(setOf(60, 64, 61), keyC, FingeringMode.FOLLOW))
    }

    @Test fun mapPressed_cfixed_appliesKeyMapping() {
        // G 大调 cfixed:按下的 G4(67)/A4(69) 映射到屏幕 C4(60)/D4(62)
        assertEquals(setOf(60, 62), mapPressedMidis(setOf(67, 69), keyG, FingeringMode.CFIXED))
    }
}
