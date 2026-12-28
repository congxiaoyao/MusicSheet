package com.musicsheet.tv.ui.practice.follow

import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.ui.practice.AbRange
import kotlin.math.abs

/** 需要按下的一个音(已排除休止和被延音线并掉的音) */
data class PlayableNote(
    val midi: Int,
    val hand: Char,
    val startBeat: Double,
    val endBeat: Double,
    val note: Note,
)

/** 跟弹的一步:同一拍位需要按下的所有音(双手模式合并左右手) */
data class FollowStep(val beat: Double, val notes: List<PlayableNote>) {
    val midis: Set<Int> = notes.map { it.midi }.toSet()
}

private const val GROUP_TOL = 1e-3

/**
 * 把可弹音符按拍位分组为步。
 * @param handFilter 'B' 双手 / 'R' 右手 / 'L' 左手
 * @param range AB 选区 [a, b);null 表示整曲
 */
fun buildFollowSteps(
    notes: List<PlayableNote>,
    handFilter: Char,
    range: AbRange?,
): List<FollowStep> {
    val filtered = notes.asSequence()
        .filter { handFilter == 'B' || it.hand == handFilter }
        .filter { n ->
            range == null || (n.startBeat >= range.a - GROUP_TOL && n.startBeat < range.b - GROUP_TOL)
        }
        .sortedBy { it.startBeat }
        .toList()

    val grouped = ArrayList<FollowStep>()
    val curNotes = ArrayList<PlayableNote>()
    var curBeat = 0.0
    for (n in filtered) {
        if (curNotes.isNotEmpty() && abs(n.startBeat - curBeat) <= GROUP_TOL) {
            curNotes.add(n)
        } else {
            if (curNotes.isNotEmpty()) {
                grouped.add(FollowStep(curBeat, curNotes.toList()))
                curNotes.clear()
            }
            curBeat = n.startBeat
            curNotes.add(n)
        }
    }
    if (curNotes.isNotEmpty()) grouped.add(FollowStep(curBeat, curNotes.toList()))
    return grouped
}
