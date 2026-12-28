package com.musicsheet.tv.ui.practice.follow

import com.musicsheet.tv.audio.SynthEngine
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.theory.KEYS
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.core.serialize.deserializeMeasure
import com.musicsheet.tv.core.serialize.deserializeMeta
import com.musicsheet.tv.ui.practice.controllers.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 真实曲谱核对:La La Land 60秒·61键版 的步数(双手 269 / 右手 229 / 左手 156)。 */
class FollowRealScoreTest {

    private fun findPieceDir(id: String): File {
        val candidates = listOf(
            File("../../store/pieces/$id"),
            File("../store/pieces/$id"),
            File("store/pieces/$id"),
            File("/home/cong/AgentProjects/MusicSheet/store/pieces/$id"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到曲谱目录 $id，尝试过: ${candidates.map { it.absolutePath }}")
    }

    private fun loadPlayableNotes(id: String): List<PlayableNote> {
        val dir = findPieceDir(id)
        val meta = deserializeMeta(File(dir, "manifest.json").readText())
        val measures = (1..meta.totalMeasures).map { i ->
            val name = "m%04d.json".format(i)
            deserializeMeasure(File(dir, name).readText())
        }
        val score = com.musicsheet.tv.core.model.Score(meta, measures)
        val trebleP = rangeToPiece(score, 0, meta.totalMeasures, ActiveStaff.TREBLE)
        val bassP = rangeToPiece(score, 0, meta.totalMeasures, ActiveStaff.BASS)
        val player = Player(SynthEngine())
        player.setScore(trebleP, bassP)
        return player.playableNotes()
    }

    @Test fun lalaland61_stepCounts() {
        val notes = loadPlayableNotes("p-my66r24g-c8u1")
        val both = buildFollowSteps(notes, 'B', null)
        val right = buildFollowSteps(notes, 'R', null)
        val left = buildFollowSteps(notes, 'L', null)
        assertEquals(269, both.size)
        assertEquals(229, right.size)
        assertEquals(156, left.size)
        // 所有可弹音都有合法区间
        assertTrue(notes.all { it.endBeat > it.startBeat })
    }

    @Test fun tieEndNoteExcludedAndStartExtended() {
        val tieStart = Note(60, DurationValue.QUARTER, tieStart = true)
        val tieEnd = Note(60, DurationValue.QUARTER, tieEnd = true)
        val rest = Note(null, DurationValue.QUARTER)
        val next = Note(62, DurationValue.QUARTER)
        val piece = Piece(
            key = KEYS[KeyName.C]!!,
            time = TimeSig(4, 4),
            measureCount = 1,
            treble = listOf(tieStart, tieEnd, rest, next),
            bass = emptyList(),
            activeStaff = ActiveStaff.TREBLE,
        )
        val player = Player(SynthEngine())
        player.setScore(piece, piece.copy(activeStaff = ActiveStaff.BASS))
        val notes = player.playableNotes()
        // 延音线后一个音(60 第二拍)被排除,休止符被排除;首音 endBeat 延长到 2.0
        assertEquals(listOf(60, 62), notes.map { it.midi })
        assertEquals(0.0, notes[0].startBeat, 1e-9)
        assertEquals(2.0, notes[0].endBeat, 1e-9)
    }
}
