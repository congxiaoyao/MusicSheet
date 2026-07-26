package com.musicsheet.tv.core.model

// Score 数据模型 + rangeToPiece 窗口化 —— 移植自 Web score.ts

/** 单个小节:treble/bass 两组音符 */
data class MeasureData(
    val treble: List<Note> = emptyList(),
    val bass: List<Note> = emptyList(),
)

/** 曲谱元数据(整曲级,manifest.json) */
data class ScoreMeta(
    val id: String,
    val title: String,
    val key: KeySig,
    val time: TimeSig,
    val totalMeasures: Int,
    val viewMode: ViewMode,
    val updatedAt: Long,
)

/** 整曲。measures.size == totalMeasures */
data class Score(
    val meta: ScoreMeta,
    val measures: List<MeasureData>,
)

/** 空小节 */
fun emptyMeasure() = MeasureData()

/**
 * 把 score 第 [startMeasure] 起的 [count] 个小节拼成一个临时 Piece,供渲染/播放层使用。
 *
 * - measureCount = 实际能取到的小节数(count clamp 到末尾)
 * - treble/bass = 这 count 个小节的对应组依次拼接
 * - key/time = 整曲级
 * - 产出 trebleBeats/bassBeats 预设:按「小节固定容器」算,空/半填小节也占 bpb 拍,
 *   避免旧裸累加把空小节当 0 拍导致后续音前移。
 *
 * 移植自 score.ts:66-105。
 */
fun rangeToPiece(
    score: Score,
    startMeasure: Int,
    count: Int,
    activeStaff: ActiveStaff = ActiveStaff.TREBLE,
): Piece {
    val total = score.meta.totalMeasures
    val start = startMeasure.coerceIn(0, (total - 1).coerceAtLeast(0))
    val end = minOf(start + count, total)
    val realCount = maxOf(1, end - start)
    val bpb = beatsPerBar(score.meta.time)

    val treble = mutableListOf<Note>()
    val bass = mutableListOf<Note>()
    val trebleBeats = mutableListOf<Double>()
    val bassBeats = mutableListOf<Double>()

    for (i in start until end) {
        val m = score.measures.getOrNull(i) ?: emptyMeasure()
        // 固定容器基准:无论该小节填没填满,都占 bpb 拍
        val measureBase = (i - start) * bpb
        if (m.treble.isNotEmpty()) {
            // 复用 noteStartBeats 算「小节内累加」,再加 measureBase 得绝对起始拍
            val tmp = Piece(
                key = score.meta.key, time = score.meta.time, measureCount = 1,
                treble = m.treble, bass = m.bass, activeStaff = ActiveStaff.TREBLE,
            )
            val inBar = noteStartBeats(tmp)
            m.treble.forEachIndexed { k, n ->
                treble.add(n); trebleBeats.add(measureBase + inBar[k])
            }
        }
        if (m.bass.isNotEmpty()) {
            val tmp = Piece(
                key = score.meta.key, time = score.meta.time, measureCount = 1,
                treble = m.treble, bass = m.bass, activeStaff = ActiveStaff.BASS,
            )
            val inBar = noteStartBeats(tmp)
            m.bass.forEachIndexed { k, n ->
                bass.add(n); bassBeats.add(measureBase + inBar[k])
            }
        }
    }
    return Piece(
        key = score.meta.key, time = score.meta.time, measureCount = realCount,
        treble = treble, bass = bass, activeStaff = activeStaff,
        trebleBeats = trebleBeats, bassBeats = bassBeats,
    )
}
