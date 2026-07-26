package com.musicsheet.tv.render.glyph

// SMuFL 字形:码点常量 + 字宽表 —— 移植自 Web glyphs.ts
// 字形码点来自 Bravura(SMuFL),字宽(advance,staff space 单位)来自 Bravura metadata。

/** SMuFL 字形码点(常用字形,提前求值) */
object Glyph {
    const val G_CLEF = "\uE050"
    const val F_CLEF = "\uE062"
    const val NOTEHEAD_BLACK = "\uE0A4"
    const val NOTEHEAD_HALF = "\uE0A3"
    const val NOTEHEAD_WHOLE = "\uE0A2"
    const val NOTE_WHOLE = "\uE1D2"
    const val FLAG_8TH_UP = "\uE240"
    const val FLAG_8TH_DOWN = "\uE241"
    const val FLAG_16TH_UP = "\uE242"
    const val FLAG_16TH_DOWN = "\uE243"
    const val FLAG_32ND_UP = "\uE244"
    const val FLAG_32ND_DOWN = "\uE245"
    const val STEM = "\uE210"
    const val AUGMENTATION_DOT = "\uE1E7"
    const val ACCIDENTAL_SHARP = "\uE262"
    const val ACCIDENTAL_FLAT = "\uE260"
    const val ACCIDENTAL_NATURAL = "\uE261"
    const val REST_WHOLE = "\uE4E3"
    const val REST_HALF = "\uE4E4"
    const val REST_QUARTER = "\uE4E5"
    const val REST_8TH = "\uE4E6"
    const val REST_16TH = "\uE4E7"
    const val REST_32ND = "\uE4E8"
    const val LEDGER_LINE = "\uE022"
    const val BRACE = "\uE000"

    /** 拍号数字 0-9 */
    fun timeSig(d: Int): String = when (d) {
        0 -> "\uE080"; 1 -> "\uE081"; 2 -> "\uE082"; 3 -> "\uE083"; 4 -> "\uE084"
        5 -> "\uE085"; 6 -> "\uE086"; 7 -> "\uE087"; 8 -> "\uE088"; 9 -> "\uE089"
        else -> "\uE080"
    }
}

/** 字形前进宽度(staff space 单位,em = 4 staff spaces)。来自 Bravura metadata。 */
val ADV: Map<String, Double> = mapOf(
    "gClef" to 2.684, "fClef" to 2.736,
    "accidentalSharp" to 0.996, "accidentalFlat" to 0.904, "accidentalNatural" to 0.672,
    "noteWhole" to 1.836, "noteheadBlack" to 1.18, "noteheadHalf" to 1.18, "noteheadWhole" to 1.688,
    "flag8thUp" to 1.056, "flag8thDown" to 1.224, "flag16thUp" to 1.116, "flag16thDown" to 1.168,
    "flag32ndUp" to 1.048, "flag32ndDown" to 1.096,
    "augmentationDot" to 0.4,
    "timeSigDigit" to 1.88,
)

/** 某字形 advance 宽度(staff space 单位),未知字形默认 1.2 */
fun advanceSS(name: String): Double = ADV[name] ?: 1.2
