package com.musicsheet.tv.render.staff

import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.beatGroupIndexOf
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.core.model.isChordTail
import com.musicsheet.tv.core.model.noteStartBeats

// 连梁(beaming)分组算法 —— 移植自 Web beam.ts
// 纯函数,扫描 notes 输出 BeamGroup[],供渲染层消费。

/** 连梁组 */
data class BeamGroup(
    val startIdx: Int,   // 组内首音符索引(含)
    val endIdx: Int,     // 组内末音符索引(含)
    val maxBeamCount: Int, // 组内最大梁容量(1=八分单梁 / 2=十六分双梁 / 3=三十二分三梁)
)

/** 每个音符的「梁容量」。不参与的时值返回 0 */
fun beamCountForNote(duration: DurationValue): Int = when (duration) {
    DurationValue.EIGHTH -> 1
    DurationValue.SIXTEENTH -> 2
    DurationValue.THIRTYSECOND -> 3
    else -> 0
}

/** 每拍(或复合拍的每组)包含几个八分音符 */
private fun beatGroupSize(piece: Piece): Int {
    // 八分为单位的拍子(分母 8):3 个八分一组(附点四分拍)
    return if (piece.time.den == 8) 3 else 2
}

/** 时值 → 八分音符数(不含附点)。whole/half/quarter 返回 -1 */
private fun eighthCount(duration: DurationValue): Double = when (duration) {
    DurationValue.EIGHTH -> 1.0
    DurationValue.SIXTEENTH -> 0.5
    DurationValue.THIRTYSECOND -> 0.25
    else -> -1.0
}

/** 小节线拍数位置:0, bpb, 2*bpb, ..., measureCount*bpb */
private fun barLineBeats(piece: Piece): List<Double> {
    val bpb = beatsPerBar(piece.time)
    return List(piece.measureCount + 1) { bpb * it }
}

/**
 * 扫描音符数组,产出连梁分组。单音符不成组(至少 2 个相邻候选)。
 * 移植自 computeBeams(beam.ts:58-135)。
 */
fun computeBeams(piece: Piece): List<BeamGroup> {
    val notes = piece.notes
    val groups = mutableListOf<BeamGroup>()
    val starts = noteStartBeats(piece)
    val bars = barLineBeats(piece)
    val beatGroup = beatGroupSize(piece)

    var groupStart = -1
    var groupMaxCount = 0
    var groupBeatOrigin = -1

    fun closeGroup(endIdxExclusive: Int) {
        if (groupStart >= 0 && endIdxExclusive - groupStart >= 2 && groupMaxCount > 0) {
            groups.add(BeamGroup(groupStart, endIdxExclusive - 1, groupMaxCount))
        }
        groupStart = -1; groupMaxCount = 0; groupBeatOrigin = -1
    }

    for (i in notes.indices) {
        val note = notes[i]
        // 和弦尾音透明跳过
        if (isChordTail(note, if (i > 0) notes[i - 1] else null)) continue
        val isRest = note.midi == null
        val eighths = eighthCount(note.duration)
        val canBeam = !isRest && eighths >= 0

        if (!canBeam) { closeGroup(i); continue }

        val startBeat = starts[i]
        val thisGroupIdx = beatGroupIndexOf(startBeat, beatGroup)

        if (groupStart < 0) {
            groupStart = i
            groupMaxCount = beamCountForNote(note.duration)
            groupBeatOrigin = thisGroupIdx
            continue
        }

        val sameBeatGroup = thisGroupIdx == groupBeatOrigin
        // 连音组强制同组连梁
        val prevTupletId = notes[i - 1].tuplet?.groupId
        val thisTupletId = note.tuplet?.groupId
        val sameTuplet = prevTupletId != null && thisTupletId != null && prevTupletId == thisTupletId
        // 跨小节判定
        val prevBeat = starts[i - 1]
        val crossesBar = bars.any { prevBeat < it - 1e-6 && startBeat >= it - 1e-6 }

        if ((sameBeatGroup || sameTuplet) && !crossesBar) {
            groupMaxCount = maxOf(groupMaxCount, beamCountForNote(note.duration))
        } else {
            closeGroup(i)
            groupStart = i
            groupMaxCount = beamCountForNote(note.duration)
            groupBeatOrigin = thisGroupIdx
        }
    }
    closeGroup(notes.size)
    return groups
}
