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

class AntiOverlapTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

    private fun piece(notes: List<Note>, staff: ActiveStaff) = Piece(
        key = keyC, time = time44, measureCount = 1,
        treble = if (staff == ActiveStaff.TREBLE) notes else emptyList(),
        bass = if (staff == ActiveStaff.BASS) notes else emptyList(),
        activeStaff = staff,
    )

    @Test fun noOverlap_normalRange() {
        // treble 中高音区(C5-G5),bass 中低音区(C3-G3):音域不重叠,gap 应 = 默认
        val treble = piece(listOf(Note(72, DurationValue.QUARTER), Note(76, DurationValue.QUARTER), Note(79, DurationValue.QUARTER)), ActiveStaff.TREBLE)
        val bass = piece(listOf(Note(48, DurationValue.QUARTER), Note(52, DurationValue.QUARTER), Note(55, DurationValue.QUARTER)), ActiveStaff.BASS)
        val trebleLayout = computeLayout(treble, 1056.0, STAFF_TOP_PRACTICE)
        val bassLayout = computeLayout(bass, 1056.0, STAFF_TOP_PRACTICE)
        val gap = computeAntiOverlapGap(treble, bass, trebleLayout, bassLayout, 6.0)
        // 正常音域不重叠,gap 应接近默认
        assertTrue("正常音域 gap=$gap 应接近默认 6.0", gap <= 6.0 + 0.01)
    }

    @Test fun overlap_extremeBassHighTreble() {
        // treble 极低音(C2=36,很多下加线) + bass 极高音(C4=60):音域接近,gap 应增大
        val treble = piece(listOf(Note(36, DurationValue.WHOLE)), ActiveStaff.TREBLE)
        val bass = piece(listOf(Note(60, DurationValue.WHOLE)), ActiveStaff.BASS)
        val trebleLayout = computeLayout(treble, 1056.0, STAFF_TOP_PRACTICE)
        val bassLayout = computeLayout(bass, 1056.0, STAFF_TOP_PRACTICE)
        val gap = computeAntiOverlapGap(treble, bass, trebleLayout, bassLayout, 6.0)
        // 极端音域会增大 gap
        assertTrue("极端音域 gap=$gap 应 >= 默认 6.0", gap >= 6.0)
    }

    @Test fun emptyNotes_defaultGap() {
        // 无音符:gap 应 = 默认
        val treble = piece(emptyList(), ActiveStaff.TREBLE)
        val bass = piece(emptyList(), ActiveStaff.BASS)
        val trebleLayout = computeLayout(treble, 1056.0, STAFF_TOP_PRACTICE)
        val bassLayout = computeLayout(bass, 1056.0, STAFF_TOP_PRACTICE)
        val gap = computeAntiOverlapGap(treble, bass, trebleLayout, bassLayout, 6.0)
        assertTrue("空音符 gap=$gap 应 = 默认 6.0", gap <= 6.0 + 0.01)
    }
}
