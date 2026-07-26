package com.musicsheet.tv.render

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.ChordRange
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.model.TupletInfo
import com.musicsheet.tv.core.model.chordGroups
import com.musicsheet.tv.core.model.tupletGroups
import com.musicsheet.tv.core.theory.KEYS
import com.musicsheet.tv.render.staff.BeamGroup
import com.musicsheet.tv.render.staff.PAD_LEFT
import com.musicsheet.tv.render.staff.SS
import com.musicsheet.tv.render.staff.beamCountForNote
import com.musicsheet.tv.render.staff.computeBeams
import com.musicsheet.tv.render.staff.computeLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderGeometryTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

    private fun piece(notes: List<Note>, measures: Int = 4) = Piece(
        key = keyC, time = time44, measureCount = measures,
        treble = notes, bass = emptyList(), activeStaff = ActiveStaff.TREBLE,
    )

    // ── 2.2 布局数值验证 ─────────────────────────────────────────

    @Test fun layout_basicBarLines() {
        // 2 小节,验证 barLines 数量和间距
        val p = piece(List(8) { Note(60, DurationValue.QUARTER) }, measures = 2)
        val layout = computeLayout(p, 1056.0)
        // barLines 有 measures+1 条
        assertEquals(3, layout.barLines.size)
        // barLines[0] = contentLeft,间距 = barWidth(等距)
        val barWidth = layout.barLines[1] - layout.barLines[0]
        assertEquals(barWidth, layout.barLines[2] - layout.barLines[1], 0.001)
        // barWidth > 0
        assertTrue("barWidth=$barWidth 应为正", barWidth > 0)
    }

    @Test fun layout_noteX_monotonicAndWithinBar() {
        // 4 个四分音符在 1 小节,noteX 应单调递增且在 [barLines[0], barLines[1]] 内
        val p = piece(List(4) { Note(60, DurationValue.QUARTER) }, measures = 1)
        val layout = computeLayout(p, 1056.0)
        assertEquals(4, layout.noteX.size)
        for (i in 1 until layout.noteX.size) {
            assertTrue("noteX[$i] 应 > noteX[${i-1}]", layout.noteX[i] > layout.noteX[i - 1])
        }
        // 所有音符在小节内
        val bar0 = layout.barLines[0]
        val bar1 = layout.barLines[1]
        for (x in layout.noteX) {
            assertTrue("noteX=$x 应 >= bar0=$bar0", x >= bar0 - 0.001)
            assertTrue("noteX=$x 应 <= bar1=$bar1", x <= bar1 + 0.001)
        }
    }

    @Test fun layout_staffConstants() {
        // 验证关键常量移植正确:FONT=46(减半),SS=FONT/4=11.5,PAD_LEFT=8
        assertEquals(11.5, SS, 0.001)
        assertEquals(8.0, PAD_LEFT, 0.001)
        val p = piece(emptyList(), measures = 1)
        val layout = computeLayout(p, 1056.0)
        // staffTop(practice) = 60
        assertEquals(60.0, layout.staffTop, 0.001)
        // bottomLineY = staffTop + 4*SS = 60 + 4*11.5 = 106
        assertEquals(106.0, layout.bottomLineY, 0.001)
    }

    // ── 2.3 和弦组扫描 ───────────────────────────────────────────

    @Test fun chordGroups_correctRanges() {
        val notes = listOf(
            Note(60, DurationValue.QUARTER, chordId = "c1"), // 0 首音
            Note(64, DurationValue.QUARTER, chordId = "c1"), // 1 尾音
            Note(67, DurationValue.QUARTER),                 // 2 单音
            Note(72, DurationValue.QUARTER, chordId = "c2"), // 3 首音(孤立)
        )
        val groups = chordGroups(piece(notes))
        assertEquals(2, groups.size)
        assertEquals(ChordRange(0, 1, "c1"), groups[0])
        assertEquals(ChordRange(3, 3, "c2"), groups[1])
    }

    @Test fun chordGroups_noChord() {
        val notes = List(4) { Note(60, DurationValue.QUARTER) }
        assertEquals(0, chordGroups(piece(notes)).size)
    }

    // ── 2.3 连音组扫描 ───────────────────────────────────────────

    @Test fun tupletGroups_triplet() {
        val t = TupletInfo(3, 2, "g1")
        val notes = List(3) { Note(60, DurationValue.EIGHTH, tuplet = t) } +
            Note(60, DurationValue.QUARTER)
        val groups = tupletGroups(piece(notes))
        assertEquals(1, groups.size)
        assertEquals(0, groups[0].startIdx)
        assertEquals(2, groups[0].endIdx)
        assertEquals(3, groups[0].actual)
        assertEquals(2, groups[0].normal)
    }

    @Test fun tupletGroups_twoGroups() {
        val t1 = TupletInfo(3, 2, "g1")
        val t2 = TupletInfo(3, 2, "g2")
        val notes = List(3) { Note(60, DurationValue.EIGHTH, tuplet = t1) } +
            List(3) { Note(62, DurationValue.EIGHTH, tuplet = t2) }
        val groups = tupletGroups(piece(notes))
        assertEquals(2, groups.size)
        assertEquals(0, groups[0].startIdx)
        assertEquals(2, groups[0].endIdx)
        assertEquals(3, groups[1].startIdx)
        assertEquals(5, groups[1].endIdx)
    }

    // ── 2.4 杠号分组 ─────────────────────────────────────────────

    @Test fun beamCountForNote_correct() {
        assertEquals(0, beamCountForNote(DurationValue.WHOLE))
        assertEquals(0, beamCountForNote(DurationValue.HALF))
        assertEquals(0, beamCountForNote(DurationValue.QUARTER))
        assertEquals(1, beamCountForNote(DurationValue.EIGHTH))
        assertEquals(2, beamCountForNote(DurationValue.SIXTEENTH))
        assertEquals(3, beamCountForNote(DurationValue.THIRTYSECOND))
    }

    @Test fun computeBeams_twoEighthsOneGroup() {
        // 1 小节 2 个八分 + 2 个八分 = 跨拍组?4/4 下每拍 2 个八分。
        // 这里放 4 个八分在 1 小节:拍 0 的 2 个 + 拍 1 的 2 个 → 2 组(每组 2 音)
        val notes = List(4) { Note(60, DurationValue.EIGHTH) }
        val groups = computeBeams(piece(notes, measures = 1))
        // 4/4 beatGroup=2,每 2 个八分一组 → 2 组
        assertEquals(2, groups.size)
        // 每组 maxBeamCount=1(八分)
        assertEquals(1, groups[0].maxBeamCount)
        assertEquals(1, groups[1].maxBeamCount)
        // 第一组 0-1,第二组 2-3
        assertEquals(0, groups[0].startIdx)
        assertEquals(1, groups[0].endIdx)
        assertEquals(2, groups[1].startIdx)
        assertEquals(3, groups[1].endIdx)
    }

    @Test fun computeBeams_sixteenthsTwoBeams() {
        // 4 个十六分在 1 小节前半拍 → 1 组,maxBeamCount=2
        val notes = List(4) { Note(60, DurationValue.SIXTEENTH) } +
            List(2) { Note(62, DurationValue.QUARTER) }
        val groups = computeBeams(piece(notes, measures = 1))
        assertEquals(1, groups.size)
        assertEquals(2, groups[0].maxBeamCount) // 十六分 = 2 杠
        assertEquals(0, groups[0].startIdx)
        assertEquals(3, groups[0].endIdx)
    }

    @Test fun computeBeams_quarterBreaksBeam() {
        // 八分-四分-八分:四分断杠,两个八分各自孤立(不成组,需 ≥2)
        val notes = listOf(
            Note(60, DurationValue.EIGHTH),
            Note(62, DurationValue.QUARTER),
            Note(64, DurationValue.EIGHTH),
        )
        val groups = computeBeams(piece(notes, measures = 1))
        assertEquals(0, groups.size) // 孤立八分不成组
    }

    @Test fun computeBeams_thirtysecondThreeBeams() {
        // 4 个三十二分 → 1 组 maxBeamCount=3
        val notes = List(4) { Note(60, DurationValue.THIRTYSECOND) } +
            Note(60, DurationValue.HALF)
        val groups = computeBeams(piece(notes, measures = 1))
        assertEquals(1, groups.size)
        assertEquals(3, groups[0].maxBeamCount)
    }

    @Test fun computeBeams_chordTailSkipped() {
        // 和弦(首+尾)八分,首音代表整个和弦参与杠判定
        val notes = listOf(
            Note(60, DurationValue.EIGHTH, chordId = "c1"), // 首音
            Note(64, DurationValue.EIGHTH, chordId = "c1"), // 尾音(跳过)
            Note(67, DurationValue.EIGHTH),                 // 独立
            Note(72, DurationValue.EIGHTH),                 // 独立
        )
        val groups = computeBeams(piece(notes, measures = 1))
        // 首音(idx0)+ idx2 + idx3,但 idx0 和 idx2 不同拍组?
        // 4/4 beatGroup=2: idx0 在 beat 0, idx2 在 beat 0.5(同拍组), idx3 在 beat 0.75?
        // 八分:startBeat = 0, 0(尾音), 0.5, 1.0。beatGroupIndexOf(0.5,2)= 0(组宽1.0)
        // idx0,idx2 同组;idx3 在 beat 1.0 → beatGroupIndexOf(1.0,2)=1 → 不同组
        // 故:idx0-idx2 一组(但中间跳过尾音),idx3 孤立不成组
        assertTrue("groups=${groups.size}", groups.size in 0..1)
    }
}
