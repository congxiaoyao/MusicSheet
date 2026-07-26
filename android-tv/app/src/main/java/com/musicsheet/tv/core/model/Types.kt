package com.musicsheet.tv.core.model

// 核心数据类型 —— 乐谱的共享模型(移植自 Web types.ts)
// TV 版只读不写,但保留完整字段语义以对齐规格。

/** 谱号 */
enum class Clef { TREBLE, BASS }

/** 视图模式:曲谱级属性 */
enum class ViewMode { TREBLE, BASS, GRAND, PREVIEW }

/** 临时记号。null = 遵循调号(用 Accidental? 表达) */
enum class Accidental { SHARP, FLAT, NATURAL }

/** 音符时值(以四分音符为单位) */
enum class DurationValue { WHOLE, HALF, QUARTER, EIGHTH, SIXTEENTH, THIRTYSECOND }

/** 连音组信息。三连音 = actual=3, normal=2 */
data class TupletInfo(
    val actual: Int,      // 实际音符数(时间位数)
    val normal: Int,      // 对应普通音符数
    val groupId: String,  // 同组唯一标识
)

/** 一个音符或休止符 */
data class Note(
    val midi: Int?,                         // null = 休止符
    val duration: DurationValue,
    val dotted: Boolean = false,
    val accidental: Accidental? = null,     // null = 遵循调号
    val tieStart: Boolean = false,
    val tieEnd: Boolean = false,
    val tuplet: TupletInfo? = null,
    val chordId: String? = null,            // 同 chordId = 同时发声(和弦)
)

/** 调号名称 */
enum class KeyName {
    C, G, D, A, E, B, F_SHARP,
    F, B_FLAT, E_FLAT, A_FLAT, D_FLAT, G_FLAT;

    companion object {
        /** JSON 字符串 → enum(对齐 Web 的 'F#'/'Bb' 等命名) */
        fun fromString(s: String): KeyName = when (s) {
            "C" -> C
            "G" -> G
            "D" -> D
            "A" -> A
            "E" -> E
            "B" -> B
            "F#" -> F_SHARP
            "F" -> F
            "Bb" -> B_FLAT
            "Eb" -> E_FLAT
            "Ab" -> A_FLAT
            "Db" -> D_FLAT
            "Gb" -> G_FLAT
            else -> throw IllegalArgumentException("无效调号名: $s")
        }
        /** enum → JSON 字符串(序列化回写时用,本期只读但保留) */
        fun wire(self: KeyName): String = when (self) {
            C -> "C"; G -> "G"; D -> "D"; A -> "A"; E -> "E"; B -> "B"
            F_SHARP -> "F#"; F -> "F"; B_FLAT -> "Bb"; E_FLAT -> "Eb"
            A_FLAT -> "Ab"; D_FLAT -> "Db"; G_FLAT -> "Gb"
        }
    }
}

data class KeySig(
    val name: KeyName,
    val tonic: Int,             // 大调主音字母索引(0=C..6=B)
    val sharps: List<Int>,      // 升号字母索引集合
    val flats: List<Int>,       // 降号字母索引集合
)

data class TimeSig(
    val num: Int,               // 每小节拍数
    val den: Int = 4,           // 以何种音符为一拍(固定 4)
)

/** 活跃谱表标记(Piece.notes 视图别名指向哪一组) */
enum class ActiveStaff { TREBLE, BASS }

/**
 * Piece:渲染/播放/时间表的视图模型。可由 rangeToPiece 产出(整曲窗口)。
 * 与 Web 不同:不用 notes 视图别名技巧,显式持有 [activeStaff] + [treble]/[bass] 两个列表。
 * [trebleBeats]/[bassBeats] 是 rangeToPiece 预算的绝对起始拍(固定容器:空小节也占 bpb)。
 */
data class Piece(
    val key: KeySig,
    val time: TimeSig,
    val measureCount: Int,
    val treble: List<Note>,
    val bass: List<Note>,
    val activeStaff: ActiveStaff = ActiveStaff.TREBLE,
    val trebleBeats: List<Double>? = null,
    val bassBeats: List<Double>? = null,
) {
    /** 活跃组 notes(对齐 Web piece.notes 语义) */
    val notes: List<Note> get() = if (activeStaff == ActiveStaff.BASS) bass else treble
    /** 活跃组的预设 beats */
    val activeBeats: List<Double>? get() = if (activeStaff == ActiveStaff.BASS) bassBeats else trebleBeats
    val clef: Clef get() = if (activeStaff == ActiveStaff.BASS) Clef.BASS else Clef.TREBLE
}

// ── 节拍基础数学(移植自 types.ts:94-121) ──────────────────────

/** 底层纯时值表(四分音符为单位),不含连音缩放 */
val DURATION_BASE: Map<DurationValue, Double> = mapOf(
    DurationValue.WHOLE to 4.0,
    DurationValue.HALF to 2.0,
    DurationValue.QUARTER to 1.0,
    DurationValue.EIGHTH to 0.5,
    DurationValue.SIXTEENTH to 0.25,
    DurationValue.THIRTYSECOND to 0.125,
)

/** 底层纯时值(不含连音缩放)。给「假想音符」场景用 */
fun noteValueBeats(d: DurationValue, dotted: Boolean): Double {
    val v = DURATION_BASE[d] ?: 1.0
    return if (dotted) v * 1.5 else v
}

/** 音符实际时值(含连音 tuplet 缩放)。三连音八分 = 0.5 × 2/3 = 1/3 */
fun durationBeats(note: Note): Double {
    var v = noteValueBeats(note.duration, note.dotted)
    if (note.tuplet != null) v = v * note.tuplet.normal.toDouble() / note.tuplet.actual
    return v
}

/** 每小节总拍数 = num × (4/den) */
fun beatsPerBar(time: TimeSig): Double = time.num * (4.0 / time.den)
