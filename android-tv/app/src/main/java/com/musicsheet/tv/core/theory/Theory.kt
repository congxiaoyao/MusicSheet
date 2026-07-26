package com.musicsheet.tv.core.theory

import com.musicsheet.tv.core.model.Accidental
import com.musicsheet.tv.core.model.Clef
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.KeySig
import com.musicsheet.tv.core.model.Note

// 乐理:音高 ↔ 五线谱位置、调号、简谱(首调)映射 —— 移植自 Web theory.ts

// 自然音阶的半音偏移(C 为 0):C D E F G A B
private val NATURAL_SEMITONE = intArrayOf(0, 2, 4, 5, 7, 9, 11)

// 谱号锚点:step 0(最下线)对应的字母与八度
private data class ClefAnchor(val letter: Int, val octave: Int)
private val CLEF_ANCHOR = mapOf(
    Clef.TREBLE to ClefAnchor(2, 4),  // 最下线 E4
    Clef.BASS to ClefAnchor(4, 2),    // 最下线 G2
)

/** (谱号, step) → MIDI(不带临时记号) */
fun staffStepToMidi(clef: Clef, step: Int): Int {
    val a = CLEF_ANCHOR[clef]!!
    val letter = a.letter + step
    val octave = a.octave + Math.floorDiv(letter, 7)
    val l = ((letter % 7) + 7) % 7
    return (octave + 1) * 12 + NATURAL_SEMITONE[l]
}

/** MIDI → 谱号下的 step(不感知调号,用于无调号上下文) */
fun midiToStaffStep(clef: Clef, midi: Int): Pair<Int, Int> {
    val a = CLEF_ANCHOR[clef]!!
    val pc = midi % 12
    var letter = 0
    var bestErr = 99
    for (l in 0 until 7) {
        val err = Math.abs(NATURAL_SEMITONE[l] - pc)
        if (err < bestErr) { bestErr = err; letter = l }
    }
    val octave = midi / 12 - 1
    val step = (letter - a.letter) + (octave - a.octave) * 7
    return step to letter
}

// ── 调号表(移植自 theory.ts:53-67) ──────────────────────────
// tonic/sharps/flats 统一用「字母索引 0..6」(C=0..B=6)
val KEYS: Map<KeyName, KeySig> = mapOf(
    KeyName.C to KeySig(KeyName.C, 0, listOf(), listOf()),
    KeyName.G to KeySig(KeyName.G, 4, listOf(3), listOf()),                    // F#
    KeyName.D to KeySig(KeyName.D, 1, listOf(3, 0), listOf()),                 // F# C#
    KeyName.A to KeySig(KeyName.A, 5, listOf(3, 0, 4), listOf()),              // F# C# G#
    KeyName.E to KeySig(KeyName.E, 2, listOf(3, 0, 4, 1), listOf()),           // F# C# G# D#
    KeyName.B to KeySig(KeyName.B, 6, listOf(3, 0, 4, 1, 5), listOf()),        // F# C# G# D# A#
    KeyName.F_SHARP to KeySig(KeyName.F_SHARP, 3, listOf(3, 0, 4, 1, 5, 2), listOf()),
    KeyName.F to KeySig(KeyName.F, 3, listOf(), listOf(6)),                    // Bb
    KeyName.B_FLAT to KeySig(KeyName.B_FLAT, 6, listOf(), listOf(6, 2)),       // Bb Eb
    KeyName.E_FLAT to KeySig(KeyName.E_FLAT, 2, listOf(), listOf(6, 2, 5)),    // Bb Eb Ab
    KeyName.A_FLAT to KeySig(KeyName.A_FLAT, 5, listOf(), listOf(6, 2, 5, 1)), // Bb Eb Ab Db
    KeyName.D_FLAT to KeySig(KeyName.D_FLAT, 1, listOf(), listOf(6, 2, 5, 1, 4)), // ...Gb
    KeyName.G_FLAT to KeySig(KeyName.G_FLAT, 4, listOf(), listOf(6, 2, 5, 1, 4, 0)), // ...Cb
)

fun isInKeySharp(key: KeySig, letter: Int): Boolean = letter in key.sharps
fun isInKeyFlat(key: KeySig, letter: Int): Boolean = letter in key.flats

/** 调号主音的半音值(pc 0-11)。主音字母在 sharps → +1,flats → -1 */
fun keyTonicPc(key: KeySig): Int {
    var pc = NATURAL_SEMITONE[key.tonic]
    if (key.tonic in key.sharps) pc = (pc + 1) % 12
    if (key.tonic in key.flats) pc = (pc + 11) % 12
    return pc
}

/** 旧调→新调的半音偏移(最短路径,±6 内) */
fun transposeShift(oldKey: KeySig, newKey: KeySig): Int {
    val diff = keyTonicPc(newKey) - keyTonicPc(oldKey)
    return ((diff + 6) % 12 + 12) % 12 - 6
}

data class PitchInfo(
    val midi: Int,
    val letter: Int,
    val octave: Int,
    val accidental: Accidental?,
    val step: Int,
)

/** 把 MIDI 音「夹」到离谱号中心较近的八度区 */
fun clampToClefRange(midi: Int, clef: Clef): Int {
    val center = if (clef == Clef.TREBLE) 71 else 50
    var m = midi
    while (m - center > 7) m -= 12
    while (center - m > 7) m += 12
    return m
}

/** 由 MIDI 决定显示字母与临时记号(调号感知) —— 移植自 resolvePitch */
fun resolvePitch(midi: Int, clef: Clef, key: KeySig, forced: Accidental?): PitchInfo {
    val pc = midi % 12
    val letter: Int
    val accidental: Accidental?

    if (forced != null) {
        accidental = forced
        letter = when (forced) {
            Accidental.SHARP -> letterFromPc((pc + 11) % 12)
            Accidental.FLAT -> letterFromPc((pc + 1) % 12)
            Accidental.NATURAL -> letterFromPc(pc)
        }
    } else {
        // 调号优先
        val sharpLetter = key.sharps.find { (NATURAL_SEMITONE[it] + 1) % 12 == pc }
        val flatLetter = key.flats.find { (NATURAL_SEMITONE[it] + 11) % 12 == pc }
        letter = sharpLetter ?: flatLetter ?: letterFromPc(pc)
        accidental = null
    }

    val octave = midi / 12 - 1
    val a = CLEF_ANCHOR[clef]!!
    val step = (letter - a.letter) + (octave - a.octave) * 7
    return PitchInfo(midi, letter, octave, accidental, step)
}

/** 给定 pitch-class,返回对应的自然字母(精确或最接近) */
private fun letterFromPc(pc: Int): Int {
    for (l in 0 until 7) if (NATURAL_SEMITONE[l] == pc) return l
    var best = 0
    var bestErr = 99
    for (l in 0 until 7) {
        val err = Math.abs(NATURAL_SEMITONE[l] - pc)
        if (err < bestErr || (err == bestErr && NATURAL_SEMITONE[l] > NATURAL_SEMITONE[best])) {
            bestErr = err; best = l
        }
    }
    return best
}

// ── 简谱(首调)映射:1 = 当前调主音 ────────────────────────────

data class JianpuGlyph(
    val digit: Int,           // 0=休止, 1..7=音级
    val octaveDots: Int,      // 正=上方点数,负=下方点数,0=中音区
    val accidental: Accidental?,
)

// do..si 相对主音的半音
private val SCALE_SEMITONES = intArrayOf(0, 2, 4, 5, 7, 9, 11)

/**
 * 把音符映射成简谱数字(首调)。以调号主音字母为 1。
 * 移植自 noteToJianpu(theory.ts:187-247)。
 */
fun noteToJianpu(note: Note, key: KeySig): JianpuGlyph? {
    if (note.midi == null) return JianpuGlyph(0, 0, null)
    val midi = note.midi
    val pc = midi % 12
    val tonicLetter = key.tonic
    val tonicPc = keyTonicPc(key)

    // 音级中心法:遍历 7 个音级,找半音距 pc 最近的 → 简谱数字
    var bestDeg = 0
    var bestDist = 99
    for (i in 0 until 7) {
        val nat = (tonicPc + SCALE_SEMITONES[i]) % 12
        val d = minOf((pc - nat + 12) % 12, (nat - pc + 12) % 12)
        if (d < bestDist) {
            bestDist = d; bestDeg = i
        } else if (d == bestDist) {
            val letterI = ((tonicLetter + i) % 7 + 7) % 7
            val letterBest = ((tonicLetter + bestDeg) % 7 + 7) % 7
            val iInKey = letterI in key.sharps || letterI in key.flats
            val bestInKey = letterBest in key.sharps || letterBest in key.flats
            val natI = (tonicPc + SCALE_SEMITONES[i]) % 12
            val iBelow = (natI - pc + 12) % 12 == 1
            val preferI = (iInKey && !bestInKey) ||
                (iInKey && bestInKey && key.sharps.isNotEmpty() && iBelow) ||
                (iInKey && bestInKey && key.flats.isNotEmpty() && !iBelow)
            if (preferI) bestDeg = i
        }
    }
    val digit = bestDeg + 1
    val letter = ((tonicLetter + bestDeg) % 7 + 7) % 7

    // 八度点:do-ti 一个八度(如 C4~B4)= 无点区
    val noteOctave = midi / 12 - 1
    val noteCoord = noteOctave * 7 + letter
    val tonicCoord = 4 * 7 + tonicLetter
    val dots = Math.floorDiv(noteCoord - tonicCoord, 7)

    // 临时记号:该数字的自然半音 vs 实际 pc
    val naturalPc = (tonicPc + SCALE_SEMITONES[digit - 1]) % 12
    var accidental: Accidental? = null
    if (pc != naturalPc) {
        accidental = when {
            (naturalPc + 1) % 12 == pc -> Accidental.SHARP
            (naturalPc + 11) % 12 == pc -> Accidental.FLAT
            else -> Accidental.SHARP
        }
    }
    // 用户强制记号优先
    when (note.accidental) {
        Accidental.SHARP -> accidental = Accidental.SHARP
        Accidental.FLAT -> accidental = Accidental.FLAT
        else -> {}
    }
    // 调号内的升降音不另写记号
    if (accidental == Accidental.SHARP && letter in key.sharps) accidental = null
    if (accidental == Accidental.FLAT && letter in key.flats) accidental = null

    return JianpuGlyph(digit, dots, accidental)
}
