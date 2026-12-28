package com.musicsheet.tv.ui.practice.controllers

import android.util.Log
import com.musicsheet.tv.audio.SynthEngine
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Note
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.durationBeats
import com.musicsheet.tv.core.model.noteStartBeats
import com.musicsheet.tv.core.model.totalBeatsOf
import com.musicsheet.tv.ui.practice.follow.PlayableNote
import kotlin.math.max
import kotlin.math.min

// 播放器 + 节拍时钟 —— 移植自 Web player.ts
// 核心:beat 是唯一时间真值。音频时钟(SynthEngine 的样本时钟)驱动 beat 推进,
// 每帧 onTick(beat) 回调驱动 UI 动画。音频与动画同源(零漂移)。

/** 调度条目 */
private data class SchedEntry(
    val index: Int, val staff: ActiveStaff,
    val startBeat: Double, val endBeat: Double, val voiceBeats: Double,
)

enum class PlayerState { STOPPED, PLAYING, PAUSED }

class Player(private val synth: SynthEngine) {
    companion object { private const val TAG = "Player" }

    private var treble: List<Note> = emptyList()
    private var bass: List<Note> = emptyList()
    private var treblePiece: Piece? = null
    private var bassPiece: Piece? = null
    private var schedule: List<SchedEntry> = emptyList()
    private var totalBeats: Double = 0.0
    private var bpb: Double = 4.0

    private var bpm: Double = 100.0
    private var metroOn: Boolean = false
    private val clickScheduler = MetronomeClickScheduler()
    private var startBeat: Double = 0.0
    /** beat=0 对应的 synth 渲染时间轴位置(与 audibleTimeSec 同为"渲染样本时间"口径)。 */
    private var originSynthTime: Double = 0.0
    private var state: PlayerState = PlayerState.STOPPED

    /** 每帧回调(beat 当前位置) */
    var onTick: ((Double) -> Unit)? = null
    var onStateChange: ((PlayerState) -> Unit)? = null
    /** AB 开启时返回终点 B 的拍位(半开区间);null=整曲播放 */
    var endBeatProvider: (() -> Double?)? = null

    /** tickGen 守卫 ★:每次 playFrom 自增,旧的循环检测 gen 不匹配就停,防 AB seek 残留 */
    private val tickGen = java.util.concurrent.atomic.AtomicLong(0)

    fun setScore(trebleP: Piece, bassP: Piece) {
        treblePiece = trebleP
        bassPiece = bassP
        treble = trebleP.treble
        bass = bassP.bass
        bpb = com.musicsheet.tv.core.model.beatsPerBar(trebleP.time)
        schedule = computeSchedule(trebleP, bassP)
        // totalBeats = max(两组各自),snap 到小节
        val tb = max(totalBeatsOf(treble), totalBeatsOf(bass))
        totalBeats = com.musicsheet.tv.core.model.snapBeat(tb, bpb)
        Log.i(TAG, "setScore: treble=${treble.size} bass=${bass.size} totalBeats=$totalBeats bpb=$bpb")
    }

    fun setBpm(v: Double) { bpm = v }
    fun getState() = state
    fun getTotalBeats() = totalBeats
    fun getStartBeat() = startBeat

    /** 节拍器声音开关(与跟弹共用一套节拍器规则) */
    fun setMetro(on: Boolean) {
        metroOn = on
        clickScheduler.setMetroOn(on)
        synth.clearClicks()
        if (state == PlayerState.PLAYING) {
            clickScheduler.resyncAfter(getCurrentBeat())
            scheduleClicks()
        }
    }

    /** 导出可弹音符(与 playFrom 相同的过滤:非休止、未被延音线并掉);延音线逻辑只保留这一份 */
    fun playableNotes(): List<PlayableNote> {
        val out = ArrayList<PlayableNote>()
        for (e in schedule) {
            val notes = if (e.staff == ActiveStaff.TREBLE) treble else bass
            val n = notes.getOrNull(e.index) ?: continue
            if (n.midi == null || e.voiceBeats <= 0) continue
            out.add(PlayableNote(
                midi = n.midi,
                hand = if (e.staff == ActiveStaff.TREBLE) 'R' else 'L',
                startBeat = e.startBeat,
                endBeat = e.startBeat + e.voiceBeats,
                note = n,
            ))
        }
        return out
    }

    /** 当前 beat(可听音频时钟驱动:对齐扬声器实际出声,而非墙钟渲染时间) */
    fun getCurrentBeat(): Double {
        if (state != PlayerState.PLAYING) return startBeat
        val secPerBeat = 60.0 / bpm
        val elapsed = synth.audibleTimeSec() - originSynthTime
        // ★ Math.max 防 look-ahead 期间 UI 倒退
        val raw = max(startBeat, elapsed / secPerBeat)
        val limit = endBeatProvider?.invoke()
        return if (limit != null) min(raw, limit) else raw
    }

    /** 从指定 beat 开始播放 */
    fun playFrom(beat: Double) {
        if (schedule.isEmpty()) return
        val requestedBeat = if (beat >= totalBeats - com.musicsheet.tv.core.model.BEAT_EPS) 0.0 else beat
        synth.stop()
        synth.start()
        startBeat = max(0.0, min(requestedBeat, totalBeats))
        val endLimit = endBeatProvider?.invoke()
        val secPerBeat = 60.0 / bpm
        // 音频调度用渲染时钟(墙钟/PCM 样本时间);UI 的 getCurrentBeat 用 audibleTimeSec()。
        // 60ms look-ahead 缓冲
        val scheduleNow = synth.renderTimeSec()
        val startSynthTime = scheduleNow + 0.06
        // 音符实际落在 synth 样本流的 0.06 + noteStartSec;audibleTimeSec 是样本流已呈现位置,
        // 因此 beat=0 应映射到 0.06 - startBeat*secPerBeat(不能带 scheduleNow 墙钟偏移)。
        originSynthTime = 0.06 - startBeat * secPerBeat

        // 调度所有"在 beat 之后才结束"的音
        for (e in schedule) {
            if (e.endBeat <= startBeat) continue
            val notes = if (e.staff == ActiveStaff.TREBLE) treble else bass
            val n = notes.getOrNull(e.index) ?: continue
            if (n.midi == null || e.voiceBeats <= 0) continue  // 休止或 tie 静默
            // 该音实际起止(被 seek 切开的从 startBeat 补发剩余)
            val audibleStartBeat = max(e.startBeat, startBeat)
            // AB 区间外(起点 >= B)的音不调度,避免 AB 结束时漏出范围外的音
            if (endLimit != null && audibleStartBeat >= endLimit - com.musicsheet.tv.core.model.BEAT_EPS) continue
            val audibleEndBeat = if (endLimit != null) min(e.endBeat, endLimit) else e.endBeat
            val noteStartSec = (audibleStartBeat - startBeat) * secPerBeat
            val noteDurSec = (audibleEndBeat - audibleStartBeat) * secPerBeat
            if (noteDurSec > 0.01) {
                synth.noteOn(n.midi, startSynthTime - scheduleNow + noteStartSec, noteDurSec)
            }
        }
        state = PlayerState.PLAYING
        onStateChange?.invoke(state)
        // 节拍器声音:重设滚动调度并立刻排一次(否则第一拍可能来不及)
        clickScheduler.reset(
            startBeat = startBeat,
            countIn = 0.0,
            endBeat = endLimit ?: totalBeats,
            secPerBeat = secPerBeat,
            beatsPerBar = bpb,
            metroOn = metroOn,
        )
        scheduleClicks()
        // 启动 tick 循环(新 gen)
        val gen = tickGen.incrementAndGet()
        startTickLoop(gen)
        Log.i(TAG, "playFrom beat=$startBeat bpm=$bpm secPerBeat=$secPerBeat gen=$gen")
    }

    /**
     * 【P2-5】帧时钟驱动 tick 循环。
     *
     * 旧实现用 `Handler.postDelayed(16ms)` 固定轮询:① 不与 vsync 对齐,与屏幕刷新错拍会产生
     * 视觉抖动;② 在 60Hz 之外的刷新率(TV 常见 50/120Hz)上误差累积。
     *
     * 改用 `Choreographer.postFrameCallback` —— 与 Compose 的 `withFrameNanos` 同一帧时钟源
     * (二者底层都是 Choreographer),既保证与 vsync 对齐,又不需要把 Player 变成 Composable/协程作用域。
     * tickGen 守卫逻辑不变(旧循环 gen 不匹配即自然终止)。
     */
    private fun startTickLoop(gen: Long) {
        val choreographer = android.view.Choreographer.getInstance()
        val callback = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (gen != tickGen.get()) return  // ★ 旧循环停止
                if (state != PlayerState.PLAYING) return
                scheduleClicks()
                val beat = getCurrentBeat()
                onTick?.invoke(beat)
                // ★ onTick 回调里可能已经重启了播放(AB 到 B 点 → seek(A, andPlay=true) → playFrom
                //   自增 tickGen 并启动新循环)。此时**本(旧)回调必须立刻退出**,不能再往下走
                //   `beat >= totalBeats` 的自然结束分支 —— 否则会把刚启动的新播放误判为"曲子放完了",
                //   置 STOPPED 并回调 onStateChange,导致 AB 曲末循环被触发两次(实测日志:
                //   48.809 AB trigger → playFrom gen=4,紧接 48.895 又 onEnd → gen=5)。
                if (gen != tickGen.get()) return
                if (beat >= totalBeats) {
                    // 自然结束
                    state = PlayerState.STOPPED
                    onStateChange?.invoke(state)
                    return
                }
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)
    }

    /** 把未来 0.5 秒内的整数拍排入节拍器嗒声 */
    private fun scheduleClicks() {
        clickScheduler.schedule(synth.renderTimeSec()) { startSec, accent, _ ->
            synth.clickOn(startSec, accent)
        }
    }

    fun pause() {
        if (state != PlayerState.PLAYING) return
        startBeat = getCurrentBeat()
        synth.allOff()
        tickGen.incrementAndGet()  // 废掉旧循环
        state = PlayerState.PAUSED
        onStateChange?.invoke(state)
    }

    fun resume() { playFrom(startBeat) }

    fun stop() {
        synth.allOff()
        tickGen.incrementAndGet()
        startBeat = 0.0
        state = PlayerState.STOPPED
        onStateChange?.invoke(state)
    }

    /** seek 到指定 beat(andPlay=true 继续,否则暂停态) */
    fun seek(beat: Double, andPlay: Boolean) {
        val clamped = max(0.0, min(beat, totalBeats))
        if (andPlay) {
            playFrom(clamped)
        } else {
            synth.allOff()
            tickGen.incrementAndGet()
            startBeat = clamped
            state = PlayerState.PAUSED
            onTick?.invoke(startBeat)
            onStateChange?.invoke(state)
        }
    }

    // ── 调度表计算(移植 computeSchedule) ────────────────────────

    private fun computeSchedule(trebleP: Piece, bassP: Piece): List<SchedEntry> {
        val trebleSched = computeScheduleStaff(trebleP, ActiveStaff.TREBLE)
        val bassSched = computeScheduleStaff(bassP, ActiveStaff.BASS)
        return (trebleSched + bassSched).sortedBy { it.startBeat }
    }

    private fun computeScheduleStaff(piece: Piece, staff: ActiveStaff): List<SchedEntry> {
        val notes = if (staff == ActiveStaff.TREBLE) piece.treble else piece.bass
        if (notes.isEmpty()) return emptyList()
        val tmp = piece.copy(activeStaff = staff)
        val starts = noteStartBeats(tmp)
        val raw = notes.mapIndexed { i, n ->
            val d = durationBeats(n)
            // 和弦尾音 startBeat 与首音相同(noteStartBeats 已处理)，
            // endBeat 同样按自身时值算，和弦所有声部都要进入调度发声。
            Triple(starts[i], starts[i] + d, d)
        }
        // 时隙分组(同 chordId 连续)
        data class Slot(val a0: Int, val a1: Int)
        val slots = mutableListOf<Slot>()
        var i = 0
        while (i < notes.size) {
            val cid = notes[i].chordId
            if (cid != null) {
                var j = i
                while (j < notes.size && notes[j].chordId == cid) j++
                slots.add(Slot(i, j - 1)); i = j
            } else {
                slots.add(Slot(i, i)); i++
            }
        }
        val out = notes.mapIndexed { idx, _ ->
            SchedEntry(idx, staff, raw[idx].first, raw[idx].second, raw[idx].second - raw[idx].first)
        }.toMutableList()
        // tie 链处理
        for (si in slots.indices) {
            val (a0, a1) = slots[si].a0 to slots[si].a1
            for (ai in a0..a1) {
                if (!notes[ai].tieStart || notes[ai].midi == null) continue
                var addBeats = 0.0
                var curSi = si + 1
                var chainMidi = notes[ai].midi
                while (curSi < slots.size) {
                    val (b0, b1) = slots[curSi].a0 to slots[curSi].a1
                    var matchedIdx = -1
                    for (bi in b0..b1) {
                        if (notes[bi].tieEnd && notes[bi].midi == chainMidi) { matchedIdx = bi; break }
                    }
                    if (matchedIdx < 0) break
                    addBeats += out[matchedIdx].voiceBeats
                    // tieEnd 静默
                    val e = out[matchedIdx]
                    out[matchedIdx] = e.copy(voiceBeats = 0.0)
                    if (notes[matchedIdx].tieStart) {
                        curSi++
                        chainMidi = notes[matchedIdx].midi!!
                    } else break
                }
                val e = out[ai]
                out[ai] = e.copy(voiceBeats = e.voiceBeats + addBeats)
            }
        }
        return out
    }
}
