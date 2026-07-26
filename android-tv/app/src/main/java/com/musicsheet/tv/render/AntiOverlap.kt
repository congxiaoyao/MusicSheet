package com.musicsheet.tv.render

import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.theory.resolvePitch
import com.musicsheet.tv.render.staff.Layout
import com.musicsheet.tv.render.staff.stepToY

// 谱表防重叠 —— 移植自 Web score-sheet.ts:191-221 noteHeadRects + staffOverlapGap
// #9 修正:用符头精确墨迹比例(HEAD_HALF_H_SS=0.49)替代几何估算(原 0.5ss),
//   且检查所有音符(treble 最低符头底 vs bass 最高符头顶),不再只看加线音。

// 符头墨迹比例(对齐 Web HEAD_HALF_W_SS/HEAD_HALF_H_SS)
private const val HEAD_HALF_W_SS = 0.58
private const val HEAD_HALF_H_SS = 0.49

private data class NoteHeadRect(val cx: Double, val cy: Double, val halfW: Double, val halfH: Double) {
    val top: Double get() = cy - halfH
    val bottom: Double get() = cy + halfH
}

/** 算某组所有音符的符头墨迹矩形(对齐 Web noteHeadRects :198-209)。休止符跳过。 */
private fun noteHeadRects(piece: Piece, layout: Layout): List<NoteHeadRect> {
    val ss = layout.staffSpace
    val halfW = HEAD_HALF_W_SS * ss
    val halfH = HEAD_HALF_H_SS * ss
    val out = mutableListOf<NoteHeadRect>()
    for (i in piece.notes.indices) {
        val note = piece.notes[i]
        if (note.midi == null) continue  // 休止符无符头
        if (i >= layout.noteX.size) continue
        val cx = layout.noteX[i]
        val step = resolvePitch(note.midi, piece.clef, piece.key, note.accidental).step
        val cy = layout.bottomLineY - step * ss / 2.0
        out.add(NoteHeadRect(cx, cy, halfW, halfH))
    }
    return out
}

/**
 * 计算防止 treble/bass 重叠所需的最小 gap(对齐 Web staffOverlapGap :213-221)。
 * 用符头精确墨迹:treble 最低符头底 vs bass 最高符头顶。
 *
 * @param defaultGap 默认间距(STAFF_GAP_SS*ss),防重叠结果不会小于此值
 * @return 实际需要的 gap(treble 五线底→bass 五线顶),= max(defaultGap, neededGap)
 */
fun computeAntiOverlapGap(
    treblePiece: Piece,
    bassPiece: Piece,
    trebleLayout: Layout,
    bassLayout: Layout,
    defaultGap: Double = 6.0,
): Double {
    val ss = trebleLayout.staffSpace
    val tRects = noteHeadRects(treblePiece, trebleLayout)
    val bRects = noteHeadRects(bassPiece, bassLayout)
    if (tRects.isEmpty() || bRects.isEmpty()) return defaultGap
    // treble 符头底相对 treble 五线底(bottomLineY)的下伸(正=超出五线底向 bass 方向)
    val tLowBot = tRects.maxOf { it.bottom }
    val trebleExtend = (tLowBot - trebleLayout.bottomLineY).coerceAtLeast(0.0)
    // bass 符头顶相对 bass 五线顶(staffTop)的上伸(正=超出五线顶向 treble 方向)
    val bHighTop = bRects.minOf { it.top }
    val bassExtend = (bassLayout.staffTop - bHighTop).coerceAtLeast(0.0)
    // 仅当有延伸时才需增大 gap(对齐 Web:重叠才加 gapPad,正常音域保持默认)
    if (trebleExtend <= 0.0 && bassExtend <= 0.0) return defaultGap
    val gapPad = 1.0 * ss  // 符头间最小安全间距 1ss(对齐 Web gapPad :623)
    val neededGap = trebleExtend + bassExtend + gapPad
    return maxOf(defaultGap, neededGap)
}
