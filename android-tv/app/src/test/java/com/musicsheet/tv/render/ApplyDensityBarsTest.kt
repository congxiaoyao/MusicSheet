package com.musicsheet.tv.render

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.theory.KEYS
import com.musicsheet.tv.render.staff.STAFF_TOP_PRACTICE
import com.musicsheet.tv.render.staff.computeLayout
import org.junit.Assert.assertTrue
import org.junit.Test

// applyDensityBars 测试 —— 验证密度分配:不同 idealWidths 的小节分到不同宽度(非等分)。
// 对齐 Web score-sheet.ts:234-260。
class ApplyDensityBarsTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

    private fun piece(notesPerMeasure: List<List<Note>>, staff: ActiveStaff, measures: Int): Piece {
        val notes = (0 until measures).flatMap { mi ->
            val src = notesPerMeasure[mi % notesPerMeasure.size]
            src
        }
        return Piece(key = keyC, time = time44, measureCount = measures,
            treble = if (staff == ActiveStaff.TREBLE) notes else emptyList(),
            bass = if (staff == ActiveStaff.BASS) notes else emptyList(),
            activeStaff = staff)
    }

    @Test fun densityBars_notEqualWidth_when_idealWidthsDiffer() {
        // 2 小节:第1小节4音,第2小节8音(更密)。idealWidths 应让第2小节更宽。
        val m1 = listOf(Note(60, DurationValue.QUARTER), Note(62, DurationValue.QUARTER),
            Note(64, DurationValue.QUARTER), Note(65, DurationValue.QUARTER))
        val m2 = List(8) { Note(60 + it, DurationValue.EIGHTH) }
        val p = piece(listOf(m1, m2), ActiveStaff.TREBLE, 2)
        val layout = computeLayout(p, 1056.0, STAFF_TOP_PRACTICE)
        // idealWidths:第1小节音少(idealW 小),第2小节音多(idealW 大)
        val idealWidths = listOf(100.0 + 4 * 12.0, 100.0 + 8 * 12.0)
        val result = applyDensityBars(p, layout, idealWidths)
        val barW1 = result.barLines[1] - result.barLines[0]
        val barW2 = result.barLines[2] - result.barLines[1]
        assertTrue("音密小节应更宽: barW2=$barW2 > barW1=$barW1", barW2 > barW1)
        assertTrue("比例应≈ idealWidths 比: barW2/barW1=${barW2/barW1} ≈ ${idealWidths[1]/idealWidths[0]}",
            Math.abs(barW2 / barW1 - idealWidths[1] / idealWidths[0]) < 0.05)
    }

    @Test fun densityBars_equalWidth_when_idealWidthsEqual() {
        // 2 小节音数相同 → 等宽
        val m = listOf(Note(60, DurationValue.QUARTER), Note(62, DurationValue.QUARTER),
            Note(64, DurationValue.QUARTER), Note(65, DurationValue.QUARTER))
        val p = piece(listOf(m), ActiveStaff.TREBLE, 2)
        val layout = computeLayout(p, 1056.0, STAFF_TOP_PRACTICE)
        val idealWidths = listOf(148.0, 148.0)
        val result = applyDensityBars(p, layout, idealWidths)
        val barW1 = result.barLines[1] - result.barLines[0]
        val barW2 = result.barLines[2] - result.barLines[1]
        assertTrue("相同 idealWidths 应等宽: $barW1 ≈ $barW2", Math.abs(barW1 - barW2) < 1.0)
    }

    @Test fun densityBars_noteXWithinBarBounds() {
        val m1 = listOf(Note(60, DurationValue.QUARTER), Note(62, DurationValue.QUARTER),
            Note(64, DurationValue.QUARTER), Note(65, DurationValue.QUARTER))
        val m2 = List(8) { Note(67 + it, DurationValue.EIGHTH) }
        val p = piece(listOf(m1, m2), ActiveStaff.TREBLE, 2)
        val layout = computeLayout(p, 1056.0, STAFF_TOP_PRACTICE)
        val idealWidths = listOf(148.0, 196.0)
        val result = applyDensityBars(p, layout, idealWidths)
        // 所有 noteX 应在对应小节范围内
        val bpb = 4.0
        val starts = com.musicsheet.tv.core.model.noteStartBeats(p)
        for (i in p.notes.indices) {
            val barIdx = com.musicsheet.tv.core.model.measureOfBeat(starts[i], bpb).coerceIn(0, 1)
            val bl = result.barLines[barIdx]
            val br = result.barLines[barIdx + 1]
            val x = result.noteX[i]
            assertTrue("noteX[$i]=$x 应在小节$barIdx 范围[$bl,$br]", x >= bl - 1 && x <= br + 1)
        }
    }
}
