package com.musicsheet.tv.render.staff

import com.musicsheet.tv.core.model.Accidental
import com.musicsheet.tv.core.model.Clef
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.chordGroups
import com.musicsheet.tv.core.model.isChordTail
import com.musicsheet.tv.core.model.tupletGroups
import com.musicsheet.tv.core.theory.resolvePitch
import com.musicsheet.tv.render.glyph.Glyph
import com.musicsheet.tv.render.glyph.advanceSS

// 五线谱渲染器 —— 移植自 Web staff.ts
// 输出 DrawOp 列表(中间表示),由 Canvas 绘制层执行。
// 渲染顺序对齐 renderStaffSVG:谱表线→谱号→调号→拍号→小节线→杠号→和和弦杆→音符→连结→连音

/** 调号升降号在谱表上的 step 位置表(字母索引 → step) */
private val TREBLE_SHARP = mapOf(3 to 8, 0 to 5, 4 to 9, 1 to 6, 5 to 3, 2 to 7, 6 to 4)
private val TREBLE_FLAT = mapOf(6 to 4, 2 to 7, 5 to 3, 1 to 6, 4 to 8, 0 to 5, 3 to 1)
private val BASS_SHARP = mapOf(3 to 6, 0 to 3, 4 to 7, 1 to 4, 5 to 8, 2 to 5, 6 to 2)
private val BASS_FLAT = mapOf(6 to 2, 2 to 5, 5 to 1, 1 to 4, 4 to 0, 0 to 3, 3 to 6)

/** 谱表行渲染输入 */
data class StaffRenderInput(
    val piece: Piece,
    val layout: Layout,
    val suppressBarLines: Boolean = false,
    /** 高亮的音符索引集合(playing 态) */
    val highlightIndices: Set<Int> = emptySet(),
)

/** 杠号上下文(每个音符的杆方向与杆端 y) */
data class BeamCtx(val stemDir: StemDir, val stemEndY: Double, val hasStem: Boolean = true)
enum class StemDir { UP, DOWN }

/** 渲染单系统五线谱,返回 DrawOp 列表 */
fun renderStaff(input: StaffRenderInput): List<DrawOp> {
    val ops = mutableListOf<DrawOp>()
    val piece = input.piece
    val layout = input.layout
    val fs = layout.fontSize
    val ss = layout.staffSpace
    val clef = piece.clef
    val highlight = input.highlightIndices

    fun sy(step: Int) = stepToY(step, layout.bottomLineY, ss)
    fun isHighlighted(idx: Int) = idx in highlight

    // 1. 谱表 5 线
    for (i in 0..4) {
        val y = layout.staffTop + i * ss
        ops.add(DrawOp.Line(layout.staffLeftX, y, layout.contentRight, y, INK, W_STAFF * ss))
    }

    // 2. 谱号
    when (clef) {
        Clef.TREBLE -> ops.add(DrawOp.Glyph(Glyph.G_CLEF, layout.clefX, sy(2), fs, INK))
        Clef.BASS -> ops.add(DrawOp.Glyph(Glyph.F_CLEF, layout.clefX, sy(6) + ss * 1.13, fs, INK))
    }

    // 3. 调号
    if (layout.hasKey) {
        val keyFs = fs * 0.7
        val isSharp = piece.key.sharps.isNotEmpty()
        val letters = if (isSharp) piece.key.sharps else piece.key.flats
        val table = when {
            clef == Clef.TREBLE && isSharp -> TREBLE_SHARP
            clef == Clef.TREBLE -> TREBLE_FLAT
            isSharp -> BASS_SHARP
            else -> BASS_FLAT
        }
        val accGlyph = if (isSharp) Glyph.ACCIDENTAL_SHARP else Glyph.ACCIDENTAL_FLAT
        val off = if (isSharp) 0.0 else 0.15
        var x = layout.keyStartX
        for (letter in letters) {
            val step = table[letter] ?: 4
            ops.add(DrawOp.Glyph(accGlyph, x, sy(step) + off * ss, keyFs, INK))
            x += ss * 0.95
        }
    }

    // 4. 拍号
    val midY = sy(4)
    ops.add(DrawOp.Glyph(Glyph.timeSig(piece.time.num), layout.timeSigX, midY - ss, fs, INK))
    ops.add(DrawOp.Glyph(Glyph.timeSig(piece.time.den), layout.timeSigX, midY + ss, fs, INK))

    // 5. 小节线
    if (!input.suppressBarLines) {
        val barTop = layout.staffTop - W_STAFF * ss / 2
        val barBot = layout.staffBottom + W_STAFF * ss / 2
        // 起始线
        ops.add(DrawOp.Line(layout.staffLeftX, barTop, layout.staffLeftX, barBot, INK, W_BARLINE * ss))
        // 中间线 + 终止双线
        for (i in 1 until layout.barLines.size) {
            val isLast = i == layout.barLines.size - 1
            val x = if (isLast) layout.contentRight else layout.barLines[i]
            val w = if (isLast) W_BARLINE_FINAL * ss else W_BARLINE * ss
            ops.add(DrawOp.Line(x, barTop, x, barBot, INK, w))
            if (isLast) {
                ops.add(DrawOp.Line(x - 0.75 * ss, barTop, x - 0.75 * ss, barBot, INK, W_BARLINE * ss))
            }
        }
    }

    // 6. 杠号(计算 + 绘制)
    val beamCtxMap = computeAndRenderBeams(piece, layout, ops, highlight)

    // 7. 和和弦杆(非杠号和弦)
    val chordStemHandled = mutableSetOf<Int>()
    renderChordStems(piece, layout, ops, beamCtxMap, chordStemHandled, highlight)

    // 8. 每个音符
    for (i in piece.notes.indices) {
        renderNote(piece.notes[i], i, piece, layout, ops, beamCtxMap, chordStemHandled, highlight)
    }

    // 9. 连结
    renderTies(piece, layout, ops)

    // 10. 连音
    renderTuplets(piece, layout, ops, beamCtxMap)

    return ops
}

// ── 音符渲染(staff.ts:266-363) ──────────────────────────────────

private fun renderNote(
    note: Note, noteIdx: Int, piece: Piece, layout: Layout,
    ops: MutableList<DrawOp>, beamCtxMap: Map<Int, BeamCtx>,
    chordStemHandled: Set<Int>, highlight: Set<Int>,
) {
    val fs = layout.fontSize
    val ss = layout.staffSpace
    val x = layout.noteX[noteIdx]
    val fill = if (noteIdx in highlight) ACCENT else INK

    // 休止符
    if (note.midi == null) {
        val midY = stepToY(4, layout.bottomLineY, ss)
        val line4Y = stepToY(6, layout.bottomLineY, ss)
        val (glyph, baseY) = when (note.duration) {
            DurationValue.WHOLE -> Glyph.REST_WHOLE to line4Y
            DurationValue.HALF -> Glyph.REST_HALF to (line4Y + ss * 0.5)
            DurationValue.QUARTER -> Glyph.REST_QUARTER to midY
            else -> (when (note.duration) {
                DurationValue.EIGHTH -> Glyph.REST_8TH
                DurationValue.SIXTEENTH -> Glyph.REST_16TH
                DurationValue.THIRTYSECOND -> Glyph.REST_32ND
                else -> Glyph.REST_QUARTER
            }) to (midY + ss * 0.3)
        }
        ops.add(DrawOp.Glyph(glyph, x, baseY, fs, fill))
        return
    }

    // 音符
    val pitch = resolvePitch(note.midi, piece.clef, piece.key, note.accidental)
    val step = pitch.step
    val y = stepToY(step, layout.bottomLineY, ss)
    val isWhole = note.duration == DurationValue.WHOLE
    val headHalfW = headInkHalfW(isWhole, ss)

    // 加线(step>8 上加,step<0 下加,每 2 步一线)
    if (step > 8) {
        var st = 10
        while (st <= step) {
            val ly = stepToY(st, layout.bottomLineY, ss)
            ops.add(DrawOp.Line(x - ss * 1.15, ly, x + ss * 1.15, ly, INK, W_LEDGER * ss))
            st += 2
        }
    } else if (step < 0) {
        var st = -2
        while (st >= step) {
            val ly = stepToY(st, layout.bottomLineY, ss)
            ops.add(DrawOp.Line(x - ss * 1.15, ly, x + ss * 1.15, ly, INK, W_LEDGER * ss))
            st -= 2
        }
    }

    // 临时记号
    if (pitch.accidental != null) {
        val accGlyph = when (pitch.accidental) {
            Accidental.SHARP -> Glyph.ACCIDENTAL_SHARP
            Accidental.FLAT -> Glyph.ACCIDENTAL_FLAT
            Accidental.NATURAL -> Glyph.ACCIDENTAL_NATURAL
        }
        val accHalfW = (advanceSS(
            when (pitch.accidental) {
                Accidental.SHARP -> "accidentalSharp"
                Accidental.FLAT -> "accidentalFlat"
                Accidental.NATURAL -> "accidentalNatural"
            }
        ) / 2) * ss
        val accX = x - headHalfW - accHalfW - ss * 0.4
        ops.add(DrawOp.Glyph(accGlyph, accX, y, fs * 0.62, INK))
    }

    // 音符头
    val headGlyph = when (note.duration) {
        DurationValue.WHOLE -> Glyph.NOTEHEAD_WHOLE
        DurationValue.HALF -> Glyph.NOTEHEAD_HALF
        else -> Glyph.NOTEHEAD_BLACK
    }
    ops.add(DrawOp.Glyph(headGlyph, x, y, fs, fill))

    // 杆 + 旗
    val isChordTail = isChordTail(note, if (noteIdx > 0) piece.notes[noteIdx - 1] else null)
    val inBeam = noteIdx in beamCtxMap
    val drawStem = note.duration != DurationValue.WHOLE &&
        !(isChordTail && !inBeam) &&
        noteIdx !in chordStemHandled
    if (drawStem) {
        val stemInfo = if (inBeam) {
            val ctx = beamCtxMap[noteIdx]!!
            computeStemBeamed(step, x, headHalfW, ss, ctx, layout.bottomLineY)
        } else {
            computeStemStandalone(step, x, headHalfW, ss, layout.bottomLineY)
        }
        ops.add(DrawOp.Rect(stemInfo.stemX, stemInfo.stemTop, stemInfo.stemW,
            stemInfo.stemBot - stemInfo.stemTop, fill))
        // 旗(仅未杠号的八分及以下)
        if (!inBeam && note.duration in setOf(DurationValue.EIGHTH, DurationValue.SIXTEENTH, DurationValue.THIRTYSECOND)) {
            val flagGlyph = when (note.duration) {
                DurationValue.EIGHTH -> if (stemInfo.stemUp) Glyph.FLAG_8TH_UP else Glyph.FLAG_8TH_DOWN
                DurationValue.SIXTEENTH -> if (stemInfo.stemUp) Glyph.FLAG_16TH_UP else Glyph.FLAG_16TH_DOWN
                DurationValue.THIRTYSECOND -> if (stemInfo.stemUp) Glyph.FLAG_32ND_UP else Glyph.FLAG_32ND_DOWN
                else -> Glyph.FLAG_8TH_UP
            }
            val flagY = if (stemInfo.stemUp) stemInfo.stemTop else stemInfo.stemBot
            ops.add(DrawOp.Glyph(flagGlyph, stemInfo.stemX + stemInfo.stemW / 2, flagY, fs, fill, TextAnchor.START))
        }
    }

    // 附点
    if (note.dotted) {
        ops.add(DrawOp.Glyph(Glyph.AUGMENTATION_DOT, x + ss * 1.7, y, fs, fill))
    }
}

/** 杆几何(独立,非杠号) */
private data class StemInfo(
    val stemUp: Boolean, val stemX: Double, val stemW: Double,
    val stemTop: Double, val stemBot: Double,
)

private fun computeStemStandalone(step: Int, x: Double, headHalfW: Double, ss: Double, bottomLineY: Double): StemInfo {
    val stemUp = step <= 6
    val stemW = stemWidth(ss)
    val headY = stepToY(step, bottomLineY, ss)
    val tangentOff = HEAD_TANGENT_OFFSET * ss
    val stemLen = STEM_LEN * ss
    val stemX = if (stemUp) x + headHalfW - stemW else x - headHalfW
    return if (stemUp) {
        StemInfo(true, stemX, stemW, headY - tangentOff - stemLen, headY - tangentOff)
    } else {
        StemInfo(false, stemX, stemW, headY + tangentOff, headY + tangentOff + stemLen)
    }
}

private fun computeStemBeamed(step: Int, x: Double, headHalfW: Double, ss: Double, ctx: BeamCtx, bottomLineY: Double): StemInfo {
    val stemUp = ctx.stemDir == StemDir.UP
    val stemW = stemWidth(ss)
    val headY = stepToY(step, bottomLineY, ss)
    val tangentOff = HEAD_TANGENT_OFFSET * ss
    val stemX = if (stemUp) x + headHalfW - stemW else x - headHalfW
    return if (stemUp) {
        StemInfo(true, stemX, stemW, ctx.stemEndY, headY - tangentOff)
    } else {
        StemInfo(false, stemX, stemW, headY + tangentOff, ctx.stemEndY)
    }
}

// ── 和和弦杆(staff.ts:797-857) ──────────────────────────────────

private fun renderChordStems(
    piece: Piece, layout: Layout, ops: MutableList<DrawOp>,
    beamCtxMap: Map<Int, BeamCtx>, handled: MutableSet<Int>, highlight: Set<Int>,
) {
    val ss = layout.staffSpace
    val fs = layout.fontSize
    val stemW = stemWidth(ss)
    val headHalfW = headInkHalfW(false, ss)
    val stemLen = STEM_LEN * ss
    val tangentOff = HEAD_TANGENT_OFFSET * ss

    for (g in chordGroups(piece)) {
        val idxs = (g.startIdx..g.endIdx).filter {
            piece.notes[it].midi != null && piece.notes[it].duration != DurationValue.WHOLE && it !in beamCtxMap
        }
        if (idxs.size < 2) continue
        val steps = idxs.map { resolvePitch(piece.notes[it].midi!!, piece.clef, piece.key, piece.notes[it].accidental).step }
        val avgStep = steps.average()
        val stemUp = avgStep <= 6
        val headIdx = idxs.first()
        val fill = if (headIdx in highlight) ACCENT else INK
        val x = layout.noteX[headIdx]
        val stemX = if (stemUp) x + headHalfW - stemW else x - headHalfW
        val maxY = stepToY(steps.min(), layout.bottomLineY, ss)   // 最低音 y 最大
        val minY = stepToY(steps.max(), layout.bottomLineY, ss)   // 最高音 y 最小
        val stemTop = if (stemUp) minY - stemLen else minY + tangentOff
        val stemBot = if (stemUp) maxY - tangentOff else maxY + stemLen
        ops.add(DrawOp.Rect(stemX, stemTop, stemW, stemBot - stemTop, fill))
        handled.add(headIdx)
    }
}

// ── 连结(staff.ts:664-726) ──────────────────────────────────────

private fun renderTies(piece: Piece, layout: Layout, ops: MutableList<DrawOp>) {
    val ss = layout.staffSpace
    val headHalfW = advanceSS("noteheadBlack") / 2 * ss
    val notes = piece.notes

    // 切分「时隙」:连续同 chordId 的音归一个时隙
    data class Slot(val idxs: List<Int>)
    val slots = mutableListOf<Slot>()
    var i = 0
    while (i < notes.size) {
        val cid = notes[i].chordId
        if (cid != null) {
            val grp = mutableListOf(i)
            var j = i + 1
            while (j < notes.size && notes[j].chordId == cid) { grp.add(j); j++ }
            slots.add(Slot(grp)); i = j
        } else {
            slots.add(Slot(listOf(i))); i++
        }
    }

    for (s in 0 until slots.size - 1) {
        val front = slots[s]
        val back = slots[s + 1]
        for (fi in front.idxs) {
            val fn = notes[fi]
            if (!fn.tieStart || fn.midi == null) continue
            // 在 back 时隙找同 midi 的 tieEnd
            val bi = back.idxs.find { notes[it].tieEnd && notes[it].midi == fn.midi } ?: continue
            drawTieArc(fn, notes[bi], fi, bi, piece, layout, ops)
        }
    }
}

private fun drawTieArc(
    noteA: Note, noteB: Note, idxA: Int, idxB: Int,
    piece: Piece, layout: Layout, ops: MutableList<DrawOp>,
) {
    val ss = layout.staffSpace
    val headHalfW = advanceSS("noteheadBlack") / 2 * ss
    val stepA = resolvePitch(noteA.midi!!, piece.clef, piece.key, noteA.accidental).step
    val stepB = resolvePitch(noteB.midi!!, piece.clef, piece.key, noteB.accidental).step
    val yA = stepToY(stepA, layout.bottomLineY, ss)
    val yB = stepToY(stepB, layout.bottomLineY, ss)
    val xA = layout.noteX[idxA]
    val xB = layout.noteX[idxB]
    val x1 = xA + headHalfW * 0.85
    val x2 = xB - headHalfW * 0.85
    val mx = (x1 + x2) / 2
    val stemUp = minOf(stepA, stepB) <= 6
    val sign = if (stemUp) 1.0 else -1.0
    val headHalfH = ss * 0.4
    val gap = ss * 0.08
    val yAend = yA + sign * (headHalfH + gap)
    val yBend = yB + sign * (headHalfH + gap)
    val bowH = ss * 1.1
    val cy = (yAend + yBend) / 2 + sign * bowH
    val sw = maxOf(1.4, ss * 0.18)
    ops.add(DrawOp.Path("M $x1 $yAend Q $mx $cy $x2 $yBend", INK, sw, NONE))
}

// ── 连音(staff.ts:730-786) ──────────────────────────────────────

private fun renderTuplets(
    piece: Piece, layout: Layout, ops: MutableList<DrawOp>,
    beamCtxMap: Map<Int, BeamCtx>,
) {
    val ss = layout.staffSpace
    val fs = ss * 1.9
    val headHalfW = advanceSS("noteheadBlack") / 2 * ss
    val beamable = setOf(DurationValue.EIGHTH, DurationValue.SIXTEENTH, DurationValue.THIRTYSECOND)

    for (g in tupletGroups(piece)) {
        val notes = (g.startIdx..g.endIdx).map { piece.notes[it] }
        val x1 = layout.noteX[g.startIdx] - headHalfW * 0.5
        val x2 = layout.noteX[g.endIdx] + headHalfW * 0.5
        val mx = (x1 + x2) / 2
        val nonRestSteps = notes.filter { it.midi != null }.map {
            resolvePitch(it.midi!!, piece.clef, piece.key, it.accidental).step
        }
        if (nonRestSteps.isEmpty()) continue
        val topY = nonRestSteps.minOf { stepToY(it, layout.bottomLineY, ss) }
        val hasBeam = notes.all { it.midi != null && it.duration in beamable } &&
            (g.startIdx..g.endIdx).all { it in beamCtxMap }

        if (!hasBeam) {
            // 括号 + 数字
            val markY = topY - ss * 2.4
            val bracketH = ss * 0.7
            val lw = maxOf(1.2, ss * 0.13)
            ops.add(DrawOp.Line(x1, markY, x2, markY, INK, lw))
            ops.add(DrawOp.Line(x1, markY, x1, markY + bracketH, INK, lw))
            ops.add(DrawOp.Line(x2, markY, x2, markY + bracketH, INK, lw))
            ops.add(DrawOp.Text(g.actual.toString(), mx, markY - ss * 0.4, fs, INK))
        } else {
            // 仅数字(在主杠外侧)
            val firstCtx = beamCtxMap[g.startIdx]
            val lastCtx = beamCtxMap[g.endIdx]
            if (firstCtx != null && lastCtx != null) {
                val beamMidY = (firstCtx.stemEndY + lastCtx.stemEndY) / 2
                val stemDir = firstCtx.stemDir
                val beamHalf = BEAM_THICKNESS / 2 * ss
                val numHalfH = fs * 0.42
                val gap = ss * 0.6
                val offset = beamHalf + numHalfH + gap
                val numY = if (stemDir == StemDir.UP) beamMidY - offset else beamMidY + offset
                ops.add(DrawOp.Text(g.actual.toString(), mx, numY, fs, INK))
            }
        }
    }
}

// ── 杠号计算 + 绘制(staff.ts:430-644 renderBeams) ───────────────

/** 计算杠号几何并绘制,返回每个音符的 BeamCtx(杆方向 + 杆端 y) */
private fun computeAndRenderBeams(
    piece: Piece, layout: Layout, ops: MutableList<DrawOp>, highlight: Set<Int>,
): Map<Int, BeamCtx> {
    val groups = computeBeams(piece)
    val ctxByIdx = mutableMapOf<Int, BeamCtx>()
    val ss = layout.staffSpace
    val stemW = stemWidth(ss)
    val headHalfW = advanceSS("noteheadBlack") / 2 * ss
    val thick = BEAM_THICKNESS * ss

    for (g in groups) {
        // 收集组内时间位首音
        val idxs = mutableListOf<Int>()
        val grpStepsArr = mutableListOf<List<Int>>()
        val caps = mutableListOf<Int>()
        val stemXs = mutableListOf<Double>()
        for (i in g.startIdx..g.endIdx) {
            val note = piece.notes[i]
            if (note.midi == null) continue
            if (isChordTail(note, if (i > 0) piece.notes[i - 1] else null)) continue
            idxs.add(i)
            caps.add(beamCountForNote(note.duration))
            val grp = if (note.chordId != null) {
                val s = mutableListOf<Int>()
                var k = i
                while (k < piece.notes.size && piece.notes[k].chordId == note.chordId) {
                    val mk = piece.notes[k].midi
                    if (mk != null) s.add(resolvePitch(mk, piece.clef, piece.key, piece.notes[k].accidental).step)
                    k++
                }
                s
            } else {
                listOf(resolvePitch(note.midi, piece.clef, piece.key, note.accidental).step)
            }
            grpStepsArr.add(grp)
            stemXs.add(layout.noteX[i] + headHalfW - stemW / 2)
        }
        val n = idxs.size
        if (n < 2) continue

        val allSteps = grpStepsArr.flatten()
        val avgStep = allSteps.average()
        val stemDir = if (avgStep <= 6) StemDir.UP else StemDir.DOWN
        val steps = mutableListOf<Int>()
        val headYs = mutableListOf<Double>()
        for (grp in grpStepsArr) {
            val rep = if (stemDir == StemDir.UP) grp.max() else grp.min()
            steps.add(rep)
            headYs.add(stepToY(rep, layout.bottomLineY, ss))
        }

        val maxCount = g.maxBeamCount
        val stdLen = STEM_LEN * ss
        fun endAt(hy: Double) = if (stemDir == StemDir.UP) hy - stdLen else hy + stdLen
        val end0 = endAt(headYs[0])
        val endN = endAt(headYs[n - 1])
        val maxSlope = MAX_BEAM_SLOPE * ss
        var dy = maxOf(-maxSlope, minOf(maxSlope, endN - end0))
        var beamY1 = if (stemDir == StemDir.UP) minOf(end0, endN) else maxOf(end0, endN)
        var beamY2 = beamY1 + dy

        // 最短符干约束
        val minLen = STEM_MIN_BEAM * ss
        if (stemDir == StemDir.UP) {
            val shortBy = minOf(headYs[0] - beamY1, headYs[n - 1] - beamY2)
            if (shortBy < minLen) { val shift = minLen - shortBy; beamY1 -= shift; beamY2 -= shift }
        } else {
            val shortBy = minOf(beamY1 - headYs[0], beamY2 - headYs[n - 1])
            if (shortBy < minLen) { val shift = minLen - shortBy; beamY1 += shift; beamY2 += shift }
        }

        // 边界 clamp
        val overhang = BEAM_OVERHANG * ss
        val beamMinY = layout.staffTop - overhang
        // 低音谱朝下连梁需要比五线下缘更多的可见空间；过早 clamp 会贴边，栅格化 system bitmap 时看起来像被裁。
        val beamMaxY = layout.staffBottom + overhang + ss * 1.4
        if (stemDir == StemDir.UP) {
            val outerY = minOf(beamY1, beamY2)
            if (outerY < beamMinY) { val shift = beamMinY - outerY; beamY1 += shift; beamY2 += shift }
        } else {
            val outerY = maxOf(beamY1, beamY2)
            if (outerY > beamMaxY) { val shift = outerY - beamMaxY; beamY1 -= shift; beamY2 -= shift }
        }

        // 次梁不穿符头约束
        val innerLevels = maxCount - 1
        if (innerLevels > 0) {
            val innerBeamTotalH = innerLevels * BEAM_GAP * ss
            val beamHalfThick = BEAM_THICKNESS / 2.0 * ss
            val headHalf = advanceSS("noteheadBlack") / 2 * ss
            val clearance = headHalf + ss * 0.5
            val x1l = stemXs[0]
            val x2l = stemXs[n - 1] + stemW
            fun primaryAt(x: Double) = beamY1 + dy * (x - x1l) / (x2l - x1l)
            var needShift = 0.0
            for (k in 0 until n) {
                val innerCenter = primaryAt(stemXs[k]) + (if (stemDir == StemDir.UP) innerBeamTotalH else -innerBeamTotalH)
                val innerEdge = if (stemDir == StemDir.UP) innerCenter + beamHalfThick else innerCenter - beamHalfThick
                val hy = headYs[k]
                if (stemDir == StemDir.UP) {
                    val limit = hy - clearance
                    if (innerEdge > limit) needShift = maxOf(needShift, innerEdge - limit)
                } else {
                    val limit = hy + clearance
                    if (innerEdge < limit) needShift = maxOf(needShift, limit - innerEdge)
                }
            }
            if (needShift > 0) {
                val sgn = if (stemDir == StemDir.UP) -1.0 else 1.0
                beamY1 += sgn * needShift; beamY2 += sgn * needShift
            }
        }
        dy = beamY2 - beamY1

        val inSign = if (stemDir == StemDir.UP) 1.0 else -1.0
        val gap = BEAM_GAP * ss

        // 重填 stemXs(符干外缘对齐符头墨迹最外缘)
        for (k in 0 until n) {
            val x = layout.noteX[idxs[k]]
            stemXs[k] = if (stemDir == StemDir.UP) x + headHalfW - stemW else x - headHalfW
        }
        val x1 = stemXs[0]
        val x2 = stemXs[n - 1] + stemW
        fun primaryLineY(x: Double) = beamY1 + dy * (x - x1) / (x2 - x1)
        fun primaryYAt(k: Int) = primaryLineY(stemXs[k] + stemW / 2)
        for (k in 0 until n) {
            ctxByIdx[idxs[k]] = BeamCtx(stemDir, primaryYAt(k))
        }

        // 画 primary 梁
        val beamFill = if (idxs.any { it in highlight }) ACCENT else INK
        drawBeam(ops, x1, beamY1, x2, beamY2, thick, beamFill)
        val stubLen = headHalfW * 2
        for (level in 2..maxCount) {
            val off = (level - 1) * gap * inSign
            fun inBeam(k: Int) = caps[k] >= level
            fun linkedRight(k: Int) = k < n - 1 && inBeam(k) && inBeam(k + 1)
            // 连续段
            var segStart = -1
            for (k in 0 until n) {
                if (linkedRight(k)) {
                    if (segStart < 0) segStart = k
                } else {
                    if (segStart >= 0) {
                        val yA = primaryYAt(segStart) + off
                        val yB = primaryYAt(k) + off
                        drawBeam(ops, stemXs[segStart], yA, stemXs[k] + stemW, yB, thick, beamFill)
                        segStart = -1
                    }
                }
            }
            // 孤立短桩
            for (k in 0 until n) {
                if (!inBeam(k)) continue
                if (linkedRight(k)) continue
                if (k > 0 && inBeam(k - 1)) continue
                if (k < n - 1) {
                    val sx0 = stemXs[k]
                    val sx1 = stemXs[k] + stubLen
                    drawBeam(ops, sx0, primaryLineY(sx0) + off, sx1, primaryLineY(sx1) + off, thick, beamFill)
                } else {
                    val sx0 = stemXs[k] + stemW - stubLen
                    val sx1 = stemXs[k] + stemW
                    drawBeam(ops, sx0, primaryLineY(sx0) + off, sx1, primaryLineY(sx1) + off, thick, beamFill)
                }
            }
        }
    }

    // 和弦尾音复制首音的 BeamCtx(注意:不能在遍历 ctxByIdx 时往里加元素,Kotlin 会抛
    // ConcurrentModificationException。先收集,遍历完再批量加)
    val tailAdditions = mutableListOf<Pair<Int, BeamCtx>>()
    for ((i, ctx) in ctxByIdx) {
        val head = piece.notes[i]
        if (head.chordId == null) continue
        var k = i + 1
        while (k < piece.notes.size && piece.notes[k].chordId == head.chordId) {
            if (k !in ctxByIdx) tailAdditions.add(k to ctx)
            k++
        }
    }
    for ((k, ctx) in tailAdditions) ctxByIdx[k] = ctx
    return ctxByIdx
}

/** 画一根梁(梯形多边形,因首尾 y 不同) */
private fun drawBeam(
    ops: MutableList<DrawOp>,
    x1: Double, y1: Double, x2: Double, y2: Double,
    thick: Double, fill: Int,
) {
    // 梁是带厚度的线段,用四点多边形表示(上边 + 下边)
    val half = thick / 2
    val pts = listOf(
        x1 to y1 - half, x2 to y2 - half,
        x2 to y2 + half, x1 to y1 + half,
    )
    ops.add(DrawOp.Polygon(pts, fill))
}
