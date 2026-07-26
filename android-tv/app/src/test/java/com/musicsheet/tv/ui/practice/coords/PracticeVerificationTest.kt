package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.model.TupletInfo
import com.musicsheet.tv.core.theory.KEYS
import com.musicsheet.tv.render.staff.DrawOp
import com.musicsheet.tv.render.staff.computeLayout
import com.musicsheet.tv.render.jianpu.renderJianpu
import com.musicsheet.tv.render.planSystems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// 验证器点名的 3 项动态核对项的纯函数/渲染不变量测试:
//   1. 提词器滚动锚五线顶 staffTopY(computeTeleprompterScrollTarget)
//   2. 简谱 tie/tuplet 弧线渲染(renderJianpu 产出 DrawOp.Path)
//   3. 暂停切手无残留(computeActiveMidis 手过滤 + 不含已离开手的键)

class PracticeVerificationTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

    private fun q(midi: Int?) = Note(midi, DurationValue.QUARTER)

    private fun piece(notes: List<Note>, measures: Int): Piece = Piece(
        key = keyC, time = time44, measureCount = measures,
        treble = notes, bass = emptyList(), activeStaff = ActiveStaff.TREBLE,
    )

    private fun score(notes: List<Note>, measures: Int) = com.musicsheet.tv.core.model.Score(
        meta = com.musicsheet.tv.core.model.ScoreMeta(
            id = "t", title = "t", key = keyC, time = time44,
            totalMeasures = measures, viewMode = com.musicsheet.tv.core.model.ViewMode.TREBLE, updatedAt = 0,
        ),
        measures = (0 until measures).map {
            com.musicsheet.tv.core.model.MeasureData(treble = notes, bass = emptyList())
        },
    )

    // ── 1. 提词器滚动锚 staffTopY(对齐 computeScrollTarget:1103) ──

    /**
     * 换行才滚:同一系统内多次调用返回 null(不滚);系统变化才返回目标。
     */
    @Test fun teleprompter_scrollsOnlyOnSystemChange() {
        val notes = List(4) { q(60) }
        val sc = score(notes, measures = 8)
        val systems = planSystems(sc, 700.0)
        assertTrue("需多系统", systems.size >= 2)
        // 系统变化 → 有目标
        val tgt = computeTeleprompterScrollTarget(1, systems, 1f, 16f, 90f, 5000, lastSysIdx = 0)
        assertNotNull(tgt)
        // 同一系统(=lastSysIdx) → null(不滚)
        val same = computeTeleprompterScrollTarget(1, systems, 1f, 16f, 90f, 5000, lastSysIdx = 1)
        assertNull(same)
    }

    /**
     * 锚 staffTopY:目标 = topPad + staffTopY*scale - currentTopPad。
     * 不同系统的 staffTopY 不同 → 目标不同(锚五线顶,非 yTop/bbox-top)。
     */
    @Test fun teleprompter_target_anchors_staffTopY() {
        val notes = List(4) { q(60) }
        val sc = score(notes, measures = 8)
        val systems = planSystems(sc, 700.0)
        assertTrue(systems.size >= 2)
        val t0 = computeTeleprompterScrollTarget(0, systems, 1f, 16f, 90f, 5000, lastSysIdx = -1)
        val t1 = computeTeleprompterScrollTarget(1, systems, 1f, 16f, 90f, 5000, lastSysIdx = -1)
        assertNotNull(t0); assertNotNull(t1)
        // 目标应单调递增(后系统行更低,目标 scrollTop 更大),且严格基于 staffTopY(>0)
        assertTrue("系统0目标应小于系统1:$t0 vs $t1", t0!! < t1!!)
        // 验证公式:目标 = topPad + staffTopY*scale - currentTopPad(此处 staffTopY*scale 已含偏移)
        val expected0 = (16f + (systems[0].staffTopY * 1f).toFloat() - 90f).toInt().coerceIn(0, 5000)
        assertEquals(expected0, t0)
    }

    /** 未播放(curSysIdx<0):返回 null(不滚) */
    @Test fun teleprompter_noScrollWhenNotPlaying() {
        val systems = planSystems(score(List(4) { q(60) }, 4), 700.0)
        assertNull(computeTeleprompterScrollTarget(-1, systems, 1f, 16f, 90f, 5000, -1))
    }

    // ── 2. 简谱 tie/tuplet 弧线渲染(对齐 jianpu.ts:230-267) ──

    /**
     * tie:含 tieStart/tieEnd 同 midi 的相邻音 → renderJianpu 产出 DrawOp.Path(连音弧)。
     * both 数字带不画 tie,故此测用纯简谱 piece 调 renderJianpu。
     */
    @Test fun jianpu_rendersTieAsPath() {
        // 4 拍:音0(midi60, tieStart) → 音1(midi60, tieEnd),跨越相邻时隙
        val notes = listOf(
            Note(60, DurationValue.HALF, tieStart = true),
            Note(60, DurationValue.HALF, tieEnd = true),
        )
        val p = piece(notes, measures = 1)
        val layout = computeLayout(p, 1056.0)
        val ops = renderJianpu(p, layout)
        // tie 是 Q 贝塞尔弧(DrawOp.Path,d 以 "M ... Q ..." 开头)
        val tiePaths = ops.filterIsInstance<DrawOp.Path>()
        assertTrue("应至少一条 tie 弧(Path),实际 ${tiePaths.size}", tiePaths.isNotEmpty())
        val tiePath = tiePaths.first { it.d.startsWith("M") && it.d.contains("Q") }
        assertNotNull(tiePath)
    }

    /**
     * tuplet:三连音组(actual=3,normal=2,同 groupId)→ renderJianpu 产出 DrawOp.Path(弧)
     * + DrawOp.Text(actual 数字)。both 数字带不画,故用 renderJianpu。
     */
    @Test fun jianpu_rendersTupletAsPathAndDigit() {
        val t = TupletInfo(actual = 3, normal = 2, groupId = "g1")
        val notes = listOf(
            Note(60, DurationValue.QUARTER, tuplet = t),
            Note(62, DurationValue.QUARTER, tuplet = t),
            Note(64, DurationValue.QUARTER, tuplet = t),
            Note(65, DurationValue.QUARTER),  // 凑满 4 拍(三连音占 2 拍)
        )
        val p = piece(notes, measures = 1)
        val layout = computeLayout(p, 1056.0)
        val ops = renderJianpu(p, layout)
        // tuplet 弧(Path)
        val paths = ops.filterIsInstance<DrawOp.Path>()
        assertTrue("tuplet 应产出弧线 Path,实际 ${paths.size}", paths.isNotEmpty())
        // tuplet 数字 "3"(Text)
        val tupletText = ops.filterIsInstance<DrawOp.Text>().firstOrNull { it.text == "3" }
        assertNotNull("应有三连音数字 '3' 的 Text", tupletText)
    }

    // ── 3. 暂停切手无残留(computeActiveMidis 手过滤) ──

    /**
     * 暂停态切手(双手→右手):暂停时 currentBeat 不变,但 handFilter 变 'R' 后,
     * computeActiveMidis 重算不含左手(L)音 → 键盘高亮不残留 bass 键。
     * (refreshTick 触发重算,核心是 handFilter 过滤生效。)
     */
    @Test fun switchHand_dropsOtherHandKeys_noResidue() {
        val treble = ActiveStaffInput(listOf(q(72)), listOf(0.0), 'R')   // 右手高音
        val bass = ActiveStaffInput(listOf(q(48)), listOf(0.0), 'L')     // 左手低音
        val staffs = listOf(treble, bass)
        // 双手:两个都亮
        val both = computeActiveMidis(0.0, staffs, 'B')
        assertEquals(setOf(72, 48), both.map { it.midi }.toSet())
        // 切右手(模拟暂停态 currentBeat 仍=0):左手 48 不应残留
        val rightOnly = computeActiveMidis(0.0, staffs, 'R')
        assertFalse("切右手后不应残留左手键 48", rightOnly.any { it.midi == 48 })
        assertEquals(listOf(72), rightOnly.map { it.midi })
        assertTrue(rightOnly.all { it.hand == 'R' })
        // 切左手:右手 72 不残留
        val leftOnly = computeActiveMidis(0.0, staffs, 'L')
        assertFalse(leftOnly.any { it.midi == 72 })
        assertEquals(listOf(48), leftOnly.map { it.midi })
    }

    /**
     * 暂停态切手后 beat 不变也能正确过滤:验证同一 beat 在不同 handFilter 下的结果独立于历史,
     * 即不依赖 currentBeat 推进——这保证暂停切手(beat 冻结)也能即时清除残留。
     */
    @Test fun switchHand_filtersAtFrozenBeat() {
        val treble = ActiveStaffInput(listOf(q(60), q(62)), listOf(0.0, 1.0), 'R')
        val bass = ActiveStaffInput(listOf(q(48), q(50)), listOf(0.0, 1.0), 'L')
        val staffs = listOf(treble, bass)
        val frozenBeat = 0.5  // 暂停冻结在 beat 0.5
        // 双手:60(R) + 48(L) 都亮
        val both = computeActiveMidis(frozenBeat, staffs, 'B')
        assertEquals(setOf(60, 48), both.map { it.midi }.toSet())
        // 切右手(冻结 beat 不变):只 60,48 不残留
        val r = computeActiveMidis(frozenBeat, staffs, 'R')
        assertEquals(listOf(60), r.map { it.midi })
    }
}
