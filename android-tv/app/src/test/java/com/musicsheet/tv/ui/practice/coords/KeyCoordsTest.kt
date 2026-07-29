package com.musicsheet.tv.ui.practice.coords

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyCoordsTest {

    // ── 白/黑键判定 ──────────────────────────────────────────────

    @Test fun isWhite_pitchClasses() {
        // C D E F G A B = 白键(pc 0,2,4,5,7,9,11)
        assertTrue(isWhite(60))  // C4
        assertTrue(isWhite(62))  // D4
        assertTrue(isWhite(64))  // E4
        assertTrue(isWhite(65))  // F4
        assertTrue(isWhite(67))  // G4
        assertTrue(isWhite(69))  // A4
        assertTrue(isWhite(71))  // B4
    }

    @Test fun isBlack_pitchClasses() {
        // C# D# F# G# A# = 黑键(pc 1,3,6,8,10)
        assertTrue(isBlack(61))  // C#4
        assertTrue(isBlack(63))  // D#4
        assertTrue(isBlack(66))  // F#4
        assertTrue(isBlack(68))  // G#4
        assertTrue(isBlack(70))  // A#4
    }

    // ── midiToX(★关键不变量:黑键 x = 左白键右沿) ────────────────

    @Test fun midiToX_whiteKeyAtCenter() {
        // 音域 C4-B4 (60-71),whiteW=40
        val range = KeyRange(60, 71)
        val whiteW = 40f
        // 白键:C4(60)=idx0 → x=(0+0.5)*40=20
        assertEquals(20f, midiToX(60, range, whiteW), 0.001f)
        // D4(62)=idx1 → x=(1+0.5)*40=60
        assertEquals(60f, midiToX(62, range, whiteW), 0.001f)
        // E4(64)=idx2 → x=(2+0.5)*40=100
        assertEquals(100f, midiToX(64, range, whiteW), 0.001f)
    }

    @Test fun midiToX_blackKeyAtLeftWhiteRightEdge() {
        // ★关键不变量:黑键 x = 左侧白键的右沿 = (whiteIdx(midi-1)+1)*whiteW
        val range = KeyRange(60, 71)
        val whiteW = 40f
        // C#4(61):左侧白键=C4(60)=idx0 → x=(0+1)*40=40(=C4右沿)
        assertEquals(40f, midiToX(61, range, whiteW), 0.001f)
        // D#4(63):左侧白键=D4(62)=idx1 → x=(1+1)*40=80
        assertEquals(80f, midiToX(63, range, whiteW), 0.001f)
        // F#4(66):左侧白键=F4(65)=idx3 → x=(3+1)*40=160
        assertEquals(160f, midiToX(66, range, whiteW), 0.001f)
    }

    @Test fun midiToX_blackKeyAtBoundaryBetweenWhites() {
        // 黑键应落在两个相邻白键的交界(C4右沿/D4左沿是同一点)
        val range = KeyRange(60, 71)
        val whiteW = 40f
        // C4 中心=20, C4 右沿=40; C#4 中心应=40(=C4右沿=D4左沿)
        val c4Right = midiToX(60, range, whiteW) + whiteW / 2  // 20+20=40
        val cs4 = midiToX(61, range, whiteW)                   // 40
        assertEquals(c4Right, cs4, 0.001f)
    }

    // ── noteWidth ────────────────────────────────────────────────

    @Test fun noteWidth_whiteAndBlack() {
        val whiteW = 40f
        assertEquals(40f, noteWidth(60, whiteW), 0.001f)  // 白键
        assertEquals(24f, noteWidth(61, whiteW), 0.001f)  // 黑键=40*0.6
    }

    @Test fun blackKeyWidth_ratio() {
        // 黑键宽 = 白键 * 0.6(真实钢琴比例)
        assertEquals(24f, blackKeyWidth(40f), 0.001f)
        assertEquals(30f, blackKeyWidth(50f), 0.001f)
    }

    // ── whiteKeys/blackKeys 序列 ─────────────────────────────────

    @Test fun whiteKeys_octaveRange() {
        val range = KeyRange(60, 72)  // C4-C5
        val whites = whiteKeys(range)
        // 一个八度有 7 个白键 + 终点 C5
        assertEquals(8, whites.size)  // C4 D4 E4 F4 G4 A4 B4 C5
        assertEquals(60, whites.first())
        assertEquals(72, whites.last())
    }

    @Test fun blackKeys_inOctave() {
        val range = KeyRange(60, 72)  // C4-C5
        val blacks = blackKeys(range)
        // C# D# F# G# A# = 5 个黑键(C5 是白键不黑)
        // blackKeys 返回每个白键 w 的右邻 w+1(若黑键)
        assertEquals(5, blacks.size)
        assertTrue(61 in blacks)  // C#4
        assertTrue(63 in blacks)  // D#4
        assertTrue(66 in blacks)  // F#4
        assertTrue(68 in blacks)  // G#4
        assertTrue(70 in blacks)  // A#4
    }

    // ── computeAutoRange ─────────────────────────────────────────

    @Test fun computeAutoRange_empty() {
        val range = computeAutoRange(emptyList())
        // 空音符 → 默认范围
        assertTrue("low=${range.low}", range.low in 21..72)
        assertTrue("high=${range.high}", range.high >= 60)
    }

    @Test fun computeAutoRange_coversNotes() {
        // 音符 C4-G5(60-79),音域应覆盖这些音
        val range = computeAutoRange(listOf(60, 64, 67, 79))
        assertTrue("low=${range.low} 应 <= 60", range.low <= 60)
        assertTrue("high=${range.high} 应 >= 79", range.high >= 79)
        // 应包含 C4(60)
        assertTrue("60 应在范围内", 60 in range.low..range.high)
    }

    @Test fun computeAutoRange_symmetricAroundC4() {
        // 新逻辑(对齐 Web whiteKeyRange):以 C4(60) 为中心对称展开 wing 个白键,
        // 不再 clamp 到 [21,108]。全范围输入 → wing 取最大需求,low/high 都是白键、含 60。
        val range = computeAutoRange(listOf(21, 108))  // 全范围
        // 两端必须是白键(新逻辑以白键偏移量展开)
        assertTrue("low=${range.low} 应是白键", isWhite(range.low))
        assertTrue("high=${range.high} 应是白键", isWhite(range.high))
        // 60 必在范围内(以 C4 为中心)
        assertTrue("60 应在范围内", 60 in range.low..range.high)
        // 对称性:low 和 high 距 60 的白键数相等
        //   whiteKeys(low..60).size - 1 == whiteKeys(60..high).size - 1
        val below = whiteKeys(KeyRange(range.low, 60)).size - 1
        val above = whiteKeys(KeyRange(60, range.high)).size - 1
        assertEquals("应对称(下方白键数=$below, 上方=$above)", below, above)
    }

    // ── rangeWidth ───────────────────────────────────────────────

    @Test fun rangeWidth_equalsWhiteCountTimesWhiteW() {
        val range = KeyRange(60, 71)  // 7 白键
        val whiteW = 40f
        assertEquals(7 * 40f, rangeWidth(range, whiteW), 0.001f)
    }
}
