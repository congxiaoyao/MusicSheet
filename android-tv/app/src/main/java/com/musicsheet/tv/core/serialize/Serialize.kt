package com.musicsheet.tv.core.serialize

import com.musicsheet.tv.core.model.Accidental
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Clef
import com.musicsheet.tv.core.model.DurationValue
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.KeySig
import com.musicsheet.tv.core.model.MeasureData
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.ScoreMeta
import com.musicsheet.tv.core.model.TimeSig
import com.musicsheet.tv.core.model.ViewMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

// 序列化:读取 Web 版的 .mscore / manifest.json / m{NNNN}.json。
// TV 版只读不写,故只实现 deserialize 方向,严格校验(对齐 serialize.ts 的 validate*)。

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

// ── wire DTO(JSON 字段名与 Web 一致) ────────────────────────────

@Serializable
private data class NoteDto(
    val midi: Int? = null,
    val duration: String,
    val dotted: Boolean,
    val accidental: String? = null,
    val tieStart: Boolean? = null,
    val tieEnd: Boolean? = null,
    val tuplet: TupletDto? = null,
    val chordId: String? = null,
)

@Serializable
private data class TupletDto(val actual: Int, val normal: Int, val groupId: String)

private fun parseDuration(s: String): DurationValue = when (s) {
    "whole" -> DurationValue.WHOLE
    "half" -> DurationValue.HALF
    "quarter" -> DurationValue.QUARTER
    "eighth" -> DurationValue.EIGHTH
    "sixteenth" -> DurationValue.SIXTEENTH
    "thirtysecond" -> DurationValue.THIRTYSECOND
    else -> throw SerializationException("无效时值: $s")
}

private fun parseAccidental(s: String?): Accidental? = when (s) {
    null -> null
    "sharp" -> Accidental.SHARP
    "flat" -> Accidental.FLAT
    "natural" -> Accidental.NATURAL
    else -> throw SerializationException("无效临时记号: $s")
}

private fun parseNote(dto: NoteDto, idx: Int): Note {
    val midi = dto.midi
    if (midi != null && (midi < 0 || midi > 127)) {
        throw SerializationException("第 ${idx + 1} 个音符音高无效: $midi")
    }
    return Note(
        midi = midi,
        duration = parseDuration(dto.duration),
        dotted = dto.dotted,
        accidental = parseAccidental(dto.accidental),
        tieStart = dto.tieStart ?: false,
        tieEnd = dto.tieEnd ?: false,
        tuplet = dto.tuplet?.let { TupletInfoWire(it.actual, it.normal, it.groupId) },
        chordId = dto.chordId,
    )
}

// 暴露 TupletInfo 别名(避免与 model.TupletInfo 循环命名)
private typealias TupletInfoWire = com.musicsheet.tv.core.model.TupletInfo

private fun parseKey(o: JsonObject): KeySig {
    val name = o["name"]?.jsonPrimitive?.contentOrNull
        ?: throw SerializationException("调号缺少 name")
    val kn = runCatching { KeyName.fromString(name) }.getOrNull()
        ?: throw SerializationException("无效调号名: $name")
    val tonic = o["tonic"]?.jsonPrimitive?.intOrNull
        ?: throw SerializationException("调号 tonic 无效")
    val sharps = o["sharps"]?.jsonArray?.map { it.jsonPrimitive.intOrNull ?: throw SerializationException("调号 sharps 无效") }
        ?: throw SerializationException("调号 sharps 无效")
    val flats = o["flats"]?.jsonArray?.map { it.jsonPrimitive.intOrNull ?: throw SerializationException("调号 flats 无效") }
        ?: throw SerializationException("调号 flats 无效")
    return KeySig(kn, tonic, sharps, flats)
}

private fun parseTime(o: JsonObject): TimeSig {
    val num = o["num"]?.jsonPrimitive?.intOrNull
        ?: throw SerializationException("拍号 num 无效")
    val den = o["den"]?.jsonPrimitive?.intOrNull
        ?: throw SerializationException("拍号 den 无效")
    if (num !in 1..32) throw SerializationException("无效拍号分子: $num")
    if (den !in listOf(1, 2, 4, 8, 16)) throw SerializationException("无效拍号分母: $den")
    return TimeSig(num, den)
}

private fun parseNotesArray(arr: JsonArray): List<Note> =
    arr.mapIndexed { i, e ->
        val dto = json.decodeFromJsonElement(NoteDto.serializer(), e)
        parseNote(dto, i)
    }

private fun parseMeasure(o: JsonObject, idx: Int): MeasureData {
    val treble = (o["treble"] as? JsonArray)?.let { parseNotesArray(it) } ?: emptyList()
    val bass = (o["bass"] as? JsonArray)?.let { parseNotesArray(it) } ?: emptyList()
    // 允许空小节 {"treble":[],"bass":[]} —— 真实数据中未录入的小节就是空(Web 服务端
    // 在写入时校验非空,但存储里允许空;TV 只读,接受空小节)
    return MeasureData(treble, bass)
}

// ── 对外反序列化 API ────────────────────────────────────────────

/** 解析单个小节 JSON(m{NNNN}.json 内容) */
fun deserializeMeasure(text: String): MeasureData {
    val obj = json.parseToJsonElement(text).jsonObject
    return parseMeasure(obj, 0)
}

/** 解析 manifest.json */
fun deserializeMeta(text: String): ScoreMeta {
    val o = json.parseToJsonElement(text).jsonObject
    val id = o["id"]?.jsonPrimitive?.contentOrNull
        ?: throw SerializationException("manifest 缺少 id")
    val title = o["title"]?.jsonPrimitive?.contentOrNull
        ?: throw SerializationException("manifest title 无效")
    val key = parseKey(o["key"]?.jsonObject ?: throw SerializationException("调号格式错误"))
    val time = parseTime(o["time"]?.jsonObject ?: throw SerializationException("拍号格式错误"))
    val totalMeasures = o["totalMeasures"]?.jsonPrimitive?.intOrNull
        ?: throw SerializationException("manifest totalMeasures 无效")
    if (totalMeasures !in 1..256) throw SerializationException("manifest totalMeasures 无效: $totalMeasures")
    val viewModeStr = o["viewMode"]?.jsonPrimitive?.contentOrNull
        ?: throw SerializationException("manifest viewMode 无效")
    val viewMode = when (viewModeStr) {
        "treble" -> ViewMode.TREBLE
        "bass" -> ViewMode.BASS
        "grand" -> ViewMode.GRAND
        "preview" -> ViewMode.PREVIEW
        else -> throw SerializationException("manifest viewMode 无效: $viewModeStr")
    }
    val updatedAt = o["updatedAt"]?.jsonPrimitive?.longOrNull
        ?: throw SerializationException("manifest updatedAt 无效")
    return ScoreMeta(id, title, key, time, totalMeasures, viewMode, updatedAt)
}

/** 解析整曲打包字符串(.mscore) */
fun deserializeScore(text: String): Score {
    val obj = json.parseToJsonElement(text).jsonObject
    val format = obj["format"]?.jsonPrimitive?.contentOrNull
    if (format != SCORE_FORMAT) {
        throw SerializationException("不是 MusicSheet 整曲文件(缺少 $SCORE_FORMAT 标识)")
    }
    val version = obj["version"]?.jsonPrimitive?.intOrNull
        ?: throw SerializationException("缺少版本号")
    if (version != SCORE_VERSION) {
        throw SerializationException("不支持的整曲版本 v$version(当前支持 v$SCORE_VERSION)")
    }
    val scoreObj = obj["score"]?.jsonObject ?: throw SerializationException("缺少整曲数据(score)")
    val meta = deserializeMeta(scoreObj["meta"].toString())
    val measuresRaw = scoreObj["measures"] as? JsonArray
        ?: throw SerializationException("整曲 measures 不是数组")
    if (measuresRaw.size != meta.totalMeasures) {
        throw SerializationException("整曲小节数(${measuresRaw.size})与 totalMeasures(${meta.totalMeasures})不符")
    }
    val measures = measuresRaw.mapIndexed { i, e -> parseMeasure(e.jsonObject, i) }
    return Score(meta, measures)
}

const val SCORE_FORMAT = "musicsheet-score"
const val SCORE_VERSION = 1
