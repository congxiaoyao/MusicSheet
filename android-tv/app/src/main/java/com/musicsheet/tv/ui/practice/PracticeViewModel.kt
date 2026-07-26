package com.musicsheet.tv.ui.practice

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musicsheet.tv.audio.SynthEngine
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.data.ScoreRepository
import com.musicsheet.tv.data.remote.ScoreApi
import com.musicsheet.tv.data.settings.ServerConfig
import com.musicsheet.tv.ui.practice.controllers.Player
import com.musicsheet.tv.ui.practice.controllers.PlayerState
import com.musicsheet.tv.ui.practice.widgets.HandFilter
import com.musicsheet.tv.ui.practice.widgets.PlayState
import com.musicsheet.tv.render.ScoreMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

// 练琴页状态
data class PracticeUiState(
    val loading: Boolean = true,
    val score: Score? = null,
    val error: String? = null,
    val playState: PlayState = PlayState.STOPPED,
    val currentBeat: Float = 0f,
    val handFilter: HandFilter = HandFilter.BOTH,
    val metroOn: Boolean = true,
    val baseBpm: Int = 100,
    val speed: Float = 1.0f,
    val abState: AbState = AbState(),
    val abPausing: Boolean = false,  // AB 间隔停顿中
    val scoreMode: ScoreMode = ScoreMode.STAFF,  // 谱面模式
    val settingsOpen: Boolean = false,  // 设置浮层开
    val metroPulse: Boolean = false,  // 节拍器脉冲(整拍触发,100ms)
    val keyLabels: com.musicsheet.tv.ui.practice.widgets.KeyLabels = com.musicsheet.tv.ui.practice.widgets.KeyLabels.NAME,
    val fingering: com.musicsheet.tv.ui.practice.coords.FingeringMode = com.musicsheet.tv.ui.practice.coords.FingeringMode.FOLLOW,
    val scoreWidthDp: Int = 900,  // 谱面宽度(640-1056)
    val abPanelOpen: Boolean = false,  // AB 面板开
    val whiteW: Float = 44f,  // 键宽(影响键盘+瀑布对齐)
    val seekMode: Boolean = false,  // 谱表 seek 模式(小节光标)
    val cursorMeasure: Int = 0,  // seek 光标所在小节
    val abGridCursor: Int = 0,  // AB 网格光标小节
    val abGridMarking: Boolean = false,  // AB 网格标记模式
    val refreshTick: Int = 0,  // 暂停态强制刷新键盘/瀑布高亮的计数器(对齐 Web 暂停态 dispatchFrame)
)

class PracticeViewModel(app: Application) : AndroidViewModel(app) {
    companion object { private const val TAG = "PracticeVM" }

    private var api = ScoreApi(OkHttpClient()) { ServerConfig.DEFAULT_BASE_URL }
    private var repo = ScoreRepository(api)
    private val synth = SynthEngine()
    private val player = Player(synth)
    private var currentScoreId: String? = null
    // wake lock:播放时防息屏(对齐 03 §4.7)
    private val wakeLock: android.os.PowerManager.WakeLock by lazy {
        val pm = getApplication<android.app.Application>().getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "MusicSheetTV:practice")
    }

    private val _state = MutableStateFlow(PracticeUiState())
    val state: StateFlow<PracticeUiState> = _state.asStateFlow()

    init {
        // 接 Player 的回调
        var lastMetroBeat = -1  // primed 守卫:首次 onTick 不脉冲(对齐 Web metronome.ts primed)
        player.onTick = fun(beat: Double) {
            // ★ AB 循环检查:在派发 UI 之前判定是否到 B 点
            val st = _state.value
            if (st.abState.on && st.abState.selection != null && !st.abPausing) {
                val bpb = com.musicsheet.tv.core.model.beatsPerBar(st.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
                val range = selectionToRange(st.abState.selection!!, bpb)
                if (shouldTriggerAbLoop(beat, range)) {
                    triggerAbLoop(range)
                    return  // 触发后不再派发本帧
                }
            }
            // 节拍器脉冲:整拍变化时触发(primed 守卫:首次不脉冲)
            if (st.metroOn) {
                val beatFloor = beat.toInt()
                if (beatFloor != lastMetroBeat && lastMetroBeat >= 0) {
                    _state.value = _state.value.copy(metroPulse = true)
                    // 100ms 后清除(对齐 Web PULSE_MS=100)
                    viewModelScope.launch {
                        kotlinx.coroutines.delay(100)
                        _state.value = _state.value.copy(metroPulse = false)
                    }
                }
                lastMetroBeat = beatFloor
            }
            _state.value = _state.value.copy(currentBeat = beat.toFloat())
        }
        player.onStateChange = { ps ->
            val playState = when (ps) {
                PlayerState.STOPPED -> PlayState.STOPPED
                PlayerState.PLAYING -> PlayState.PLAYING
                PlayerState.PAUSED -> PlayState.PAUSED
            }
            // 播放结束(STOPPED):复位 currentBeat=0 + 刷新一帧清键盘高亮(对齐 Web onEnd onTick(0)+clearHighlight)
            // 注:经 emulator bisect 验证,该重置只在自然结束(beat 达 totalBeats)时触发,
            //   不会在播放中把 currentBeat 钉死(播放卡顿是 AudioTrack 阻塞的预存问题,与此无关)。
            if (ps == PlayerState.STOPPED) {
                _state.value = _state.value.copy(
                    playState = playState,
                    currentBeat = 0f,
                    refreshTick = _state.value.refreshTick + 1,
                )
            } else {
                _state.value = _state.value.copy(playState = playState)
            }
        }
    }

    /**
     * AB 循环触发:到 B 点时,若有 interval 则停顿 N 拍(baseBpm 计时)再跳回 A,否则立即跳。
     * 移植自 practice-app.ts triggerAbLoop + seekAndDispatch。
     * ★ 接 Player.seek(andPlay=true),tickGen 守卫自动废掉旧循环防残留。
     */
    private fun triggerAbLoop(range: AbRange) {
        val st = _state.value
        val delayMs = intervalDelayMs(st.abState.intervalBeats, st.baseBpm.toDouble())
        Log.i(TAG, "AB trigger: B=${range.b} interval=${st.abState.intervalBeats}拍 delayMs=$delayMs")
        if (delayMs <= 0L) {
            // 立即跳回 A
            seekAndDispatch(range.a)
        } else {
            // 间隔停顿:暂停 → 延迟 → 跳回 A
            _state.value = _state.value.copy(abPausing = true)
            player.pause()
            viewModelScope.launch {
                kotlinx.coroutines.delay(delayMs)
                _state.value = _state.value.copy(abPausing = false)
                seekAndDispatch(range.a)
            }
        }
    }

    /** seek 到 A 并立即派发一帧(不等下一帧 rAF,避免 B 处冻结) */
    private fun seekAndDispatch(beat: Double) {
        Log.i(TAG, "AB seekAndDispatch beat=$beat")
        player.seek(beat, true)
    }

    // ── AB 控制 ──────────────────────────────────────────────────

    /** 开关 AB 循环。首次开启无选区时自动选整曲(对齐 Web practice-app.ts:519-522) */
    fun toggleAb() {
        val st = _state.value
        val newOn = !st.abState.on
        var newSel = st.abState.selection
        if (newOn && newSel == null && st.score != null) {
            newSel = fullPieceSelection(st.score!!.meta.totalMeasures)
        }
        val newAb = st.abState.copy(on = newOn, selection = newSel)
        _state.value = _state.value.copy(abState = newAb, abPausing = false)
        saveAb()
        Log.i(TAG, "toggleAb on=$newOn sel=$newSel")
    }

    /** 开关 AB 面板 */
    fun toggleAbPanel() {
        _state.value = _state.value.copy(abPanelOpen = !_state.value.abPanelOpen)
    }

    /** 用预设设选区(整曲/前半/后半)并开启循环 */
    fun setAbPreset(preset: String) {
        val total = _state.value.score?.meta?.totalMeasures ?: return
        val sel = when (preset) {
            "full" -> fullPieceSelection(total)
            "first" -> AbSelection(0, (total / 2 - 1).coerceAtLeast(0))
            "second" -> AbSelection((total / 2).coerceAtMost(total - 1), total - 1)
            else -> return
        }
        _state.value = _state.value.copy(abState = _state.value.abState.copy(selection = sel, on = true), abGridMarking = false)
        saveAb()
        Log.i(TAG, "setAbPreset $preset → $sel")
    }

    /** 进入 AB 网格标记模式(OK 第一次标 A,第二次标 B) */
    fun toggleAbGridMarking() {
        val newMarking = !_state.value.abGridMarking
        _state.value = _state.value.copy(abGridMarking = newMarking, abGridCursor = _state.value.cursorMeasure)
        Log.i(TAG, "toggleAbGridMarking marking=$newMarking")
    }

    /** 网格模式下移动光标 */
    fun moveAbGrid(delta: Int) {
        if (!_state.value.abGridMarking) return
        val total = _state.value.score?.meta?.totalMeasures ?: return
        _state.value = _state.value.copy(abGridCursor = (_state.value.abGridCursor + delta).coerceIn(0, total - 1))
    }

    /** 网格模式 OK:第一次标 A(存起点),第二次标 B(存终点,归一化,开启循环) */
    fun confirmAbGrid() {
        val st = _state.value
        if (!st.abGridMarking) return
        val cursor = st.abGridCursor
        val existing = st.abState.selection
        if (existing == null || !st.abState.on) {
            // 标 A
            _state.value = st.copy(abState = st.abState.copy(selection = AbSelection(cursor, cursor), on = false))
            Log.i(TAG, "confirmAbGrid A=$cursor")
        } else {
            // 标 B(归一化)
            val sel = normalizeSelection(AbSelection(existing.startMeasure, cursor))
            _state.value = st.copy(abState = st.abState.copy(selection = sel, on = true), abGridMarking = false)
            saveAb()
            Log.i(TAG, "confirmAbGrid B=$cursor → $sel")
        }
    }

    /** 持久化当前 AB 状态到 DataStore */
    private fun saveAb() {
        val sid = currentScoreId ?: return
        val ab = _state.value.abState
        viewModelScope.launch {
            com.musicsheet.tv.data.settings.PracticePrefs.saveAbState(getApplication(), sid, ab)
        }
    }

    /** 设置 AB 选区(标记 A 点 + B 点,自动归一化) */
    fun setAbSelection(start: Int, end: Int) {
        val sel = normalizeSelection(AbSelection(start, end))
        _state.value = _state.value.copy(abState = _state.value.abState.copy(selection = sel, on = true))
        Log.i(TAG, "setAbSelection $sel")
    }

    /** 设置间隔(0-8 步进 0.5) */
    fun setAbInterval(beats: Double) {
        val clamped = beats.coerceIn(0.0, 8.0)
        _state.value = _state.value.copy(abState = _state.value.abState.copy(intervalBeats = clamped))
        saveAb()
        Log.i(TAG, "setAbInterval $clamped")
    }

    /** 清除 AB 选区(关循环+清选区) */
    fun clearAbSelection() {
        _state.value = _state.value.copy(abState = AbState(on = false, selection = null, intervalBeats = _state.value.abState.intervalBeats))
        saveAb()
        Log.i(TAG, "clearAbSelection")
    }

    // ── 设置 ──────────────────────────────────────────────────────

    /** 开关设置浮层 */
    fun toggleSettings() {
        _state.value = _state.value.copy(settingsOpen = !_state.value.settingsOpen)
    }

    /** 切换谱面模式(staff/jianpu/both) */
    fun setScoreMode(mode: ScoreMode) {
        _state.value = _state.value.copy(scoreMode = mode, settingsOpen = false)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveScoreMode(getApplication(), mode.name) }
        Log.i(TAG, "setScoreMode $mode")
    }

    /** 切换键面标注(name/solfege/octave/none) */
    fun setKeyLabels(labels: com.musicsheet.tv.ui.practice.widgets.KeyLabels) {
        _state.value = _state.value.copy(keyLabels = labels)
        Log.i(TAG, "setKeyLabels $labels")
    }

    /** 切换指法(cfixed 移调/follow 原调) */
    fun setFingering(f: com.musicsheet.tv.ui.practice.coords.FingeringMode) {
        _state.value = _state.value.copy(fingering = f)
        Log.i(TAG, "setFingering $f")
    }

    /** 切换谱面宽度(640-1056) */
    fun setScoreWidth(widthDp: Int) {
        val clamped = widthDp.coerceIn(640, 1056)
        _state.value = _state.value.copy(scoreWidthDp = clamped)
        Log.i(TAG, "setScoreWidth $clamped")
    }

    /** 切换键宽(影响键盘+瀑布对齐,16-80) */
    fun setWhiteW(w: Float) {
        val clamped = w.coerceIn(16f, 80f)
        _state.value = _state.value.copy(whiteW = clamped)
        Log.i(TAG, "setWhiteW $clamped")
    }

    // ── 谱表 seek(TV 小节光标) ──────────────────────────────────

    /** 进入/退出 seek 模式。进入时光标定位到当前 beat 所在小节 */
    fun toggleSeekMode() {
        val st = _state.value
        if (st.seekMode) {
            _state.value = _state.value.copy(seekMode = false)
        } else {
            val bpb = com.musicsheet.tv.core.model.beatsPerBar(st.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
            val m = com.musicsheet.tv.core.model.measureOfBeat(st.currentBeat.toDouble(), bpb)
            _state.value = _state.value.copy(seekMode = true, cursorMeasure = m)
        }
        Log.i(TAG, "toggleSeekMode seekMode=${_state.value.seekMode}")
    }

    /** seek 模式下移动光标(±1 小节,clamp 到 [0, totalMeasures-1]) */
    fun moveCursor(delta: Int) {
        if (!_state.value.seekMode) return
        val total = _state.value.score?.meta?.totalMeasures ?: return
        val newM = (_state.value.cursorMeasure + delta).coerceIn(0, total - 1)
        _state.value = _state.value.copy(cursorMeasure = newM)
        Log.i(TAG, "moveCursor delta=$delta → measure=$newM")
    }

    /** 确认 seek:跳到光标小节开头并退出 seek 模式 */
    fun confirmSeek() {
        if (!_state.value.seekMode) return
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(_state.value.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
        val beat = _state.value.cursorMeasure * bpb
        _state.value = _state.value.copy(seekMode = false)
        player.seek(beat, _state.value.playState == PlayState.PLAYING)
        // 暂停态立即更新 beat
        if (_state.value.playState != PlayState.PLAYING) {
            _state.value = _state.value.copy(currentBeat = beat.toFloat())
        }
        Log.i(TAG, "confirmSeek measure=${_state.value.cursorMeasure} beat=$beat")
    }

    fun load(scoreId: String) {
        viewModelScope.launch {
            currentScoreId = scoreId
            _state.value = _state.value.copy(loading = true, error = null)
            try {
                // 从 DataStore 读服务器地址(对齐 LibraryViewModel,用库页配置的地址)
                val savedUrl = runCatching {
                    ServerConfig.baseUrlFlow(getApplication()).first()
                }.getOrDefault(ServerConfig.DEFAULT_BASE_URL)
                api = ScoreApi(OkHttpClient()) { savedUrl }
                repo = ScoreRepository(api)
                android.util.Log.i(TAG, "load baseUrl=$savedUrl")
                // 读持久化偏好(全局 + 每曲 BPM)
                val prefs: com.musicsheet.tv.data.settings.PracticePrefs.GlobalPrefs? = runCatching {
                    com.musicsheet.tv.data.settings.PracticePrefs.globalFlow(getApplication()).first()
                }.getOrNull()
                val perScoreBpm: Int = runCatching {
                    com.musicsheet.tv.data.settings.PracticePrefs.bpmFlow(getApplication(), scoreId).first()
                }.getOrDefault(100)
                val bpm: Int = prefs?.baseBpm ?: perScoreBpm
                val mode: com.musicsheet.tv.render.ScoreMode = prefs?.scoreMode?.let {
                    runCatching { com.musicsheet.tv.render.ScoreMode.valueOf(it) }.getOrNull()
                } ?: com.musicsheet.tv.render.ScoreMode.STAFF
                _state.value = _state.value.copy(
                    baseBpm = bpm,
                    metroOn = prefs?.metroOn ?: true,
                    scoreMode = mode,
                )
                // 读每曲 AB 状态
                val abStr = runCatching {
                    com.musicsheet.tv.data.settings.PracticePrefs.abFlow(getApplication(), scoreId).first()
                }.getOrNull()
                val abState = com.musicsheet.tv.data.settings.PracticePrefs.parseAbState(abStr)
                if (abState.selection != null) {
                    _state.value = _state.value.copy(abState = abState)
                    Log.i(TAG, "loaded AB state: $abState")
                }

                val score = repo.getScore(scoreId)
                _state.value = _state.value.copy(loading = false, score = score)
                // 设置播放器乐谱
                val trebleP = rangeToPiece(score, 0, score.meta.totalMeasures, ActiveStaff.TREBLE)
                val bassP = rangeToPiece(score, 0, score.meta.totalMeasures, ActiveStaff.BASS)
                player.setScore(trebleP, bassP)
                player.setBpm(bpm.toDouble())
                Log.i(TAG, "loaded scoreId=$scoreId totalBeats=${player.getTotalBeats()} bpm=$bpm mode=$mode")
            } catch (e: Exception) {
                Log.e(TAG, "load failed", e)
                _state.value = _state.value.copy(loading = false, error = e.message ?: "加载失败")
            }
        }
    }

    fun togglePlay() {
        val cur = _state.value.playState
        Log.i(TAG, "togglePlay from $cur, beat=${_state.value.currentBeat}")
        when (cur) {
            PlayState.PLAYING -> {
                player.pause()
                releaseWakeLock()
            }
            PlayState.STOPPED -> {
                player.playFrom(0.0)
                acquireWakeLock()
            }
            PlayState.PAUSED -> {
                player.resume()
                acquireWakeLock()
            }
        }
    }

    private fun acquireWakeLock() {
        try { if (!wakeLock.isHeld) wakeLock.acquire(60 * 60 * 1000L /*1h*/) } catch (e: Exception) { Log.w(TAG, "wakeLock acquire failed", e) }
    }
    private fun releaseWakeLock() {
        try { if (wakeLock.isHeld) wakeLock.release() } catch (e: Exception) {}
    }

    fun setHandFilter(hf: HandFilter) {
        // 切手过滤:递增 refreshTick 触发 activeKeys 重算(对齐 Web onHand 暂停态 dispatchFrame,防残留高亮)
        _state.value = _state.value.copy(handFilter = hf, refreshTick = _state.value.refreshTick + 1)
    }
    fun toggleMetro() {
        val newOn = !_state.value.metroOn
        _state.value = _state.value.copy(metroOn = newOn)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveMetro(getApplication(), newOn) }
    }

    /** 速度调节:speed → baseBpm×speed → Player.setBpm。播放中变更则 seek 重调度 */
    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.4f, 1.6f)
        _state.value = _state.value.copy(speed = clamped)
        val effectiveBpm = _state.value.baseBpm.toDouble() * clamped
        player.setBpm(effectiveBpm)
        Log.i(TAG, "setSpeed=$clamped effectiveBpm=$effectiveBpm")
        // 播放中变更 speed:从当前位置重新调度(对齐 Web practice-app.ts:584-587)
        if (_state.value.playState == PlayState.PLAYING) {
            player.seek(player.getCurrentBeat(), true)
        }
    }

    override fun onCleared() {
        super.onCleared()
        releaseWakeLock()
        player.stop()
        synth.stop()
    }
}
