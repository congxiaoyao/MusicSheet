package com.musicsheet.tv.render.jianpu

import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.chordGroups
import com.musicsheet.tv.core.model.durationBeats
import com.musicsheet.tv.core.model.isChordTail
import com.musicsheet.tv.core.model.noteStartBeats
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.core.model.tupletGroups
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.theory.noteToJianpu
import com.musicsheet.tv.render.staff.DrawOp
import com.musicsheet.tv.render.staff.Layout
import com.musicsheet.tv.render.staff.INK
import com.musicsheet.tv.render.staff.TextAnchor

// 简谱渲染 —— 移植自 Web jianpu.ts
// 字体用衬线体(Bravura 数字字形是音乐符号,不适合)。首调(movable-do):1 = 调主音。
// TV 版做基础版:数字 + 八度点 + 临时记号 + 减时线/短横/附点(用于 both 模式的数字 mnemonic band)。

private const val DIGIT_FS = 26.0

/** 渲染简谱 DrawOp 列表(与五线谱共享同一 Layout 的 x 坐标) */
fun renderJianpu(piece: Piece, layout: Layout): List<DrawOp> {
    val ops = mutableListOf<DrawOp>()
    val ss = layout.staffSpace
    val baseline = layout.jianpuBaseline
    val bpb = beatsPerBar(piece.time)

    // 小节线(淡竖线,与五线谱小节线对齐)
    for (i in 1 until layout.barLines.size) {
        val x = if (i == layout.barLines.size - 1) layout.contentRight else layout.barLines[i]
        ops.add(DrawOp.Line(x, layout.jianpuTop, x, layout.jianpuBottom, 0xFF94A3B8.toInt(), ss * 0.08))
    }

    // 按时隙分组渲染(和弦成员同 x,纵排)
    val notes = piece.notes
    val starts = noteStartBeats(piece)
    val slots = mutableListOf<List<Int>>()   // 收集时隙,供 tie 配对用(对齐 jianpu.ts:232)
    var i = 0
    while (i < notes.size) {
        val note = notes[i]
        val cid = note.chordId
        val grp = if (cid != null) {
            val g = mutableListOf(i)
            var j = i + 1
            while (j < notes.size && notes[j].chordId == cid) { g.add(j); j++ }
            g to j
        } else {
            listOf(i) to (i + 1)
        }
        val idxs = grp.first
        val nextI = grp.second
        slots.add(idxs)

        // 该时隙的 x(取首音的 noteX)
        val x = layout.noteX[idxs.first()]
        val slotW = layout.noteSlotW[idxs.first()]
        renderSlot(notes, idxs, piece, x, slotW, baseline, ops, ss)

        i = nextI
    }

    // 连音线(tie)+ 连音组(tuplet)——对齐 jianpu.ts:230-267。
    // 仅纯简谱档画(renderJianpu);both 数字带不画(对齐 renderDigitBand 无 tie/tuplet)。
    renderJianpuTies(notes, slots, layout, baseline, ops)
    renderJianpuTuplets(piece, layout, baseline, ops)

    return ops
}

/** 简谱连音线:相邻时隙间,前位 tieStart 与后位同 midi 的 tieEnd 画上凸弧(对齐 jianpu.ts:230-252) */
private fun renderJianpuTies(
    notes: List<Note>, slots: List<List<Int>>,
    layout: Layout, baseline: Double, ops: MutableList<DrawOp>,
) {
    val numHalfW = 7.0
    val tieY = baseline - 13
    for (si in 0 until slots.size - 1) {
        val front = slots[si]
        val back = slots[si + 1]
        for (ai in front) {
            val a = notes[ai]
            if (!a.tieStart || a.midi == null) continue
            val bi = back.find { notes[it].tieEnd && notes[it].midi == a.midi } ?: continue
            val prevX = layout.noteX[ai]
            val curX = layout.noteX[bi]
            val xa = prevX + numHalfW + 1
            val xb = curX - numHalfW - 1
            val mx = (xa + xb) / 2
            val my = tieY - 6
            ops.add(DrawOp.Path("M $xa $tieY Q $mx $my $xb $tieY", INK, 1.3))
        }
    }
}

/** 简谱连音组:数字(actual) + 上凸弧(对齐 jianpu.ts:254-267) */
private fun renderJianpuTuplets(
    piece: Piece, layout: Layout, baseline: Double, ops: MutableList<DrawOp>,
) {
    for (g in tupletGroups(piece)) {
        val x1 = layout.noteX[g.startIdx] - 6
        val x2 = layout.noteX[g.endIdx] + 6
        val mx = (x1 + x2) / 2
        val numY = baseline - 28
        val arcY = baseline - 20
        ops.add(DrawOp.Text(g.actual.toString(), mx, numY, DIGIT_FS * 0.7, INK))
        val my = arcY - 5
        ops.add(DrawOp.Path("M $x1 $arcY Q $mx $my $x2 $arcY", INK, 1.2))
    }
}

private fun renderSlot(
    notes: List<Note>, idxs: List<Int>, piece: Piece,
    x: Double, slotW: Double, baseline: Double,
    ops: MutableList<DrawOp>, ss: Double,
) {
    // 单音:居中在 baseline。和弦:按 midi 升序,高音在上(负 y 偏移)
    val sorted = if (idxs.size > 1) idxs.sortedByDescending { notes[it].midi } else idxs
    val voiceGap = DIGIT_FS * 0.9
    val startY = if (idxs.size > 1) baseline - (idxs.size - 1) * voiceGap / 2 else baseline

    for ((vi, idx) in sorted.withIndex()) {
        val note = notes[idx]
        val y = startY + vi * voiceGap
        val jp = noteToJianpu(note, piece.key) ?: continue

        // 临时记号(数字左侧)
        if (jp.accidental != null) {
            val accStr = when (jp.accidental) {
                com.musicsheet.tv.core.model.Accidental.SHARP -> "♯"
                com.musicsheet.tv.core.model.Accidental.FLAT -> "♭"
                else -> "♮"
            }
            ops.add(DrawOp.Text(accStr, x - slotW * 0.28, y, DIGIT_FS * 0.8, INK))
        }

        // 数字(休止 = 0)
        ops.add(DrawOp.Text(jp.digit.toString(), x, y, DIGIT_FS, INK))

        // 八度点(正=上方,负=下方)
        val dotR = 2.2
        val dotGap = 6.0
        val dots = jp.octaveDots
        if (dots > 0) {
            for (d in 0 until dots) {
                val dy = y - DIGIT_FS * 0.72 - 6 - d * dotGap
                ops.add(DrawOp.Circle(x, dy, dotR, INK))
            }
        } else if (dots < 0) {
            for (d in 0 until -dots) {
                val dy = y + DIGIT_FS * 0.28 + 6 + d * dotGap
                ops.add(DrawOp.Circle(x, dy, dotR, INK))
            }
        }
    }

    // 时值修饰(画在时隙底部,取首音时值)
    val firstNote = notes[idxs.first()]
    drawDurationModifier(firstNote, x, slotW, baseline, ops, ss)
}

/** 减时线(< 四分)/ 短横(> 四分)/ 附点 */
private fun drawDurationModifier(
    note: Note, x: Double, slotW: Double, baseline: Double,
    ops: MutableList<DrawOp>, ss: Double,
) {
    val belowY = baseline + DIGIT_FS * 0.55
    val underlineCount = when (note.duration) {
        DurationValue.EIGHTH -> 1
        DurationValue.SIXTEENTH -> 2
        DurationValue.THIRTYSECOND -> 3
        else -> 0
    }
    val dashCount = when (note.duration) {
        DurationValue.WHOLE -> 3
        DurationValue.HALF -> 1
        else -> 0
    }

    // 减时线
    for (u in 0 until underlineCount) {
        val y = belowY + u * 5.0
        val lw = slotW * 0.5
        ops.add(DrawOp.Line(x - lw / 2, y, x + lw / 2, y, INK, 1.6))
    }
    // 短横
    for (d in 0 until dashCount) {
        val y = baseline + (d - 1) * 4.0
        val lw = slotW * 0.5
        ops.add(DrawOp.Line(x - lw / 2, y, x + lw / 2, y, INK, 1.6))
    }
    // 附点
    if (note.dotted) {
        ops.add(DrawOp.Circle(x + slotW * 0.3, baseline, 2.0, INK))
    }
}
