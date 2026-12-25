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
    /**
     * 【P2-5】当前小节号(0-based)。仅在过小节时变化,供顶栏"第 N/M 小节"与进度条分档用。
     * 高频 beat 已拆到独立的 [PracticeViewModel.beat] flow —— 旧实现把 currentBeat 放在本 state 里,
     * 每帧 copy 会让顶栏/设置浮层/AB 网格等静态 UI 一起重组。
     */
    val currentMeasure: Int = 0,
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
    /** 【P1-3】AB 网格标记阶段:false=等待标 A,true=已标 A 等待标 B。显式状态机,不靠 abState.on 推断。 */
    val abMarkingB: Boolean = false,
    /** 【P1-3】已标定的 A 小节(等待 B 确认期间暂存)。 */
    val abPendingA: Int? = null,
    val refreshTick: Int = 0,  // 暂停态强制刷新键盘/瀑布高亮的计数器(对齐 Web 暂停态 dispatchFrame)
)

class PracticeViewModel(app: Application) : AndroidViewModel(app) {
    companion object { private const val TAG = "PracticeVM" }

    private var api = ScoreApi(OkHttpClient()) { ServerConfig.DEFAULT_BASE_URL }
    private var repo = ScoreRepository(api)
    private val synth = SynthEngine()
    private val player = Player(synth)
    private var currentScoreId: String? = null
    /** 左右切播放头时的"停顿 500ms 后续播"任务。 */
    private var playheadResumeJob: kotlinx.coroutines.Job? = null
    // wake lock:播放时防息屏(对齐 03 §4.7)
    private val wakeLock: android.os.PowerManager.WakeLock by lazy {
        val pm = getApplication<android.app.Application>().getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        pm.newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "MusicSheetTV:practice")
    }

    private val _state = MutableStateFlow(PracticeUiState())
    val state: StateFlow<PracticeUiState> = _state.asStateFlow()

    /**
     * 【P2-5】高频 beat 独立 flow(每帧更新)。
     * 与 [state] 解耦 —— 只有真正逐帧绘制的组件(谱面/瀑布/键盘)才订阅它,
     * 顶栏/设置浮层只看 [PracticeUiState.currentMeasure](过小节才变),避免整屏重组。
     */
    private val _beat = MutableStateFlow(0f)
    val beat: StateFlow<Float> = _beat.asStateFlow()

    /** 当前 beat(非 Compose 路径读取用,如 AB 判定/seek)。 */
    private val currentBeat: Float get() = _beat.value

    /** 统一写 beat:同步更新高频 flow,并在跨小节时才同步 state.currentMeasure。 */
    private fun publishBeat(b: Double) {
        _beat.value = b.toFloat()
        val score = _state.value.score ?: return
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
        val m = com.musicsheet.tv.core.model.measureOfBeat(b, bpb)
            .coerceIn(0, (score.meta.totalMeasures - 1).coerceAtLeast(0))
        if (m != _state.value.currentMeasure) {
            _state.value = _state.value.copy(currentMeasure = m)
        }
    }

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
            publishBeat(beat)
        }
        player.onStateChange = fun(ps: PlayerState) {
            // 【P1-2】abPausing 守卫(对齐 Web onStateChange 首行 if (this.abPausing) return):
            //   AB 间隔停顿期间 player 会进 PAUSED 并回调到这里,不能上招——
            //   否则播放按钮会在 "暂停/播放" 间闪一下(interval>0 时必现)。
            if (_state.value.abPausing && ps == PlayerState.PAUSED) {
                Log.i(TAG, "onStateChange PAUSED skipped (abPausing)")
                return
            }
            val playState = when (ps) {
                PlayerState.STOPPED -> PlayState.STOPPED
                PlayerState.PLAYING -> PlayState.PLAYING
                PlayerState.PAUSED -> PlayState.PAUSED
            }
            // 【P1-1】AB 曲末兜底(对齐 Web onEnd L464-472):
            //   若 AB 开启且 B 点已到曲终,Player 的结束判定(beat>=totalBeats) 会抢在 onTick 的 AB 检测前,
            //   此时必须 triggerAbLoop 回 A 而非停止——否则最常用的"整曲循环"预设播到末尾就断了。
            if (ps == PlayerState.STOPPED && shouldLoopAtEnd()) {
                Log.i(TAG, "onEnd: AB loop at piece end → back to A")
                val st2 = _state.value
                val bpb2 = com.musicsheet.tv.core.model.beatsPerBar(
                    st2.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
                triggerAbLoop(selectionToRange(st2.abState.selection!!, bpb2))
                return
            }
            // 播放结束(STOPPED):复位 currentBeat=0 + 刷新一帧清键盘高亮(对齐 Web onEnd onTick(0)+clearHighlight)
            // 注:经 emulator bisect 验证,该重置只在自然结束(beat 达 totalBeats)时触发,
            //   不会在播放中把 currentBeat 钉死(播放卡顿是 AudioTrack 阻塞的预存问题,与此无关)。
            if (ps == PlayerState.STOPPED) {
                releaseWakeLock()
                synth.stop()
                publishBeat(0.0)
                _state.value = _state.value.copy(
                    playState = playState,
                    refreshTick = _state.value.refreshTick + 1,
                )
            } else {
                _state.value = _state.value.copy(playState = playState)
            }
        }
    }

    /**
     * 【P1-1】当前是否应在"自然播放结束"时回到 A 而非停止。
     * 条件(对齐 Web onEnd):AB 开 + 有选区 + B 点 >= 整曲总 beat - ε。
     */
    private fun shouldLoopAtEnd(): Boolean {
        val st = _state.value
        val sel = st.abState.selection ?: return false
        if (!st.abState.on) return false
        val score = st.score ?: return false
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
        val totalBeats = score.meta.totalMeasures * bpb
        val range = selectionToRange(sel, bpb)
        return range.b >= totalBeats - com.musicsheet.tv.core.model.BEAT_EPS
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

    /** 开关 AB 循环。首次开启无选区时自动选整曲(对齐 Web practice-app.ts:519-522)。
     *  【P1-3】开启时 seek 到 A 点(对齐 Web onAbToggle L523-527)——旧实现不 seek,
     *  用户开 AB 后播放头仍在选区外位置,要等跑到 B 才弹回去,体验不一致。 */
    fun toggleAb() {
        val st = _state.value
        val newOn = !st.abState.on
        var newSel = st.abState.selection
        if (newOn && newSel == null && st.score != null) {
            newSel = fullPieceSelection(st.score!!.meta.totalMeasures)
        }
        val newAb = st.abState.copy(on = newOn, selection = newSel)
        _state.value = _state.value.copy(abState = newAb, abPausing = false)
        // 开启时定位到 A 点(保持当前播放态)
        if (newOn && newSel != null) {
            val bpb = com.musicsheet.tv.core.model.beatsPerBar(
                st.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
            val a = newSel.startMeasure * bpb
            player.seek(a, st.playState == PlayState.PLAYING)
            if (st.playState != PlayState.PLAYING) {
                publishBeat(a)
                _state.value = _state.value.copy(refreshTick = _state.value.refreshTick + 1)
            }
        }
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
        // 【P1-3】设选区后定位到 A 点(对齐 Web onAbSelectionChange L543-546)
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(
            _state.value.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
        val a = sel.startMeasure * bpb
        val playing = _state.value.playState == PlayState.PLAYING
        player.seek(a, playing)
        if (!playing) {
            publishBeat(a)
                _state.value = _state.value.copy(refreshTick = _state.value.refreshTick + 1)
        }
        saveAb()
        Log.i(TAG, "setAbPreset $preset → $sel")
    }

    /** 进入 AB 网格标记模式(OK 第一次标 A,第二次标 B)。
     *  【P1-3】进入时显式重置标记阶段为"等待标 A",不再靠 abState.on 推断(反复标记会走歪)。 */
    fun toggleAbGridMarking() {
        val newMarking = !_state.value.abGridMarking
        _state.value = _state.value.copy(
            abGridMarking = newMarking,
            abGridCursor = _state.value.cursorMeasure,
            abMarkingB = false,   // 进入/退出都重置为等待标 A
            abPendingA = null,
        )
        Log.i(TAG, "toggleAbGridMarking marking=$newMarking")
    }

    /** 网格模式下移动光标 */
    fun moveAbGrid(delta: Int) {
        if (!_state.value.abGridMarking) return
        val total = _state.value.score?.meta?.totalMeasures ?: return
        _state.value = _state.value.copy(abGridCursor = (_state.value.abGridCursor + delta).coerceIn(0, total - 1))
    }

    /**
     * 网格模式 OK:第一次标 A,第二次标 B(归一化,开启循环)。
     * 【P1-3】用显式状态机(abMarkingB + abPendingA)而非靠 `existing==null || !abState.on` 推断——
     * 旧实现在"已有选区但 AB 已开"等组合下会直接跳到标 B 分支,反复进出网格时行为不可预测。
     */
    fun confirmAbGrid() {
        val st = _state.value
        if (!st.abGridMarking) return
        val cursor = st.abGridCursor
        if (!st.abMarkingB) {
            // 第一次 OK:标 A(暂不开循环,等 B 确认)
            _state.value = st.copy(
                abPendingA = cursor,
                abMarkingB = true,
                abState = st.abState.copy(selection = AbSelection(cursor, cursor), on = false),
            )
            Log.i(TAG, "confirmAbGrid A=$cursor (waiting B)")
        } else {
            // 第二次 OK:标 B(归一化 + 开循环 + 退出网格)
            val a = st.abPendingA ?: cursor
            val sel = normalizeSelection(AbSelection(a, cursor))
            _state.value = st.copy(
                abState = st.abState.copy(selection = sel, on = true),
                abGridMarking = false,
                abMarkingB = false,
                abPendingA = null,
            )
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

    /** 【P0-4】调基础 BPM(40..240)。Web 支持每曲 baseBpm 持久化(saveBpm),旧实现有 saveBaseBpm 但无人调。
     *  改后 effectiveBpm = base×speed 重新下发；播放中则 seek 重调度(对齐 setSpeed)。 */
    fun setBaseBpm(bpm: Int) {
        val clamped = bpm.coerceIn(40, 240)
        _state.value = _state.value.copy(baseBpm = clamped)
        val effectiveBpm = clamped.toDouble() * _state.value.speed
        player.setBpm(effectiveBpm)
        val sid = currentScoreId
        viewModelScope.launch {
            com.musicsheet.tv.data.settings.PracticePrefs.saveBaseBpm(getApplication(), clamped)
            if (sid != null) com.musicsheet.tv.data.settings.PracticePrefs.saveBpm(getApplication(), sid, clamped)
        }
        if (_state.value.playState == PlayState.PLAYING) {
            player.seek(player.getCurrentBeat(), true)
        }
        Log.i(TAG, "setBaseBpm=$clamped effectiveBpm=$effectiveBpm")
    }

    /** 切换键面标注(name/solfege/octave/none)。【P1-4】持久化到 DataStore。 */
    fun setKeyLabels(labels: com.musicsheet.tv.ui.practice.widgets.KeyLabels) {
        _state.value = _state.value.copy(keyLabels = labels)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveKeyLabels(getApplication(), labels.name) }
        Log.i(TAG, "setKeyLabels $labels")
    }

    /** 切换指法(cfixed 移调/follow 原调)。【P1-4】持久化 + refreshTick 刷一帧(暂停态也要重算高亮)。 */
    fun setFingering(f: com.musicsheet.tv.ui.practice.coords.FingeringMode) {
        _state.value = _state.value.copy(fingering = f, refreshTick = _state.value.refreshTick + 1)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveFingering(getApplication(), f.name) }
        Log.i(TAG, "setFingering $f")
    }

    /** 切换谱面宽度(640-1056)。【P1-4】持久化。 */
    fun setScoreWidth(widthDp: Int) {
        val clamped = widthDp.coerceIn(640, 1056)
        _state.value = _state.value.copy(scoreWidthDp = clamped)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveScoreWidth(getApplication(), clamped) }
        Log.i(TAG, "setScoreWidth $clamped")
    }

    /** 切换键宽(影响键盘+瀑布对齐,16-80 dp)。【P1-4】持久化。 */
    fun setWhiteW(w: Float) {
        val clamped = w.coerceIn(16f, 80f)
        _state.value = _state.value.copy(whiteW = clamped)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveWhiteW(getApplication(), clamped) }
        Log.i(TAG, "setWhiteW $clamped")
    }

    // ── 谱表 seek(TV 小节光标) ──────────────────────────────────

    /** 进入/退出 seek 模式。进入时光标定位到当前 beat 所在小节 */
    fun toggleSeekMode() {
        cancelPlayheadResume()
        val st = _state.value
        if (st.seekMode) {
            _state.value = _state.value.copy(seekMode = false)
        } else {
            val bpb = com.musicsheet.tv.core.model.beatsPerBar(st.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
            val m = com.musicsheet.tv.core.model.measureOfBeat(currentBeat.toDouble(), bpb)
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

    /** 供 Compose 播放头导航读取当前最新 beat(避免只依赖上一帧 collect 值)。 */
    fun currentBeatNow(): Double = _beat.value.toDouble()

    /** 播放头焦点导航 seek:跳到指定 beat;播放中默认继续播放。
     *  pauseThenResume=true(左右切播放头):若本来在播放,先停在目标音(便于连续左右切),
     *  500ms 内无新操作再从最新位置自动续播。
     *  AB 循环开启且有选区时限制不跳出选区(与 confirmSeek 一致)。 */
    fun seekByPlayhead(beat: Double, pauseThenResume: Boolean = false) {
        val st = _state.value
        val score = st.score ?: return
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
        val totalBeats = score.meta.totalMeasures * bpb
        val eps = com.musicsheet.tv.core.model.BEAT_EPS
        val b = beat.coerceIn(0.0, (totalBeats - eps).coerceAtLeast(0.0))
        val sel = st.abState.selection
        if (st.abState.on && sel != null) {
            val a = sel.startMeasure * bpb
            val z = (sel.endMeasure + 1) * bpb
            if (b < a - eps || b >= z - eps) {
                Log.i(TAG, "seekByPlayhead rejected outside AB: b=$b range=[$a,$z)")
                return
            }
        }
        val pendingResume = playheadResumeJob?.isActive == true
        val wasPlaying = st.playState == PlayState.PLAYING || pendingResume
        cancelPlayheadResume()
        if (wasPlaying && pauseThenResume) {
            player.seek(b, false)
            publishBeat(b)
            _state.value = _state.value.copy(refreshTick = _state.value.refreshTick + 1)
            playheadResumeJob = viewModelScope.launch {
                kotlinx.coroutines.delay(500)
                playheadResumeJob = null
                if (_state.value.playState == PlayState.PAUSED) {
                    val target = _beat.value.toDouble()
                    player.seek(target, true)
                    publishBeat(target)
                    acquireWakeLock()
                    Log.i(TAG, "seekByPlayhead auto-resume b=$target")
                }
            }
        } else {
            player.seek(b, wasPlaying)
            publishBeat(b)
            if (!wasPlaying) {
                _state.value = _state.value.copy(refreshTick = _state.value.refreshTick + 1)
            }
        }
        Log.i(TAG, "seekByPlayhead b=$b pauseThenResume=$pauseThenResume wasPlaying=$wasPlaying")
    }

    /** 取消"左右切播放头停顿后续播"定时器(手动播放/暂停、进 seek 模式或离开练琴页时调用)。 */
    fun cancelPlayheadResume() {
        playheadResumeJob?.cancel()
        playheadResumeJob = null
    }

    /** 确认 seek:跳到光标小节开头并退出 seek 模式。
     *  【P1-3】AB 开时加选区守卫(对齐 Web onSeekBeat L628 isBeatInSelection):
     *  封闭练习模式下点选区外无效,保持当前位置不变。 */
    fun confirmSeek() {
        if (!_state.value.seekMode) return
        val st = _state.value
        val bpb = com.musicsheet.tv.core.model.beatsPerBar(st.score?.meta?.time ?: com.musicsheet.tv.core.model.TimeSig(4, 4))
        val beat = st.cursorMeasure * bpb
        // AB 开 + 有选区 且 目标落在选区外 → 整个 seek 无效(仅退出 seek 模式)
        val sel = st.abState.selection
        if (st.abState.on && sel != null &&
            (st.cursorMeasure < sel.startMeasure || st.cursorMeasure > sel.endMeasure)) {
            _state.value = st.copy(seekMode = false)
            Log.i(TAG, "confirmSeek rejected: measure=${st.cursorMeasure} outside AB [${sel.startMeasure},${sel.endMeasure}]")
            return
        }
        _state.value = st.copy(seekMode = false)
        player.seek(beat, st.playState == PlayState.PLAYING)
        // 暂停态立即更新 beat
        if (st.playState != PlayState.PLAYING) {
            publishBeat(beat)
                _state.value = _state.value.copy(refreshTick = _state.value.refreshTick + 1)
        }
        Log.i(TAG, "confirmSeek measure=${st.cursorMeasure} beat=$beat")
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
                // 【P1-4】回读全部设置项(labels/fingering/scoreWidth/whiteW/handFilter)。
                //   旧实现只读了 baseBpm/metroOn/scoreMode,其余四项写了也读不回来。
                val labels = prefs?.keyLabels?.let {
                    runCatching { com.musicsheet.tv.ui.practice.widgets.KeyLabels.valueOf(it) }.getOrNull()
                } ?: com.musicsheet.tv.ui.practice.widgets.KeyLabels.NAME
                val fing = prefs?.fingering?.let {
                    runCatching { com.musicsheet.tv.ui.practice.coords.FingeringMode.valueOf(it) }.getOrNull()
                } ?: com.musicsheet.tv.ui.practice.coords.FingeringMode.FOLLOW
                val hf = prefs?.handFilter?.let {
                    runCatching { HandFilter.valueOf(it) }.getOrNull()
                } ?: HandFilter.BOTH
                _state.value = _state.value.copy(
                    baseBpm = bpm,
                    metroOn = prefs?.metroOn ?: true,
                    scoreMode = mode,
                    keyLabels = labels,
                    fingering = fing,
                    handFilter = hf,
                    whiteW = (prefs?.whiteW ?: 44f).coerceIn(16f, 80f),
                    scoreWidthDp = (prefs?.scoreWidth ?: 900).coerceIn(640, 1056),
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
                player.setBpm(bpm.toDouble() * _state.value.speed)
                Log.i(TAG, "loaded scoreId=$scoreId totalBeats=${player.getTotalBeats()} bpm=$bpm mode=$mode")
            } catch (e: Exception) {
                Log.e(TAG, "load failed", e)
                _state.value = _state.value.copy(loading = false, error = e.message ?: "加载失败")
            }
        }
    }

    fun togglePlay() {
        cancelPlayheadResume()
        val cur = _state.value.playState
        Log.i(TAG, "togglePlay from $cur, beat=${currentBeat}")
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
        // 【P1-4】持久化(saveHandFilter 旧实现已定义但从未被调用,属死代码)
        viewModelScope.launch { com.musicsheet.tv.data.settings.PracticePrefs.saveHandFilter(getApplication(), hf.name) }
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
