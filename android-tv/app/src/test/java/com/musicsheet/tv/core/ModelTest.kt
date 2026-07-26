package com.musicsheet.tv.core

import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.BEAT_EPS
import com.musicsheet.tv.core.model.ChordRange
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.KeySig
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.core.model.chordGroups
import com.musicsheet.tv.core.model.durationBeats
import com.musicsheet.tv.core.model.isChordTail
import com.musicsheet.tv.core.model.measureOfBeat
import com.musicsheet.tv.core.model.noteStartBeats
import com.musicsheet.tv.core.model.noteValueBeats
import com.musicsheet.tv.core.model.snapBeat
import com.musicsheet.tv.core.model.totalBeats
import com.musicsheet.tv.core.model.totalBeatsBoth
import com.musicsheet.tv.core.model.totalBeatsOf
import com.musicsheet.tv.core.model.tupletGroups
import com.musicsheet.tv.core.theory.KEYS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ModelTest {

    private val keyC = KEYS[KeyName.C]!!
    private val time44 = TimeSig(4, 4)

    private fun piece(notes: List<Note>, activeStaff: ActiveStaff = ActiveStaff.TREBLE) = Piece(
        key = keyC, time = time44, measureCount = 2,
        treble = if (activeStaff == ActiveStaff.TREBLE) notes else emptyList(),
        bass = if (activeStaff == ActiveStaff.BASS) notes else emptyList(),
        activeStaff = activeStaff,
    )

    // ── 时值基础(types.ts) ──────────────────────────────────────

    @Test fun noteValueBeats_basic() {
        assertEquals(4.0, noteValueBeats(DurationValue.WHOLE, false), 0.0)
        assertEquals(1.0, noteValueBeats(DurationValue.QUARTER, false), 0.0)
        assertEquals(0.25, noteValueBeats(DurationValue.SIXTEENTH, false), 0.0)
    }

    @Test fun noteValueBeats_dotted() {
        assertEquals(3.0, noteValueBeats(DurationValue.HALF, true), 0.0)   // 2 × 1.5
        assertEquals(1.5, noteValueBeats(DurationValue.QUARTER, true), 0.0) // 1 × 1.5
    }

    @Test fun durationBeats_tuplet() {
        // 三连音八分 = 0.5 × 2/3 = 1/3
        val t = Note(60, DurationValue.EIGHTH, tuplet = com.musicsheet.tv.core.model.TupletInfo(3, 2, "g1"))
        assertEquals(1.0 / 3.0, durationBeats(t), BEAT_EPS)
    }

    @Test fun beatsPerBar_basic() {
        assertEquals(4.0, beatsPerBar(TimeSig(4, 4)), 0.0)
        assertEquals(3.0, beatsPerBar(TimeSig(6, 8)), 0.0)
    }

    // ── 浮点鲁棒(snapBeat / measureOfBeat) ────────────────────

    @Test fun snapBeat_nearGrid() {
        assertEquals(4.0, snapBeat(3.9999999, 4.0), 0.0)
        assertEquals(1.0, snapBeat(0.9999999, 1.0), 0.0)
        // 不接近网格的不变
        assertEquals(3.5, snapBeat(3.5, 4.0), 0.0)
    }

    @Test fun measureOfBeat_boundary() {
        // 恰填满小节(浮点误差)应归到下一小节
        assertEquals(1, measureOfBeat(3.9999999, 4.0))
        assertEquals(1, measureOfBeat(4.0, 4.0))
        assertEquals(0, measureOfBeat(3.5, 4.0))
    }

    // ── 和弦尾音(isChordTail / noteStartBeats) ─────────────────

    @Test fun isChordTail_chord() {
        val a = Note(60, DurationValue.QUARTER, chordId = "c1")
        val b = Note(64, DurationValue.QUARTER, chordId = "c1")
        assertTrue(isChordTail(b, a))
    }

    @Test fun isChordTail_notChord() {
        val a = Note(60, DurationValue.QUARTER, chordId = "c1")
        val b = Note(64, DurationValue.QUARTER) // 无 chordId
        assertEquals(false, isChordTail(b, a))
    }

    @Test fun noteStartBeats_simpleSequence() {
        // 4 个四分音符:0, 1, 2, 3
        val notes = List(4) { Note(60, DurationValue.QUARTER) }
        val starts = noteStartBeats(piece(notes))
        assertEquals(listOf(0.0, 1.0, 2.0, 3.0), starts)
    }

    @Test fun noteStartBeats_withChord() {
        // 四分 + 和弦(两音同 chordId)+ 四分
        val notes = listOf(
            Note(60, DurationValue.QUARTER),                            // 0
            Note(64, DurationValue.QUARTER, chordId = "c1"),            // 1(首音,start=1)
            Note(67, DurationValue.QUARTER, chordId = "c1"),            // 1(尾音,start=1)
            Note(72, DurationValue.QUARTER),                            // 2
        )
        val starts = noteStartBeats(piece(notes))
        assertEquals(listOf(0.0, 1.0, 1.0, 2.0), starts)
    }

    @Test fun noteStartBeats_mixedDurations() {
        // 附点二分(3)+ 四分(1):0, 3
        val notes = listOf(
            Note(60, DurationValue.HALF, dotted = true),
            Note(64, DurationValue.QUARTER),
        )
        assertEquals(listOf(0.0, 3.0), noteStartBeats(piece(notes)))
    }

    // ── totalBeats / totalBeatsOf / totalBeatsBoth ──────────────

    @Test fun totalBeats_simple() {
        val notes = List(4) { Note(60, DurationValue.QUARTER) }
        assertEquals(4.0, totalBeats(piece(notes)), BEAT_EPS)
    }

    @Test fun totalBeats_chordTailNotCounted() {
        // 四分(1) + 和弦首音(1) + 和弦尾音(0,与首音同时) + 四分(1) = 3 拍
        val notes = listOf(
            Note(60, DurationValue.QUARTER),
            Note(64, DurationValue.QUARTER, chordId = "c1"), // 首音占 1 拍
            Note(67, DurationValue.QUARTER, chordId = "c1"), // 尾音不占时
            Note(72, DurationValue.QUARTER),
        )
        assertEquals(3.0, totalBeats(piece(notes)), BEAT_EPS)
    }

    @Test fun totalBeatsBoth_maxOfStaffs() {
        val treble = listOf(Note(60, DurationValue.QUARTER))
        val bass = listOf(Note(48, DurationValue.WHOLE))
        val p = Piece(keyC, time44, 2, treble, bass)
        assertEquals(4.0, totalBeatsBoth(p), BEAT_EPS)
    }

    // ── 连音组 / 和弦组扫描 ─────────────────────────────────────

    @Test fun chordGroups_scan() {
        val notes = listOf(
            Note(60, DurationValue.QUARTER, chordId = "c1"),
            Note(64, DurationValue.QUARTER, chordId = "c1"),
            Note(67, DurationValue.QUARTER), // 无 chordId
            Note(72, DurationValue.QUARTER, chordId = "c2"),
        )
        val groups = chordGroups(piece(notes))
        assertEquals(2, groups.size)
        assertEquals(ChordRange(0, 1, "c1"), groups[0])
        assertEquals(ChordRange(3, 3, "c2"), groups[1])
    }

    @Test fun tupletGroups_scan() {
        val t = com.musicsheet.tv.core.model.TupletInfo(3, 2, "g1")
        val notes = List(3) { Note(60, DurationValue.EIGHTH, tuplet = t) } + Note(60, DurationValue.QUARTER)
        val groups = tupletGroups(piece(notes))
        assertEquals(1, groups.size)
        assertEquals(0, groups[0].startIdx)
        assertEquals(2, groups[0].endIdx)
    }

    // ── rangeToPiece 固定容器(空小节占 bpb)──────────────────────

    @Test fun rangeToPiece_emptyMeasureOccupiesBeats() {
        // 构造:第1小节空,第2小节有1个四分(应在 beat 4 开始,不是 beat 0)
        val meta = com.musicsheet.tv.core.model.ScoreMeta(
            "t", "t", keyC, time44, 2, com.musicsheet.tv.core.model.ViewMode.GRAND, 0L
        )
        val score = com.musicsheet.tv.core.model.Score(
            meta,
            listOf(
                com.musicsheet.tv.core.model.MeasureData(emptyList(), emptyList()), // 空
                com.musicsheet.tv.core.model.MeasureData(listOf(Note(60, DurationValue.QUARTER)), emptyList()),
            ),
        )
        val p = com.musicsheet.tv.core.model.rangeToPiece(score, 0, 2, ActiveStaff.TREBLE)
        val starts = noteStartBeats(p)
        // 关键不变量:空小节占 bpb(4拍),第2小节的音从 beat 4 开始(不是 0)
        assertEquals(1, starts.size)
        assertTrue("空小节应占满 bpb,后续音前移到 beat 4,实际=${starts[0]}", abs(starts[0] - 4.0) < BEAT_EPS)
    }

    @Test fun rangeToPiece_clamp() {
        val meta = com.musicsheet.tv.core.model.ScoreMeta(
            "t", "t", keyC, time44, 4, com.musicsheet.tv.core.model.ViewMode.GRAND, 0L
        )
        val measures = List(4) { com.musicsheet.tv.core.model.MeasureData(listOf(Note(60, DurationValue.QUARTER)), emptyList()) }
        val score = com.musicsheet.tv.core.model.Score(meta, measures)
        // 从小节 2 取 10 个(超过末尾)→ realCount 应 clamp 到 2
        val p = com.musicsheet.tv.core.model.rangeToPiece(score, 2, 10, ActiveStaff.TREBLE)
        assertEquals(2, p.measureCount)
    }

    // ── noteToJianpu(首调) ─────────────────────────────────────

    @Test fun jianpu_cMajor() {
        val key = KEYS[KeyName.C]!!
        // C4(midi 60)= do = 数字1,无点
        val g1 = com.musicsheet.tv.core.theory.noteToJianpu(Note(60, DurationValue.QUARTER), key)!!
        assertEquals(1, g1.digit)
        assertEquals(0, g1.octaveDots)
        // G4(midi 67)= sol = 数字5
        val g5 = com.musicsheet.tv.core.theory.noteToJianpu(Note(67, DurationValue.QUARTER), key)!!
        assertEquals(5, g5.digit)
        assertEquals(0, g5.octaveDots)
    }

    @Test fun jianpu_octaveDots() {
        val key = KEYS[KeyName.C]!!
        // C5(midi 72)= 高八度 do,1 个上点
        val g = com.musicsheet.tv.core.theory.noteToJianpu(Note(72, DurationValue.QUARTER), key)!!
        assertEquals(1, g.digit)
        assertEquals(1, g.octaveDots)
        // C3(midi 48)= 低八度 do,1 个下点
        val gLo = com.musicsheet.tv.core.theory.noteToJianpu(Note(48, DurationValue.QUARTER), key)!!
        assertEquals(1, gLo.digit)
        assertEquals(-1, gLo.octaveDots)
    }

    @Test fun jianpu_gMajor() {
        val key = KEYS[KeyName.G]!!
        // G 大调:G4(midi 67)= 主音 = 数字1
        val g = com.musicsheet.tv.core.theory.noteToJianpu(Note(67, DurationValue.QUARTER), key)!!
        assertEquals(1, g.digit)
        assertEquals(0, g.octaveDots)
    }

    @Test fun jianpu_rest() {
        val key = KEYS[KeyName.C]!!
        val g = com.musicsheet.tv.core.theory.noteToJianpu(Note(null, DurationValue.QUARTER), key)!!
        assertEquals(0, g.digit)
    }

    // ── 序列化(读真实 fixture) ─────────────────────────────────

    @Test fun deserializeMeasure_realFixture() {
        val text = loadFixture("p-mrjlw9de-8qjt/m0001.json")
        val m = com.musicsheet.tv.core.serialize.deserializeMeasure(text)
        assertTrue(m.treble.isNotEmpty())
        assertTrue(m.treble.any { it.chordId != null }) // 含和弦
    }

    @Test fun deserializeMeta_realFixture() {
        val text = loadFixture("p-mr7gypmw-sk1x/manifest.json")
        val meta = com.musicsheet.tv.core.serialize.deserializeMeta(text)
        assertEquals("p-mr7gypmw-sk1x", meta.id)
        assertEquals(13, meta.totalMeasures)
        assertEquals(KeyName.A_FLAT, meta.key.name)
    }

    @Test fun rangeToPiece_realFixture_abMajor() {
        // 用 Ab 大调密集曲谱验证:读 manifest + 所有 measure,rangeToPiece 后 beat 表正确
        val meta = com.musicsheet.tv.core.serialize.deserializeMeta(loadFixture("p-mr7gypmw-sk1x/manifest.json"))
        val measures = (1..meta.totalMeasures).map { idx ->
            val name = "m" + idx.toString().padStart(4, '0') + ".json"
            com.musicsheet.tv.core.serialize.deserializeMeasure(loadFixture("p-mr7gypmw-sk1x/$name"))
        }
        val score = com.musicsheet.tv.core.model.Score(meta, measures)
        val p = com.musicsheet.tv.core.model.rangeToPiece(score, 0, meta.totalMeasures, ActiveStaff.TREBLE)
        val starts = noteStartBeats(p)
        // 第一个音从 beat 0 开始
        assertTrue(starts.isNotEmpty())
        assertEquals(0.0, starts[0], BEAT_EPS)
        // 总拍数应该是 totalMeasures × bpb(13 × 4 = 52)附近
        assertTrue("totalBeats=${totalBeats(p)}", totalBeats(p) <= 52.0 + BEAT_EPS)
    }

    private fun loadFixture(path: String): String {
        val cls = javaClass.classLoader!!
        val res = cls.getResourceAsStream("fixtures/$path")
            ?: throw IllegalStateException("fixture not found: $path")
        return res.bufferedReader().use { it.readText() }
    }
}
