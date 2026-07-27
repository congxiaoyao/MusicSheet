package com.musicsheet.tv.render.staff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// SvgPathParse 解析测试(阶段2.1,补全 DrawOp.Path 录制)。
//
// 锁住"M x y Q mx my x2 y2"格式的正确解析——这是 tie 连结弧/简谱弧线栅格化进 ImageBitmap 的前提。
// Compose 路径(StaffCanvas.drawPath)与原生 Canvas 路径(ScoreSheet 栅格化)共用同一解析,
// 故此处的解析正确性同时保证两路绘制像素一致。

class SvgPathParseTest {

    // ── 典型格式:1 个 M + 1 个 Q(tie/arc 实际产出)──────────────

    @Test fun parseStaff_tieFormat() {
        // StaffRenderer.kt:370 的 tie 产出
        val cmds = parseSvgPath("M 100 200 Q 150 100 200 200")
        assertEquals(2, cmds.size)
        assertEquals(SvgPathCmd.M(100.0, 200.0), cmds[0])
        assertEquals(SvgPathCmd.Q(150.0, 100.0, 200.0, 200.0), cmds[1])
    }

    @Test fun parseJianpu_arcFormat() {
        // JianpuRenderer.kt:93/110 的简谱弧产出
        val cmds = parseSvgPath("M 50 30 Q 75 10 100 30")
        assertEquals(2, cmds.size)
        assertEquals(SvgPathCmd.M(50.0, 30.0), cmds[0])
        assertEquals(SvgPathCmd.Q(75.0, 10.0, 100.0, 30.0), cmds[1])
    }

    // ── 小数坐标(实际产出是 Double)──────────────────────────────

    @Test fun parseFractionalCoords() {
        val cmds = parseSvgPath("M 12.5 34.7 Q 18.2 5.0 24.6 34.7")
        assertEquals(SvgPathCmd.M(12.5, 34.7), cmds[0])
        assertEquals(SvgPathCmd.Q(18.2, 5.0, 24.6, 34.7), cmds[1])
    }

    // ── 边界:空/非法 ─────────────────────────────────────────────

    @Test fun parseEmpty_returnsEmpty() {
        assertTrue(parseSvgPath("").isEmpty())
        assertTrue(parseSvgPath("   ").isEmpty())
    }

    @Test fun parseOnlyM() {
        val cmds = parseSvgPath("M 10 20")
        assertEquals(1, cmds.size)
        assertEquals(SvgPathCmd.M(10.0, 20.0), cmds[0])
    }

    @Test fun parseTruncatedQ_defensivelyDropsIncomplete() {
        // Q 缺坐标(只有 Q x1 y1)→ 防御性截断,返回已解析部分
        val cmds = parseSvgPath("M 10 20 Q 30 40")
        assertEquals(1, cmds.size)
        assertEquals(SvgPathCmd.M(10.0, 20.0), cmds[0])
    }

    // ── 多个 Q 命令(虽然当前产出只有 1M+1Q,但解析器应通用)──────

    @Test fun parseMultipleQuads() {
        val cmds = parseSvgPath("M 0 0 Q 1 2 3 4 Q 5 6 7 8")
        assertEquals(3, cmds.size)
        assertEquals(SvgPathCmd.M(0.0, 0.0), cmds[0])
        assertEquals(SvgPathCmd.Q(1.0, 2.0, 3.0, 4.0), cmds[1])
        assertEquals(SvgPathCmd.Q(5.0, 6.0, 7.0, 8.0), cmds[2])
    }

    // ── 未知命令防御性跳过 ───────────────────────────────────────

    @Test fun parseUnknownCommand_skipped() {
        val cmds = parseSvgPath("M 1 2 Z")
        assertEquals(1, cmds.size)  // Z 被跳过
        assertEquals(SvgPathCmd.M(1.0, 2.0), cmds[0])
    }
}
