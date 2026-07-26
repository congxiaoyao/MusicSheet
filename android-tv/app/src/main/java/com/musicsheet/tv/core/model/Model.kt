package com.musicsheet.tv.core.model

// 节拍数学 —— 移植自 Web model.ts(只读相关部分,不含编辑 appendNote/popNote)
// 注意:所有浮点边界比较都用 [BEAT_EPS] 吸收累加误差。

/**
 * 浮点鲁棒阈值。tuplet(三连音 0.1666..)、附点等非 2 的幂时值累加产生 ~1e-16 误差,
 * 让「恰填满小节/拍边界」的拍位(如 3.9999 而非 4.0)在 floor/%/比较时误判。
 * EPS=1e-6:够吸收累加误差,又远小于最小时值粒度(三十二分=0.125)。
 */
const val BEAT_EPS: Double = 1e-6

/** 把接近网格点(beat 整数倍于 grid)的拍位吸附到精确网格值。 */
fun snapBeat(beat: Double, grid: Double): Double {
    val k = Math.round(beat / grid)
    return if (Math.abs(beat - k * grid) < BEAT_EPS) k * grid else beat
}

/** 拍位 → 所在小节序号(0-based)。浮点鲁棒。 */
fun measureOfBeat(beat: Double, bpb: Double): Int {
    return Math.floor(snapBeat(beat, bpb) / bpb).toInt()
}

/** 拍位 → 所属拍组(beatGroup)序号。beatGroup=每组八分音符数(4/4→2, 6/8→3)。 */
fun beatGroupIndexOf(beat: Double, beatGroup: Int): Int {
    val groupWidth = beatGroup / 2.0
    return Math.floor(snapBeat(beat, groupWidth) / groupWidth).toInt()
}

/** 当前音是否是和弦「尾音」——同 chordId 且前一音也同 chordId。 */
fun isChordTail(note: Note, prev: Note?): Boolean {
    return note.chordId != null && prev?.chordId == note.chordId
}

/** 给定一组音符算总拍数(不含和弦尾音)。供 player 分别算 treble/bass 用。 */
fun totalBeatsOf(notes: List<Note>): Double {
    var sum = 0.0
    for (i in notes.indices) {
        if (isChordTail(notes[i], if (i > 0) notes[i - 1] else null)) continue
        sum += durationBeats(notes[i])
    }
    return sum
}

/**
 * 计算每个音符累计的「起始拍」(从 0 开始)。和弦尾音与首音同时,startBeat = 首音 startBeat。
 *
 * 范围视图优化:若 piece 带 activeBeats(rangeToPiece 预算),直接返回预设值 ——
 * 这些值按「小节固定容器」算,空/半填小节也占 bpb 拍,避免旧裸累加把空小节当 0 拍导致后续音前移。
 * 无预设(单行 piece/示例)走裸累加。
 *
 * 移植自 model.ts:164-211。TV 版只读不写,故简化了「preset < notes」(appendNote 后)分支。
 */
fun noteStartBeats(piece: Piece): List<Double> {
    val notes = piece.notes
    if (notes.isEmpty()) return emptyList()

    val preset = piece.activeBeats
    // 长度匹配:全用预算
    if (preset != null && preset.size == notes.size) return preset
    // 预算比 notes 长(理论上 TV 只读不会发生,但防御):截取
    if (preset != null && preset.size > notes.size) return preset.subList(0, notes.size)

    val starts = ArrayList<Double>(notes.size)

    // 若有非空预设但短于 notes(TV 只读不会发生),从预设末尾接续 —— 这里仍保留逻辑保险
    if (preset != null && preset.isNotEmpty() && preset.size < notes.size) {
        for (i in preset.indices) starts.add(preset[i])
        val lastPresetIdx = preset.size - 1
        val lastNote = notes[lastPresetIdx]
        var acc = preset[lastPresetIdx] +
            if (isChordTail(lastNote, if (lastPresetIdx > 0) notes[lastPresetIdx - 1] else null)) 0.0
            else durationBeats(lastNote)
        var curChordStart = if (lastNote.chordId != null) preset[lastPresetIdx] else 0.0
        for (i in preset.size until notes.size) {
            val n = notes[i]
            val tail = isChordTail(n, if (i > 0) notes[i - 1] else null)
            if (tail) {
                starts.add(curChordStart)
            } else {
                starts.add(acc)
                if (n.chordId != null) curChordStart = acc
                acc += durationBeats(n)
            }
        }
        return starts
    }

    // 无预设(单行 piece/示例):从 0 裸累加
    var acc = 0.0
    var curChordStart = 0.0
    for (i in notes.indices) {
        val n = notes[i]
        val tail = isChordTail(n, if (i > 0) notes[i - 1] else null)
        if (tail) {
            starts.add(curChordStart)
        } else {
            starts.add(acc)
            if (n.chordId != null) curChordStart = acc
            acc += durationBeats(n)
        }
    }
    return starts
}

/** 总拍数(当前活跃组)。末音若是和弦尾音,算到和弦首音之后。 */
fun totalBeats(piece: Piece): Double {
    val notes = piece.notes
    if (notes.isEmpty()) return 0.0
    val starts = noteStartBeats(piece)
    val lastIdx = notes.lastIndex
    val last = notes[lastIdx]
    val tail = isChordTail(last, if (lastIdx > 0) notes[lastIdx - 1] else null)
    if (!tail) return starts[lastIdx] + durationBeats(last)
    val cid = last.chordId
    var headIdx = lastIdx
    while (headIdx > 0 && notes[headIdx - 1].chordId == cid) headIdx--
    return starts[headIdx] + durationBeats(notes[headIdx])
}

/** 两组(treble+bass)并行播放的总拍数 = max(两组各自拍数)。播放层用这个。 */
fun totalBeatsBoth(piece: Piece): Double =
    maxOf(totalBeatsOf(piece.treble), totalBeatsOf(piece.bass))

// ── 连音组/和弦组扫描(渲染层消费) ──────────────────────────────

data class TupletRange(
    val startIdx: Int, val endIdx: Int,
    val actual: Int, val normal: Int, val groupId: String,
)

/** 扫描 notes,按 tuplet.groupId 聚合出连音组范围(相邻同 groupId 的音归为一组)。 */
fun tupletGroups(piece: Piece): List<TupletRange> {
    val notes = piece.notes
    val groups = mutableListOf<TupletRange>()
    var i = 0
    while (i < notes.size) {
        val t = notes[i].tuplet
        if (t == null) { i++; continue }
        var j = i
        while (j < notes.size && notes[j].tuplet?.groupId == t.groupId) j++
        groups.add(TupletRange(i, j - 1, t.actual, t.normal, t.groupId))
        i = j
    }
    return groups
}

data class ChordRange(val startIdx: Int, val endIdx: Int, val groupId: String)

/** 和弦组范围。连续同 chordId 归为一组;孤立 chordId 也归一组。 */
fun chordGroups(piece: Piece): List<ChordRange> {
    val notes = piece.notes
    val groups = mutableListOf<ChordRange>()
    var i = 0
    while (i < notes.size) {
        val cid = notes[i].chordId
        if (cid == null) { i++; continue }
        var j = i
        while (j < notes.size && notes[j].chordId == cid) j++
        groups.add(ChordRange(i, j - 1, cid))
        i = j
    }
    return groups
}
