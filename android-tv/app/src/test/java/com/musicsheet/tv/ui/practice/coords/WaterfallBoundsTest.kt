package com.musicsheet.tv.ui.practice.coords

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.theory.KEYS
import com.musicsheet.tv.render.planSystems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// 瀑布浮层边界计算测试 —— 验证"行底跟随当前行 + 换行瞬间无塌陷"两个动态核心不变量(对齐 Web updateBounds)。
// 用真实 planSystems 产 SystemGeom(避免手搓庞大数据类)。

class WaterfallBoundsTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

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

    /**
     * 行底跟随:currentBeat 落到不同系统时,fallTop 随"该系统行底"变化,
     * 而不是钉死在某一固定值。即不同 curSysIdx → 不同 fallTop。
     */
    @Test fun fallTop_follows_current_system_line_bottom() {
        // 8 小节,每小节 4 四分音 → 多行系统(planSystems 会切多行)
        val notes = List(4) { Note(60, DurationValue.QUARTER) }
        val sc = score(notes, measures = 8)
        val systems = planSystems(sc, 700.0)
        assertTrue("需要多行系统来验证跟随,实际 ${systems.size}", systems.size >= 2)

        val scale = 1f
        val topPadPx = 16f
        val keyboardHeightPx = 140f
        val stageHeightPx = 800f
        val keyboardTopPx = stageHeightPx - keyboardHeightPx
        // 取每个系统行底的中间滚动位置(scrollPx=0,即未滚),验证 fallTop 随系统行底递增
        val fallTops = systems.indices.map { idx ->
            computeFallTop(
                curSysIdx = idx, systems = systems, scale = scale,
                topPadPx = topPadPx, scrollPx = 0f, lastLineBottomPx = 0f,
                keyboardTopPx = keyboardTopPx, keyboardHeightPx = keyboardHeightPx,
            )
        }
        // 后系统的行底 y 更大 → fallTop 应更大(跟随)。至少相邻系统不同。
        assertTrue("fallTop 应随系统行底变化(follow),实际=${fallTops}",
            fallTops.toSet().size >= 2 || systems.all { (it.yTop + it.height) * scale + topPadPx >= keyboardTopPx })
        // 且 fallTop 始终在合法区间 [0, keyboardTop-20]
        fallTops.forEach { ft ->
            assertTrue("fallTop 越界:$ft", ft in 0f..(keyboardTopPx - 20f))
        }
    }

    /**
     * 换行瞬间无塌陷:当行底突跳(换行,新行在视口下方,rawLineBottom 远大于上一帧),
     * fallTop 应钳到上一帧值(lastLineBottomPx),而不是塌陷到键盘顶。
     */
    @Test fun fallTop_clamps_on_line_jump_no_collapse() {
        val notes = List(4) { Note(60, DurationValue.QUARTER) }
        val sc = score(notes, measures = 8)
        val systems = planSystems(sc, 700.0)
        assertTrue(systems.size >= 2)

        val scale = 1f
        val topPadPx = 16f
        val keyboardHeightPx = 140f
        val stageHeightPx = 800f
        val keyboardTopPx = stageHeightPx - keyboardHeightPx
        // 上一帧行底(第一行底,正常值,在视口内)
        val lastLineBottomPx = topPadPx + ((systems[0].yTop + systems[0].height) * scale).toFloat()
        // 模拟换行瞬间:curSysIdx 切到第2行,但 scroll 还没滚(scrollPx=0),
        // 第2行底 = topPad + (sys1.yTop+height) 远大于视口(大跳)。
        val rawJump = topPadPx + ((systems[1].yTop + systems[1].height) * scale).toFloat()
        assertTrue("测试前提:第2行底应是大跳值", rawJump - lastLineBottomPx > keyboardHeightPx * 1.5f)

        val fallTopJumped = computeFallTop(
            curSysIdx = 1, systems = systems, scale = scale,
            topPadPx = topPadPx, scrollPx = 0f, lastLineBottomPx = lastLineBottomPx,
            keyboardTopPx = keyboardTopPx, keyboardHeightPx = keyboardHeightPx,
        )
        // 钳制后应等于上一帧(不塌陷到 keyboardTop-20),而非大跳后的 clamp 值
        assertEquals("换行瞬间应钳到上一帧防塌陷", lastLineBottomPx, fallTopJumped, 0.5f)

        // 对照:无历史(lastLineBottomPx=0)时不钳,fallTop = clamp(行底值)。
        // 行高修正(去掉简谱预留区)后行底变小,可能 < keyboardTop-20 → 不触发上限 clamp,直接返回行底;
        // 若行底 > keyboardTop-20 则 clamp 到 keyboardTop-20。取两者较小值为期望。
        val fallTopNoHistory = computeFallTop(
            curSysIdx = 1, systems = systems, scale = scale,
            topPadPx = topPadPx, scrollPx = 0f, lastLineBottomPx = 0f,
            keyboardTopPx = keyboardTopPx, keyboardHeightPx = keyboardHeightPx,
        )
        val expectedRaw = rawJump.coerceIn(0f, keyboardTopPx - 20f)
        assertEquals(expectedRaw, fallTopNoHistory, 0.5f)
    }

    /** 未播放(curSysIdx<0):fallTop=0(瀑布区空,不显示方块) */
    @Test fun fallTop_zero_when_not_playing() {
        val notes = List(4) { Note(60, DurationValue.QUARTER) }
        val sc = score(notes, measures = 4)
        val systems = planSystems(sc, 700.0)
        val ft = computeFallTop(
            curSysIdx = -1, systems = systems, scale = 1f,
            topPadPx = 16f, scrollPx = 0f, lastLineBottomPx = 0f,
            keyboardTopPx = 660f, keyboardHeightPx = 140f,
        )
        assertEquals(0f, ft, 0f)
    }
}
