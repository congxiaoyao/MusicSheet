package com.musicsheet.tv.render.jianpu

import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.durationBeats
import com.musicsheet.tv.core.theory.noteToJianpu
import com.musicsheet.tv.render.staff.DrawOp
import com.musicsheet.tv.render.staff.Layout

// 数字助记带(digit band)—— 双谱(both)模式 treble/bass 五线下方的简谱数字带。
// 移植自 Web score-sheet.ts:323-442 renderDigitBand。
// 与 renderJianpu(完整简谱)的区别:
//   ① 整体 0.7 缩放(BAND_SCALE),字号更小,嵌在两行五线谱之间的空隙里;
//   ② 只画数字 + 八度点 + 调外临时记号,不画减时线/短横/附点/tie/tuplet/小节线;
//   ③ 和弦按 midi 升序纵排(高音在上),声部间留 BAND_VOICE_GAP;
//   ④ baseline 位置由调用方传(= trebleLayout.staffBottom + bandBaselineOffset,含低音加线避让)。

private const val BAND_SCALE = 0.58                          // #3 数字带整体缩放(0.7→0.58,数字更小,避免连梁避让下推后撑大 system 间距)
private const val BAND_DIGIT_FS = 26.0 * BAND_SCALE           // 数字字号
private const val BAND_DIGIT_HEIGHT = BAND_DIGIT_FS * 0.72    // 数字字形高(baseline→顶)
private const val BAND_DIGIT_DESCEND = BAND_DIGIT_FS * 0.18   // 数字下伸余量(baseline→底)
private const val BAND_DOT_GAP = 6.0 * BAND_SCALE             // 八度点间距
private const val BAND_DOT_R = 2.2 * BAND_SCALE               // 八度点半径
private const val BAND_VOICE_GAP = 4.0 * BAND_SCALE           // 和弦声部间最小间隙
private const val BAND_ACC_BASE = 10.0 * BAND_SCALE           // 临时记号左偏移基准
private const val BAND_ACC_MIN = 5.0 * BAND_SCALE
private const val BAND_ACC_NARROW_SLOT = 30.0 * BAND_SCALE
private const val BAND_ACC_LIFT = 10.0 * BAND_SCALE           // 临时记号相对 baseline 上抬
private const val BAND_ACC_SHARP_EXTRA_LIFT = 2.0 * BAND_SCALE // ♯ 重心偏低,额外上抬

private fun bandDotUp(n: Int) = BAND_DIGIT_HEIGHT + 6.0 * BAND_SCALE + (n - 1) * BAND_DOT_GAP
private fun bandDotDn(n: Int) = BAND_DIGIT_DESCEND + 6.0 * BAND_SCALE + (n - 1) * BAND_DOT_GAP
private fun bandUpExtent(octDots: Int) = if (octDots > 0) bandDotUp(octDots) + BAND_DOT_R else BAND_DIGIT_HEIGHT
private fun bandDnExtent(octDots: Int): Double {
    val n = if (octDots < 0) -octDots else 0
    val dots = if (n > 0) bandDotDn(n) + BAND_DOT_R else 0.0
    return maxOf(dots, BAND_DIGIT_DESCEND)
}

/**
 * 渲染 both 档数字带 DrawOp 列表(移植 Web renderDigitBand :361-442)。
 * @param bandBaseline 数字带中线 baseline(内部坐标,= staffBottom + bandBaselineOffset)
 */
fun renderDigitBand(piece: Piece, layout: Layout, bandBaseline: Double): List<DrawOp> {
    val ops = mutableListOf<DrawOp>()
    val notes = piece.notes
    // 按 chordId 切时间位:连续同 chordId 归一段;无 chordId 单音自成一段
    val slots = mutableListOf<IntArray>()  // [s0, s1]
    var i = 0
    while (i < notes.size) {
        val cid = notes[i].chordId
        var j = if (cid != null) i else i + 1
        if (cid != null) while (j < notes.size && notes[j].chordId == cid) j++
        slots.add(intArrayOf(i, j - 1))
        i = j
    }
    val ink = com.musicsheet.tv.render.staff.INK

    for ((s0, s1) in slots) {
        if (s0 >= layout.noteX.size) continue
        val x = layout.noteX[s0]
        // 组内非休止声部
        data class Member(val idx: Int, val jp: com.musicsheet.tv.core.theory.JianpuGlyph)
        val members = mutableListOf<Member>()
        for (k in s0..s1) {
            if (k >= notes.size) break
            val jp = noteToJianpu(notes[k], piece.key) ?: continue
            if (jp.digit == 0) continue  // 休止跳过
            members.add(Member(k, jp))
        }
        if (members.isEmpty()) continue

        // 和弦纵排:按 midi 升序(高音在上)
        val sorted = members.sortedBy { notes[it.idx].midi ?: 0 }
        val nM = sorted.size
        val slotHeights = sorted.map { bandUpExtent(it.jp.octaveDots) + bandDnExtent(it.jp.octaveDots) }
        val totalH = slotHeights.sum() + BAND_VOICE_GAP * (nM - 1)
        // 各声部 baseline 相对 bandBaseline 的偏移:单音 offset=0;和弦从 totalH 顶部起累加
        val offsets = HashMap<Int, Double>()
        if (nM == 1) {
            offsets[sorted[0].idx] = 0.0
        } else {
            var topAcc = -totalH / 2.0
            for (m in sorted) {
                offsets[m.idx] = topAcc + bandUpExtent(m.jp.octaveDots)
                topAcc += bandUpExtent(m.jp.octaveDots) + bandDnExtent(m.jp.octaveDots) + BAND_VOICE_GAP
            }
        }

        // 临时记号左偏移(随 slot 宽缩放)
        val slotW = if (s0 < layout.noteSlotW.size) layout.noteSlotW[s0] else 30.0
        val accOffset = maxOf(BAND_ACC_MIN, BAND_ACC_BASE - maxOf(0.0, BAND_ACC_NARROW_SLOT - slotW) * 0.35)

        for (m in members) {
            val off = offsets[m.idx] ?: 0.0
            val yRow = bandBaseline + off
            val jp = m.jp
            // 调外临时记号
            val accFs = BAND_DIGIT_FS * 0.7
            if (jp.accidental == com.musicsheet.tv.core.model.Accidental.SHARP) {
                ops.add(DrawOp.Text("♯", x - accOffset, yRow - BAND_ACC_LIFT - BAND_ACC_SHARP_EXTRA_LIFT,
                    accFs, ink, com.musicsheet.tv.render.staff.TextAnchor.START))
            } else if (jp.accidental == com.musicsheet.tv.core.model.Accidental.FLAT) {
                ops.add(DrawOp.Text("♭", x - accOffset, yRow - BAND_ACC_LIFT,
                    accFs, ink, com.musicsheet.tv.render.staff.TextAnchor.START))
            }
            // 数字(weight 500/中粗,用默认 Serif)
            ops.add(DrawOp.Text(jp.digit.toString(), x, yRow, BAND_DIGIT_FS, ink,
                com.musicsheet.tv.render.staff.TextAnchor.MIDDLE))
            // 八度点:高音点在数字上方,低音点在数字下方
            if (jp.octaveDots > 0) {
                for (d in 1..jp.octaveDots) {
                    ops.add(DrawOp.Circle(x, yRow - bandDotUp(d), BAND_DOT_R, ink))
                }
            } else if (jp.octaveDots < 0) {
                for (d in 1..-jp.octaveDots) {
                    ops.add(DrawOp.Circle(x, yRow + bandDotDn(d), BAND_DOT_R, ink))
                }
            }
        }
    }
    return ops
}

/**
 * 数字带 baseline 相对 staffBottom 的下偏移(在 Web bandBaselineOffset :555-561 基础上增强连梁避让)。
 * 含低音加线避让 + 连梁/符干避让:
 *   tight = DIGIT_TIGHT_GAP(6) + maxUpExtent(数字顶贴 staffBottom+6)
 *   avoidHead = lowestHeadOffset(最低符头下伸) + headInkHalf(0.6ss) + AVOID_GAP(1.0ss) + maxUpExtent
 *   avoidBeam = lowestInkBelow(连梁/符干最低下伸) + BEAM_GAP(0.5ss) + maxUpExtent
 *   return max(tight, avoidHead, avoidBeam)
 *
 * @param lowestInkBelow 五线谱已渲染墨迹相对 staffBottom 的最低下伸(px,正值,含连梁/符干)。
 *   由调用方扫描 renderStaff 产出的 DrawOp 传入(见 lowestStaffInkBelow);0 表示不做连梁避让。
 *   Web 端 bandBaselineOffset 只避让符头未避让连梁,导致连梁压数字带;此处补齐(Android 增强)。
 */
fun bandBaselineOffset(piece: Piece, layout: Layout, lowestInkBelow: Double = 0.0): Double {
    val ss = layout.staffSpace
    val tight = 6.0 + maxUpExtentOf(piece)
    val headInkHalf = 0.6 * ss
    val avoidGap = 1.0 * ss
    val avoidHead = lowestHeadOffset(piece, layout) + headInkHalf + avoidGap + maxUpExtentOf(piece)
    // 连梁/符干避让:数字顶(baseline - maxUpExtent)落在最低墨迹之下 + 半格空隙
    val beamGap = 0.5 * ss
    val avoidBeam = if (lowestInkBelow > 0.0) lowestInkBelow + beamGap + maxUpExtentOf(piece) else 0.0
    return maxOf(tight, avoidHead, avoidBeam)
}

/**
 * 扫描已渲染的五线谱 DrawOp,求相对 staffBottom 的最低墨迹下伸(仅取 staffBottom 下方,正值)。
 * 主要用于捕获「向下符干 + 连梁」在五线下方的延伸(原 bandBaselineOffset 只看符头,漏了连梁)。
 * 忽略贯穿全谱的五线本身(Line 的水平线 y1==y2 且落在 staffBottom 及以上不计;下加线不影响连梁判断)。
 */
fun lowestStaffInkBelow(ops: List<DrawOp>, staffBottom: Double): Double {
    var maxBelow = 0.0
    for (op in ops) {
        val bottom = when (op) {
            is DrawOp.Rect -> op.y + op.h          // 符干/连梁矩形
            is DrawOp.Polygon -> op.points.maxOf { it.second }
            is DrawOp.Line -> maxOf(op.y1, op.y2)  // 加线等
            else -> continue                        // Glyph(符头/谱号)、Text、Circle 不计:符头已由 lowestHeadOffset 处理
        }
        val below = bottom - staffBottom
        if (below > maxBelow) maxBelow = below
    }
    return maxBelow
}

/**
 * 扫描已渲染的五线谱 DrawOp,求相对 staffTop 的最高墨迹上伸(仅取 staffTop 上方,正值)。
 * 用于捕获「向上符干 + 连梁」在五线上方的延伸(bass 谱表高音符的向上连梁伸进两谱表间空隙,
 * 会与 treble 数字带重叠)。忽略贯穿全谱的水平五线本身。
 * @return bass 五线第一线上方最高墨迹的上伸量(px,正值);无则 0。
 */
fun highestStaffInkAbove(ops: List<DrawOp>, staffTop: Double): Double {
    var maxAbove = 0.0
    for (op in ops) {
        val top = when (op) {
            is DrawOp.Rect -> op.y                 // 符干/连梁矩形顶
            is DrawOp.Polygon -> op.points.minOf { it.second }
            is DrawOp.Line -> minOf(op.y1, op.y2)  // 加线等
            else -> continue                        // Glyph/Text/Circle 不计
        }
        val above = staffTop - top                  // top < staffTop → above > 0
        if (above > maxAbove) maxAbove = above
    }
    return maxAbove
}

/**
 * piece 内数字带的最大下占高(baseline → 数字/低音点底)。供行高/防重叠计算用。
 * 对齐 Web maxDownExtentOf(:563-568)。
 */
fun maxDownExtentForBand(piece: Piece): Double {
    val notes = piece.notes
    if (notes.isEmpty()) return BAND_DIGIT_DESCEND
    var maxDn = BAND_DIGIT_DESCEND
    var i = 0
    while (i < notes.size) {
        val cid = notes[i].chordId
        if (cid == null) {
            val jp = noteToJianpu(notes[i], piece.key)
            if (jp != null && jp.digit != 0) maxDn = maxOf(maxDn, bandDnExtent(jp.octaveDots))
            i++
        } else {
            var j = i
            while (j < notes.size && notes[j].chordId == cid) j++
            var grpH = 0.0
            var cnt = 0
            for (k in i until j) {
                val jp = noteToJianpu(notes[k], piece.key) ?: continue
                if (jp.digit == 0) continue
                grpH += bandUpExtent(jp.octaveDots) + bandDnExtent(jp.octaveDots) + BAND_VOICE_GAP
                cnt++
            }
            if (cnt > 0) { grpH -= BAND_VOICE_GAP; maxDn = maxOf(maxDn, grpH / 2.0) }
            i = j
        }
    }
    return maxDn
}

/** piece 内最大上占高(数字顶到 baseline)。单音=数字高,和弦取组高的一半(对称模型简化)。 */
private fun maxUpExtentOf(piece: Piece): Double {
    val notes = piece.notes
    if (notes.isEmpty()) return BAND_DIGIT_HEIGHT
    var maxH = 0.0
    val seen = HashSet<String>()
    var i = 0
    while (i < notes.size) {
        val cid = notes[i].chordId
        if (cid == null) {
            val jp = noteToJianpu(notes[i], piece.key)
            if (jp != null && jp.digit != 0) maxH = maxOf(maxH, bandUpExtent(jp.octaveDots) + bandDnExtent(jp.octaveDots))
            i++
        } else {
            var j = i
            while (j < notes.size && notes[j].chordId == cid) j++
            // 组高 = 组内各声部上下占高之和 + 间隙
            var grpH = 0.0
            var cnt = 0
            for (k in i until j) {
                val jp = noteToJianpu(notes[k], piece.key) ?: continue
                if (jp.digit == 0) continue
                grpH += bandUpExtent(jp.octaveDots) + bandDnExtent(jp.octaveDots) + BAND_VOICE_GAP
                cnt++
            }
            if (cnt > 0) { grpH -= BAND_VOICE_GAP; maxH = maxOf(maxH, grpH) }
            i = j
        }
    }
    return maxOf(BAND_DIGIT_HEIGHT, maxH / 2.0)  // 对称模型:取一半作为上占高
}

/** piece 内最低符头相对 staffBottom 的下伸量(正数)。仅 step<0(底线以下)的音。 */
private fun lowestHeadOffset(piece: Piece, layout: Layout): Double {
    val ss = layout.staffSpace
    var maxBelow = 0.0
    for (n in piece.notes) {
        if (n.midi == null) continue
        val pitch = com.musicsheet.tv.core.theory.resolvePitch(n.midi, piece.clef, piece.key, null)
        val below = -pitch.step * ss / 2.0  // step<0 → below>0
        if (below > maxBelow) maxBelow = below
    }
    return maxBelow
}
