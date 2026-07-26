package com.musicsheet.tv.render

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.MeasureData
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.ScoreMeta
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.model.ViewMode
import com.musicsheet.tv.core.theory.KEYS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 双谱(grand staff)垂直布局几何测试 —— 锁住 bassTranslateY/行高/brace 跨度的正确性,
// 防止回归到"用 trebleLayout.height(含简谱区)做基准 → 间距翻倍"的旧 bug。
//
// 对齐 Web score-sheet.ts:611-716:
//   bassTranslateY = treble.staffBottom + STAFF_GAP_SS*ss - bass.staffTop
//   treble五线底→bass五线顶 间距 = STAFF_GAP_SS*ss (8.4ss ≈ 97px, ss=11.5)
//   height = bassTranslateY + bass.staffBottom + 底部余量(不含完整简谱预留区)
//
// 旧 bug:bassOffY 用 trebleLayout.height(≈234,含简谱区128px)做基准,间距虚高到 ~194px(2倍)。

class GrandStaffLayoutTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

    private fun grandScore(measures: Int): Score {
        val treble = listOf(Note(72, DurationValue.QUARTER), Note(76, DurationValue.QUARTER),
            Note(79, DurationValue.QUARTER), Note(72, DurationValue.QUARTER))
        val bass = listOf(Note(48, DurationValue.QUARTER), Note(52, DurationValue.QUARTER),
            Note(55, DurationValue.QUARTER), Note(48, DurationValue.QUARTER))
        return Score(
            meta = ScoreMeta("t", "t", keyC, time44, measures, ViewMode.GRAND, 0),
            measures = (0 until measures).map { MeasureData(treble = treble, bass = bass) },
        )
    }

    @Test fun bass_translate_y_aligns_staffBottom_to_staffBottom_plus_gap() {
        val sys = planSystems(grandScore(4), 1056.0).first()
        val ss = sys.trebleLayout.staffSpace
        val STAFF_GAP_SS = 8.4
        // bassTranslateY = treble.staffBottom + gap - bass.staffTop
        val expected = sys.trebleLayout.staffBottom + STAFF_GAP_SS * ss - sys.bassLayout.staffTop
        assertEquals("bassTranslateY 应对齐 Web 公式(staffBottom 基准)", expected, sys.bassTranslateY, 0.5)
    }

    @Test fun treble_staffBottom_to_bass_staffTop_is_staffGap_not_doubled() {
        // ★ 核心:treble 五线底 → bass 五线顶 距离应 ≈ 8.4ss(~97px),不是旧的 ~194px
        val sys = planSystems(grandScore(4), 1056.0).first()
        val ss = sys.trebleLayout.staffSpace
        val trebleStaffBottomAbs = sys.yTop + sys.trebleLayout.staffBottom
        val bassStaffTopAbs = sys.yTop + sys.bassTranslateY + sys.bassLayout.staffTop
        val gap = bassStaffTopAbs - trebleStaffBottomAbs
        assertEquals("treble五线底→bass五线顶 应≈8.4ss", 8.4 * ss, gap, 1.0)
        // 防回归:绝不能是旧的 ~2倍(16.8ss+)
        assertTrue("间距不能翻倍(旧bug)", gap < 12.0 * ss)
    }

    @Test fun height_does_not_include_full_jianpu_region() {
        // 行高应基于 bassTranslateY + bass五线底,不含完整简谱预留区(~128px)
        val sys = planSystems(grandScore(4), 1056.0).first()
        val ss = sys.trebleLayout.staffSpace
        val contentBottom = sys.bassTranslateY + sys.bassLayout.staffBottom
        // height 应略大于 contentBottom(底部加线余量 ~2ss),远小于含简谱区的旧值
        assertTrue("height=$sys.height 应 ≥ 内容底 $contentBottom", sys.height >= contentBottom - 0.1)
        assertTrue("height 不应包含完整简谱区(应 < 内容底 + 5ss)",
            sys.height < contentBottom + 5.0 * ss)
    }

    @Test fun staffBotY_equals_bassTranslateY_plus_bass_staffBottom() {
        val sys = planSystems(grandScore(4), 1056.0).first()
        val expected = sys.yTop + sys.bassTranslateY + sys.bassLayout.staffBottom
        assertEquals(expected, sys.staffBotY, 0.5)
    }

    @Test fun brace_span_covers_treble_top_to_bass_bottom() {
        // brace 跨度 = treble 五线第一线 → bass 五线第五线(通过 staffTopY/staffBotY 验证)
        val sys = planSystems(grandScore(4), 1056.0).first()
        val span = sys.staffBotY - sys.staffTopY
        val ss = sys.trebleLayout.staffSpace
        // 跨度 = treble五线高(4ss)+ 间距(8.4ss)+ bass五线高(4ss)≈ 16.4ss,绝不应是含简谱区的巨值
        assertTrue("brace 跨度 $span 应 ≈ 16ss 量级,不含简谱区", span < 20.0 * ss)
        assertTrue("brace 跨度不能过小", span > 14.0 * ss)
    }
}
