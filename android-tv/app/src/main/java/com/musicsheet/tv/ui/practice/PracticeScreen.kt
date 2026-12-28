package com.musicsheet.tv.ui.practice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.widget.Toast
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.midi.UsbMidiInput
import com.musicsheet.tv.render.ScoreMode
import com.musicsheet.tv.render.SystemGeom
import com.musicsheet.tv.ui.practice.coords.KeyRange
import com.musicsheet.tv.ui.practice.coords.computeAutoRange
import com.musicsheet.tv.ui.practice.coords.mapPressedMidis
import com.musicsheet.tv.ui.practice.follow.PlayableNote
import com.musicsheet.tv.ui.practice.widgets.HandFilter
import com.musicsheet.tv.ui.practice.widgets.FocusHistory
import com.musicsheet.tv.ui.practice.widgets.Keyboard
import com.musicsheet.tv.ui.practice.widgets.LocalFocusHistory
import com.musicsheet.tv.ui.practice.widgets.PracticeControls
import com.musicsheet.tv.ui.practice.widgets.PlayState
import com.musicsheet.tv.ui.practice.widgets.ScoreSheet
import com.musicsheet.tv.ui.practice.widgets.Waterfall
import com.musicsheet.tv.ui.practice.widgets.parseFallNotes
import com.musicsheet.tv.ui.practice.widgets.computeSheetLayout

// 练琴页 —— 移植自 Web practice-app.ts
// 阶段 4:静态布局(控制条 + 谱表滚动区 + 键盘)。动画联动在阶段 6。

/** 【P1-5】键盘高度(**物理像素**,对齐 Web DEFAULT_KB_HEIGHT=140 CSS px)。
 *  口径说明:Web 视口宽 1920 CSS px 与 TV 屏幕宽 1920 物理 px 一一对应,故 Web 的 px 数值
 *  必须当物理像素用,而非 dp —— 本机 density=2.0,若当 dp 会翻倍(280px),键盘吃掉方块区空间。
 *  谱面滚动区底部留白由它派生(keyboardHeight + 20px)。 */
private const val KEYBOARD_HEIGHT_PX = 231f

@Composable
fun PracticeScreen(
    viewModel: PracticeViewModel,
    scoreId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(scoreId) { viewModel.load(scoreId) }
    // 离开练琴页:ViewModel 会复用,必须关闭跟弹并停时钟/清理 MIDI 残留
    DisposableEffect(scoreId) {
        onDispose { viewModel.onLeavePracticePage() }
    }
    val state by viewModel.state.collectAsState()
    // 【P2-5】高频 beat 独立订阅 —— 与 state 解耦,顶栏/设置浮层只依赖 state(过小节才变),
    //   只有谱面/瀑布/键盘这三个逐帧绘制的组件读 currentBeat。
    val currentBeat by viewModel.beat.collectAsState()
    val backingBeat by viewModel.backingBeat.collectAsState()
    val followFrame by viewModel.followFrame.collectAsState()
    val pressedMidis by viewModel.pressedMidis.collectAsState()
    val score = state.score
    val focusHistory = remember(scoreId) { FocusHistory() }
    // AB 选区预览:标完 A 后用播放头选 B 时实时显示范围;未选区时显示已保存选区
    val pendingA = state.abPendingA
    val abDisplaySelection = if (state.abSelecting) {
        if (state.abMarkingB && pendingA != null && pendingA != state.abSelectMeasure) {
            val lo = minOf(pendingA, state.abSelectMeasure)
            val hi = maxOf(pendingA, state.abSelectMeasure)
            AbSelection(lo, hi - 1)
        } else null
    } else if (state.abState.on || state.abPanelOpen) state.abState.selection
    else null

    // ── USB-MIDI 电钢琴(自动识别 + 热插拔;按键回调统一进 ViewModel,跟弹判定也在那里) ──
    val uiContext = LocalContext.current
    val appContext = uiContext.applicationContext
    DisposableEffect(scoreId) {
        val midi = UsbMidiInput(
            context = appContext,
            onNoteOn = { note -> viewModel.onMidiNoteOn(note) },
            onNoteOff = { note -> viewModel.onMidiNoteOff(note) },
            onConnected = { viewModel.onMidiConnected() },
            onCleared = { viewModel.onMidiDisconnected() },
        )
        midi.start()
        onDispose { midi.stop() }
    }
    val midiPressedKeys = remember(pressedMidis, score?.meta?.key, state.fingering) {
        val keySig = score?.meta?.key
        if (keySig == null) emptySet()
        else mapPressedMidis(pressedMidis, keySig, state.fingering)
    }

    val sheetLayout = remember(score, state.scoreWidthDp, state.scoreMode) {
        score?.let { computeSheetLayout(it, state.scoreWidthDp.toDouble()) }
    }
    val playFocusRequester = remember { FocusRequester() }
    val abSelectFocusRequester = remember { FocusRequester() }
    val playheadFocusRequester = remember { FocusRequester() }
    var playheadFocused by remember { mutableStateOf(false) }
    var playButtonFocused by remember { mutableStateOf(false) }
    var wasAbSelecting by remember(scoreId) { mutableStateOf(false) }
    var lastBackPressAt by remember(scoreId) { mutableStateOf(0L) }
    var pendingFocusAbSelect by remember(scoreId) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    // 播放头 D-pad 导航:只用真实音符 onset(跳过休止符);AB 循环开启时限制在选区内。
    val navOnsets = remember(sheetLayout) { buildPlayheadNavOnsets(sheetLayout) }
    val navBpb = score?.let { beatsPerBar(it.meta.time).toDouble() } ?: 4.0
    val abNavRange = if (state.abState.on && state.abState.selection != null) {
        val sel = state.abState.selection!!
        sel.startMeasure * navBpb to (sel.endMeasure + 1) * navBpb
    } else null
    val navBeats = remember(navOnsets, abNavRange) {
        val range = abNavRange
        if (range == null) navOnsets else navOnsets.filter {
            it.beat >= range.first - com.musicsheet.tv.core.model.BEAT_EPS &&
                it.beat < range.second - com.musicsheet.tv.core.model.BEAT_EPS
        }
    }
    val beatNow = currentBeat.toDouble()
    val curSysIdx = if (sheetLayout != null && sheetLayout.systems.isNotEmpty()) {
        if (state.abSelecting) {
            // AB 选区模式:按选区光标所在小节线找系统,保证上下移动时谱面跟着滚动
            val total = score?.meta?.totalMeasures ?: 0
            resolveAbCursor(sheetLayout.systems, state.abSelectMeasure, state.abSelectRowEnd, total).first
        } else {
            sheetLayout.systems.indexOfFirst { beatNow >= it.beatStart && beatNow < it.beatEnd }
        }
    } else -1

    fun exitPlayheadFocus() {
        playheadFocused = false
        // 优先还给进入播放头前的焦点位置,没有记录/已失效时回退到播放按钮
        if (!focusHistory.restore()) {
            runCatching { playFocusRequester.requestFocus() }
        }
    }

    fun enterPlayheadFocus() {
        playheadFocused = true
        runCatching { playheadFocusRequester.requestFocus() }
    }

    // 进入 AB 播放头选区时自动把焦点交给播放头;退出选区时焦点回到播放按钮
    LaunchedEffect(state.abSelecting, sheetLayout) {
        if (state.abSelecting) {
            wasAbSelecting = true
            repeat(12) {
                withFrameNanos { }
                if (playheadFocused) return@LaunchedEffect
                runCatching { playheadFocusRequester.requestFocus() }
                withFrameNanos { }
                if (playheadFocused) return@LaunchedEffect
            }
        } else if (wasAbSelecting) {
            // 选区结束不自动把焦点切到播放按钮:否则确认 B 点的同一颗 OK 键可能误触播放
            wasAbSelecting = false
        }
    }
    // 从播放头返回 AB 面板时:等选区按钮完成重组再把焦点请求过去
    LaunchedEffect(pendingFocusAbSelect, state.abSelecting, state.abPanelOpen) {
        if (pendingFocusAbSelect && state.abPanelOpen && !state.abSelecting) {
            playheadFocused = false
            // 重试几帧,等选区按钮完成重组/布局后再把焦点请求过去
            repeat(6) {
                withFrameNanos { }
                runCatching { abSelectFocusRequester.requestFocus() }
                withFrameNanos { }
            }
            pendingFocusAbSelect = false
        }
    }

    fun movePlayheadHorizontal(delta: Int) {
        // 跟弹:左右键按「步」移动(落在目标步及之后第一步)
        if (state.followOn) {
            val stepBeats = state.followStepBeats
            if (stepBeats.isEmpty()) return
            val cur = viewModel.followStepBeatNow()
            val eps = 0.01
            var anchor = -1
            for (i in stepBeats.indices) {
                if (stepBeats[i] <= cur + eps) anchor = i else break
            }
            val targetIdx = if (delta > 0) {
                if (anchor >= 0) anchor + 1 else 0
            } else anchor - 1
            val target = stepBeats.getOrNull(targetIdx) ?: return
            viewModel.seekByPlayhead(target, pauseThenResume = false)
            return
        }
        if (navBeats.isEmpty()) return
        val cur = viewModel.currentBeatNow()
        val eps = 0.01
        // 先找当前所在 onset(anchor),再按 ←/→ 取前一个/后一个 onset:
        // 播放中 beat 往往落在音符中段,旧的 "<cur" 逻辑会只退到本音开头(往左几乎切不动)。
        var anchor = -1
        for (i in navBeats.indices) {
            if (navBeats[i].beat <= cur + eps) anchor = i else break
        }
        val targetIdx = if (delta > 0) {
            if (anchor >= 0) anchor + 1 else 0
        } else {
            anchor - 1
        }
        val target = navBeats.getOrNull(targetIdx) ?: return
        // 播放中左右切:先停在目标音 500ms(期间可连续切),结束后自动续播
        // AB 播放头选区期间不自动续播
        viewModel.seekByPlayhead(target.beat, pauseThenResume = !state.abSelecting)
    }

    fun movePlayheadVertical(delta: Int) {
        val layout = sheetLayout ?: return
        if (layout.systems.isEmpty()) return
        val cur = viewModel.currentBeatNow()
        var sysIdx = layout.systems.indexOfFirst { cur >= it.beatStart && cur < it.beatEnd }
        if (sysIdx < 0) sysIdx = layout.systems.lastIndex
        val targetSys = sysIdx + delta
        if (targetSys < 0) {
            // 选区模式:首行按上不丢选区焦点;否则回顶栏(对齐需求:上→首行→顶栏)
            if (!state.abSelecting) exitPlayheadFocus()
            return
        }
        if (targetSys >= layout.systems.size) return
        val curSys = layout.systems[sysIdx]
        val anchorX = navOnsets.lastOrNull {
            it.sysIdx == sysIdx && it.beat <= cur + com.musicsheet.tv.core.model.BEAT_EPS
        }?.x ?: curSys.trebleLayout.contentLeft
        val targets = navBeats.filter { it.sysIdx == targetSys }
        if (targets.isEmpty()) {
            // AB 开启时,选区所在的最上面一行按上键:选区上方没有可去的行,焦点回 toolbar
            if (delta < 0 && navBeats.none { it.sysIdx < sysIdx }) {
                exitPlayheadFocus()
            }
            return
        }
        val target = targets.minByOrNull { kotlin.math.abs(it.x - anchorX) } ?: return
        viewModel.seekByPlayhead(target.beat, pauseThenResume = false)
    }

    // AB 选区:按小节线移动光标(换行处区分行尾/下一行行首,类似文本光标)
    fun moveAbSelectHorizontal(delta: Int) {
        val layout = sheetLayout ?: return
        if (layout.systems.isEmpty()) return
        val total = score?.meta?.totalMeasures ?: return
        val (sysIdx, local) = resolveAbCursor(
            layout.systems, state.abSelectMeasure, state.abSelectRowEnd, total
        )
        if (sysIdx < 0) return
        val sys = layout.systems[sysIdx]
        if (delta > 0) {
            if (local < sys.measureCount) {
                val nl = local + 1
                viewModel.abSelectMoveTo(sys.startMeasure + nl, rowEnd = nl == sys.measureCount)
            } else if (sysIdx + 1 < layout.systems.size) {
                // 行尾再按右键:光标换到下一行行首(选区边界数值不变)
                val next = layout.systems[sysIdx + 1]
                viewModel.abSelectMoveTo(next.startMeasure, rowEnd = false)
            }
        } else {
            if (local > 0) {
                viewModel.abSelectMoveTo(sys.startMeasure + local - 1, rowEnd = false)
            } else if (sysIdx > 0) {
                // 行首再按左键:光标回到上一行行尾(选区边界数值不变)
                val prev = layout.systems[sysIdx - 1]
                viewModel.abSelectMoveTo(prev.startMeasure + prev.measureCount, rowEnd = true)
            }
        }
    }

    fun moveAbSelectVertical(delta: Int) {
        val layout = sheetLayout ?: return
        if (layout.systems.isEmpty()) return
        val total = score?.meta?.totalMeasures ?: return
        val (sysIdx, local) = resolveAbCursor(
            layout.systems, state.abSelectMeasure, state.abSelectRowEnd, total
        )
        if (sysIdx < 0) return
        if (delta < 0 && sysIdx == 0) {
            // 选区模式首行按上:退出选区并把焦点还给 toolbar(与普通播放头焦点一致)
            lastBackPressAt = 0L
            viewModel.cancelAbSelect()
            exitPlayheadFocus()
            return
        }
        val targetSysIdx = sysIdx + delta
        if (targetSysIdx < 0 || targetSysIdx >= layout.systems.size) return
        val targetSys = layout.systems[targetSysIdx]
        // 保持行内小节列;目标行较短时夹到行尾
        val targetLocal = local.coerceIn(0, targetSys.measureCount)
        val rowEnd = targetLocal == targetSys.measureCount
        viewModel.abSelectMoveTo(targetSys.startMeasure + targetLocal, rowEnd = rowEnd)
    }

    fun exitPracticeNow() {
        lastBackPressAt = 0L
        viewModel.onLeavePracticePage()
        onBack()
    }

    fun handleBack() {
        when {
            state.abSelecting -> {
                lastBackPressAt = 0L
                viewModel.cancelAbSelect()
                pendingFocusAbSelect = true
            }
            state.seekMode -> { lastBackPressAt = 0L; viewModel.toggleSeekMode() }
            playheadFocused -> {
                lastBackPressAt = 0L
                // 播放头焦点返回:AB 面板开着时回到「选区」按钮(至少覆盖选区流程),否则回播放按钮
                if (state.abPanelOpen) pendingFocusAbSelect = true
                else exitPlayheadFocus()
            }
            state.settingsOpen -> { lastBackPressAt = 0L; viewModel.toggleSettings() }
            state.abPanelOpen -> { lastBackPressAt = 0L; viewModel.toggleAbPanel() }
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressAt <= 2000L) {
                    exitPracticeNow()
                } else {
                    lastBackPressAt = now
                    Toast.makeText(uiContext, "再按一次返回曲库", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // 首次进入/从曲库重新进入练琴页:焦点落在播放按钮上。
    // 同一首曲子回来时 ViewModel 复用、score 已就绪,AnimatedContent 过渡期间 requestFocus
    // 可能被旧页面焦点恢复覆盖;这里按帧重试直到播放按钮真正拿到焦点(用户移到播放头则停手)。
    LaunchedEffect(score?.meta?.id) {
        if (score != null) {
            repeat(24) {
                withFrameNanos { }
                if (playheadFocused || playButtonFocused) return@LaunchedEffect
                runCatching { playFocusRequester.requestFocus() }
                withFrameNanos { }
                if (playButtonFocused) return@LaunchedEffect
            }
        }
    }
    // BackHandler 兜底:确保返回键不会直接退出 app(预览事件未送达时也能回上一页/顶栏)
    BackHandler { handleBack() }

    CompositionLocalProvider(LocalFocusHistory provides focusHistory) {
    Box(modifier = modifier
        .fillMaxSize()
        .background(
            androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.musicsheet.tv.ui.theme.StageBgTop,
                0.48f to com.musicsheet.tv.ui.theme.StageBgMid,
                1f to com.musicsheet.tv.ui.theme.StageBgBot,
            )
        )
        .onPreviewKeyEvent { key ->
            // 只处理 ACTION_DOWN(避免 DOWN+UP 重复触发)
            if (key.nativeKeyEvent.action != android.view.KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
            val kc = key.nativeKeyEvent.keyCode
            // AB 播放头选区模式:方向键移播放头,OK 依次标 A/B,BACK 取消
            if (state.abSelecting) {
                return@onPreviewKeyEvent when (kc) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { moveAbSelectHorizontal(-1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { moveAbSelectHorizontal(1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_UP -> { moveAbSelectVertical(-1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_DOWN -> { moveAbSelectVertical(1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> { viewModel.confirmAbSelect(); true }
                    android.view.KeyEvent.KEYCODE_BACK -> { handleBack(); true }
                    android.view.KeyEvent.KEYCODE_MENU -> true
                    else -> false
                }
            }
            // seek 模式:←/→ 移光标,OK 确认 seek,BACK 退出
            if (state.seekMode) {
                return@onPreviewKeyEvent when (kc) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { viewModel.moveCursor(-1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { viewModel.moveCursor(1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> { viewModel.confirmSeek(); true }
                    android.view.KeyEvent.KEYCODE_BACK -> { handleBack(); true }
                    android.view.KeyEvent.KEYCODE_MENU -> { viewModel.toggleSeekMode(); true }
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> { viewModel.togglePlay(); true }
                    else -> false
                }
            }
            when (kc) {
                android.view.KeyEvent.KEYCODE_BACK -> { handleBack(); true }
                android.view.KeyEvent.KEYCODE_MENU -> { viewModel.toggleSeekMode(); true }
                // 遥控器媒体键(对齐 03 §4.7):PLAY/PAUSE 切换播放
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> { viewModel.togglePlay(); true }
                android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> {
                    if (playheadFocused) { viewModel.togglePlay(); true } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (playheadFocused) { movePlayheadHorizontal(-1); true } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (playheadFocused) { movePlayheadHorizontal(1); true } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_UP -> {
                    if (playheadFocused) { movePlayheadVertical(-1); true } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (playheadFocused) {
                        movePlayheadVertical(1); true
                    } else {
                        // 顶栏/面板按↓:先让焦点系统找下方可聚焦控件(打开的设置/AB 面板、隐藏播放头焦点框),
                        // 没有别的可响应时才进播放头 —— 对齐"顶栏按↓没其他响应就进播放头"。
                        val moved = focusManager.moveFocus(FocusDirection.Down)
                        if (!moved) enterPlayheadFocus()
                        true
                    }
                }
                else -> false
            }
        }
    ) {
        when {
            state.loading -> LoadingView()
            state.error != null -> ErrorView(state.error!!)
            score != null && sheetLayout != null -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 顶部控制条
                    val keyLabelText = "${score.meta.key.name.wire()} 大调"
                    val timeLabelText = "${score.meta.time.num}/${score.meta.time.den}"
                    PracticeControls(
                        title = score.meta.title,
                        currentMeasure = state.currentMeasure.coerceIn(0, (score.meta.totalMeasures - 1).coerceAtLeast(0)),
                        totalMeasures = score.meta.totalMeasures,
                        playState = state.playState,
                        followOn = state.followOn,
                        followBackingOn = state.followBackingOn,
                        followClockRunning = state.followClockRunning,
                        handFilter = state.handFilter,
                        metroOn = state.metroOn,
                        speed = state.speed,
                        baseBpm = state.baseBpm,
                        abOn = state.abState.on,
                        settingsOpen = state.settingsOpen,
                        scoreMode = state.scoreMode,
                        keyLabels = state.keyLabels,
                        fingering = state.fingering,
                        scoreWidthDp = state.scoreWidthDp,
                        abPanelOpen = state.abPanelOpen,
                        abInterval = state.abState.intervalBeats,
                        abSelecting = state.abSelecting,
                        abSelection = abDisplaySelection,
                        abMarkingB = state.abMarkingB,
                        abPendingA = state.abPendingA,
                        abPendingARowEnd = state.abPendingARowEnd,
                        abSelectMeasure = state.abSelectMeasure,
                        abSelectRowEnd = state.abSelectRowEnd,
                        whiteW = state.whiteW,
                        onBack = { viewModel.onLeavePracticePage(); onBack() },
                        onTogglePlay = viewModel::togglePlay,
                        onToggleFollow = viewModel::toggleFollow,
                        onToggleBacking = viewModel::toggleBacking,
                        onHand = viewModel::setHandFilter,
                        onMetro = viewModel::toggleMetro,
                        onSpeedChange = viewModel::setSpeed,
                        onToggleAb = viewModel::toggleAb,
                        onToggleAbPanel = viewModel::toggleAbPanel,
                        onSetAbInterval = viewModel::setAbInterval,
                        onEnterAbSelect = viewModel::enterAbSelect,
                        onCancelAbSelect = viewModel::cancelAbSelect,
                        onClearAb = viewModel::clearAbSelection,
                        onToggleSettings = viewModel::toggleSettings,
                        onSetScoreMode = viewModel::setScoreMode,
                        onSetKeyLabels = viewModel::setKeyLabels,
                        onSetFingering = viewModel::setFingering,
                        onSetScoreWidth = viewModel::setScoreWidth,
                        onSetWhiteW = viewModel::setWhiteW,
                        onSetBaseBpm = viewModel::setBaseBpm,
                        playFocusRequester = playFocusRequester,
                        abSelectFocusRequester = abSelectFocusRequester,
                        onPlayFocusChanged = { playButtonFocused = it },
                    )
                    // 整体进度条(beat/totalBeats,对齐 03 §4.7 TV 增强)
                    val totalBeats = score.meta.totalMeasures * com.musicsheet.tv.core.model.beatsPerBar(score.meta.time).toFloat()
                    val progress = if (totalBeats > 0) (currentBeat / totalBeats).coerceIn(0f, 1f) else 0f
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(com.musicsheet.tv.ui.theme.Line2)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .height(3.dp)
                                .background(com.musicsheet.tv.ui.theme.Accent)
                        )
                    }

                    // Stage:谱表滚动区 + 瀑布 Overlay + 键盘
                    androidx.compose.foundation.layout.BoxWithConstraints(
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    ) {
                        // AB 状态角标(AB 开启或选 B 预览时右上角常显 A/B 小节)
                        if ((state.abState.on || state.abSelecting) && abDisplaySelection != null) {
                            val sel = abDisplaySelection
                            Text(
                                "AB: ${sel.startMeasure + 1}-${sel.endMeasure + 1}",
                                color = com.musicsheet.tv.ui.theme.Accent,
                                fontSize = 14.sp,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(12.dp)
                                    .shadow(4.dp, androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                                    .background(com.musicsheet.tv.ui.theme.Card, androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        val stageHeightPx = with(LocalDensity.current) { maxHeight.toPx() }
                        val stageWidthPx = with(LocalDensity.current) { maxWidth.toPx() }
                        // 【P1-5】单位口径:Web 的 CSS px 与本机**物理像素**按 1:1 对应
                        //   —— Web 视口宽 1920 CSS px、TV 屏幕宽 1920 物理 px,同一数值才得到同一视觉结果。
                        //   故 whiteW=44 / keyboardHeight=140 / scoreWidth=900 全部是「Web px」语义,
                        //   只在需要 Dp 参数的 Compose modifier 边界处用 toDp() 换算一次。
                        //   (曾误把它们当 dp:density=2.0 的电视上 44dp=88px → 键宽翻倍、只剩 22 个键、
                        //    键盘高 280px 吃掉方块区 —— 已由模拟器截图定位并纠正。)
                        val whiteWPx = state.whiteW
                        val keyboardHeightPx = KEYBOARD_HEIGHT_PX
                        val keyboardHeightDp = with(LocalDensity.current) { KEYBOARD_HEIGHT_PX.toDp() }
                        // 谱表(居中定宽列,可滚动)。scoreWidth 是 Web px → 转 Dp 给 Modifier.width 用。
                        val lineWidthDp = with(LocalDensity.current) { state.scoreWidthDp.toFloat().toDp() }
                        val scrollState = rememberScrollState()
                        // 【P0-2】谱面宽度联动:sheetLayout 已提到 PracticeScreen 顶层(供播放头 D-pad 导航用)
                        val density = LocalDensity.current
                        // 提词器滚动 + 行底回调链路(对齐 Web computeScrollTarget:1103 / notifyLineLayout:1219)
                        // 换行才滚闸门:lastSysIdx 记上次系统,仅变化时 animateScrollTo(对齐 onTick:1248-1254)
                        var lastSysIdx by remember { mutableStateOf(-1) }
                        // 行底突跳钳制记录(对齐 practice-app.ts updateBounds 换行钳制)
                        var lastLineBottomPx by remember { mutableStateOf(0f) }
                        // scale:显示宽 / 内部宽(对齐 score-sheet height:auto scaleX=scaleY)
                        val layoutWidth = sheetLayout.width.toFloat().coerceAtLeast(1f)
                        val displayWidthPx = with(density) { lineWidthDp.toPx() }
                        val scale = displayWidthPx / layoutWidth
                        // #2/#5 顶部零间距 + 换行锚定一致性:
                        //   #2 卡片紧贴视口顶(topPad=0),顶部阴影落在 y<0 被 verticalScroll 裁掉 → 看不到顶部阴影,无多余间距。
                        //   #5 换行后各行五线位置与首行一致 —— 滚动锚定值 currentTopPad 由「首行 scroll=0 时
                        //      五线第一线的实际视口位置」反推(= topPad + staffTopInSys*scale),topPad=0 时即 staffTopInSys*scale。
                        val topPadDp = 0.dp
                        val topPadPx = with(density) { topPadDp.toPx() }
                        val staffTopInSys = if (sheetLayout.systems.isNotEmpty())
                            (sheetLayout.systems[0].staffTopY - sheetLayout.systems[0].yTop) else 0.0
                        val currentTopPadPx = topPadPx + (staffTopInSys * scale).toFloat()  // 换行锚定=首行五线位置
                        // 滚到当前系统:换行/布局变化/AB 开关或选区变化时都确保目标行可见
                        LaunchedEffect(
                            curSysIdx, sheetLayout, scrollState.maxValue,
                            state.abState.on, abDisplaySelection, state.abSelecting, state.scoreWidthDp,
                        ) {
                            val tgt = com.musicsheet.tv.ui.practice.coords.computeTeleprompterScrollTarget(
                                curSysIdx = curSysIdx,
                                systems = sheetLayout.systems,
                                scale = scale,
                                topPadPx = topPadPx,
                                currentTopPadPx = currentTopPadPx,
                                maxScroll = scrollState.maxValue,
                                lastSysIdx = -1,
                            )
                            if (tgt != null) {
                                scrollState.animateScrollTo(tgt)
                            }
                        }
                        // 行底 y(overlay 坐标)由纯函数算(可单测,对齐 currentLineBottomScreenY:1311 + updateBounds 换行钳制)
                        val keyboardTopPx = stageHeightPx - keyboardHeightPx
                        val rawLineBottomPx = if (curSysIdx >= 0 && sheetLayout.systems.isNotEmpty()) {
                            val sys = sheetLayout.systems[curSysIdx]
                            topPadPx + ((sys.yTop + sys.height) * scale).toFloat() - scrollState.value
                        } else 0f
                        // 记录实时值用于检测(不污染钳制结果);LaunchedEffect 外用 remember 更新
                        LaunchedEffect(rawLineBottomPx) { lastLineBottomPx = rawLineBottomPx }
                        // 瀑布区上边界 = 行底(经换行突跳钳制 + clamp),下边界 = 键盘顶
                        val fallTopPx = com.musicsheet.tv.ui.practice.coords.computeFallTop(
                            curSysIdx = curSysIdx,
                            systems = sheetLayout.systems,
                            scale = scale,
                            topPadPx = topPadPx,
                            scrollPx = scrollState.value.toFloat(),
                            lastLineBottomPx = lastLineBottomPx,
                            keyboardTopPx = keyboardTopPx,
                            keyboardHeightPx = keyboardHeightPx,
                        )
                        // 【P2-4】谱面纸面撑满 stage 高度:对齐 Web .pa-score-area(top:0; bottom:0)。
                        //   ScoreSheet 的 Box 高度 = 内容高度,短曲子时纸面下方会露出舞台渐变底、
                        //   左右 1dp 边框戛然而止。这里把"纸面背景 + 左右边框 + 柔和投影"抽成
                        //   一个贯穿 stage 全高的独立底层,ScoreSheet 只负责画内容(见其 paperBackground=false)。
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .width(lineWidthDp)
                                .fillMaxHeight()
                                .shadow(16.dp, androidx.compose.ui.graphics.RectangleShape, clip = false,
                                    ambientColor = Color(0x15182030), spotColor = Color(0x15182030))
                                .background(com.musicsheet.tv.ui.theme.ScoreAreaBg)
                                .drawBehind {
                                    // 仅左右两条 1dp 竖边框(不画上下),对齐 Web border-left/right
                                    val bw = 1.dp.toPx()
                                    val bc = com.musicsheet.tv.ui.theme.ScoreAreaBorder
                                    drawRect(bc, androidx.compose.ui.geometry.Offset(0f, 0f),
                                        androidx.compose.ui.geometry.Size(bw, size.height))
                                    drawRect(bc, androidx.compose.ui.geometry.Offset(size.width - bw, 0f),
                                        androidx.compose.ui.geometry.Size(bw, size.height))
                                },
                        )
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(top = topPadDp, bottom = with(density) { (stageHeightPx - keyboardHeightPx + 24f).toDp() }),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ScoreSheet(
                                score = score,
                                lineWidthDp = lineWidthDp,
                                sheetLayout = sheetLayout,
                                mode = state.scoreMode,
                                currentBeat = currentBeat,
                                bpm = state.baseBpm * state.speed,
                                isPlaying = state.playState == PlayState.PLAYING,
                                followMode = state.followOn,
                                backingBeat = if (state.followOn) backingBeat else null,
                                abSelectMeasure = if (state.abSelecting) state.abSelectMeasure else null,
                                abSelectLabel = if (state.abSelecting) (if (state.abMarkingB) "B" else "A") else null,
                                abSelectAnchorMeasure = if (state.abSelecting && state.abMarkingB) state.abPendingA else null,
                                abSelectAtRowEnd = if (state.abSelecting) state.abSelectRowEnd else false,
                                abSelectAnchorAtRowEnd = if (state.abSelecting && state.abMarkingB) state.abPendingARowEnd else false,
                                playheadFocused = playheadFocused,
                                seekMode = state.seekMode,
                                cursorMeasure = state.cursorMeasure,
                                abSelection = abDisplaySelection,
                                scrollOffsetPx = scrollState.value.toFloat(),
                                viewportHeightPx = stageHeightPx,
                                // 纸面背景/边框/投影已由上面的全高底层承担,内容层不再重复画。
                                paperBackground = false,
                            )
                        }

                        // 瀑布 Overlay(跨 stage 宽,键盘上方区域)
                        val treblePiece = remember(score) {
                            rangeToPiece(score, 0, score.meta.totalMeasures, ActiveStaff.TREBLE)
                        }
                        val bassPiece = remember(score) {
                            rangeToPiece(score, 0, score.meta.totalMeasures, ActiveStaff.BASS)
                        }
                        val allMidis = remember(score) {
                            (treblePiece.notes + bassPiece.notes).mapNotNull { it.midi }
                        }
                        val range = remember(allMidis, stageWidthPx, state.whiteW) {
                            // 【P0-1】键盘铺满容器:computeAutoRange 只作兜底建议值,
                            //   真实 range 由 fitKeyRange 按 stage 宽 + 键宽算出(对齐 Web applyKeyWidth)。
                            val fallback = computeAutoRange(allMidis)
                            com.musicsheet.tv.ui.practice.coords.fitKeyRange(stageWidthPx, whiteWPx, fallback)
                        }
                        val whiteW = whiteWPx
                        val fallNotes = remember(treblePiece, bassPiece) {
                            parseFallNotes(treblePiece, bassPiece)
                        }
                        // active staff 输入(键盘高亮 + 瀑布命中共享)
                        val trebleStarts = remember(treblePiece) {
                            com.musicsheet.tv.core.model.noteStartBeats(treblePiece)
                        }
                        val bassStarts = remember(bassPiece) {
                            com.musicsheet.tv.core.model.noteStartBeats(bassPiece)
                        }
                        val staffs = remember(treblePiece, bassPiece, trebleStarts, bassStarts) {
                            listOf(
                                com.musicsheet.tv.ui.practice.coords.ActiveStaffInput(treblePiece.notes, trebleStarts, 'R'),
                                com.musicsheet.tv.ui.practice.coords.ActiveStaffInput(bassPiece.notes, bassStarts, 'L'),
                            )
                        }
                        val handFilterChar = when (state.handFilter) {
                            HandFilter.BOTH -> 'B'
                            HandFilter.RIGHT -> 'R'
                            HandFilter.LEFT -> 'L'
                        }
                        val activeKeys = remember(state.followOn, currentBeat, fallNotes, handFilterChar, state.fingering, score, state.refreshTick) {
                            if (state.followOn) emptySet() else {
                                val beat = currentBeat.toDouble()
                                // 视觉同步容差：瀑布方块有高度/圆角/阴影，截图上“已经落到白键附近”会比音频精确 beat 更早。
                                // Web/瀑布视觉里方块底部接近键床时用户会认为已经命中；这里给约 42px(0.25拍×170px/拍)
                                // 的视觉提前量，只影响键盘点亮，不影响播放/节拍/音频。
                                val visualLeadBeats = 0.25
                                fallNotes.mapNotNull { fn ->
                                    if (handFilterChar != 'B' && fn.hand != handFilterChar) return@mapNotNull null
                                    val dist = fn.beat - beat
                                    if (!(dist <= visualLeadBeats && dist > -fn.duration + com.musicsheet.tv.core.model.BEAT_EPS)) {
                                        return@mapNotNull null
                                    }
                                    val mapped = com.musicsheet.tv.ui.practice.coords.highlightMidi(fn.note, score.meta.key, state.fingering)
                                        ?: fn.midi
                                    com.musicsheet.tv.ui.practice.widgets.ActiveKey(mapped, fn.hand)
                                }.toSet()
                            }
                        }
                        // 跟弹键盘集合:目标键(蓝/橙)/淡色键/绿键(按对+按下的非目标键)/红键(按错)
                        val followKeyboard = remember(state.followOn, followFrame, pressedMidis, score, state.fingering) {
                            val fr = followFrame
                            if (!state.followOn || fr == null) null else {
                                val keySig = score.meta.key
                                val fing = state.fingering
                                fun mapNote(n: PlayableNote): com.musicsheet.tv.ui.practice.widgets.ActiveKey {
                                    val mapped = com.musicsheet.tv.ui.practice.coords.highlightMidi(n.note, keySig, fing) ?: n.midi
                                    return com.musicsheet.tv.ui.practice.widgets.ActiveKey(mapped, n.hand)
                                }
                                val targets = fr.targetNotes.map { mapNote(it) }.toSet()
                                val soft = fr.softNotes.map {
                                    val mapped = com.musicsheet.tv.ui.practice.coords.highlightMidi(it.note, keySig, fing) ?: it.midi
                                    com.musicsheet.tv.ui.practice.widgets.ActiveKey(mapped, it.hand, soft = true)
                                }.toSet()
                                val hitMapped = fr.hitNotes.map {
                                    com.musicsheet.tv.ui.practice.coords.highlightMidi(it.note, keySig, fing) ?: it.midi
                                }.toSet()
                                // 一直按住的上一步同音不能显示按对绿色(150ms 后显示目标提示色)
                                val blockedRaw = fr.hiddenMidis + fr.repeatMidis + fr.wrongMidis
                                val green = hitMapped + mapPressedMidis(pressedMidis - blockedRaw, keySig, fing)
                                val wrong = mapPressedMidis(fr.wrongMidis, keySig, fing)
                                Triple(targets + soft, green, wrong)
                            }
                        }
                        val keyboardActiveKeys = followKeyboard?.first ?: activeKeys
                        val keyboardGreenMidis = followKeyboard?.second ?: midiPressedKeys
                        val keyboardWrongMidis = followKeyboard?.third ?: emptySet()

                        // 瀑布 Overlay:浮层式,上边界=当前行底,下边界=键盘顶(对齐 Web .pa-fall)
                        Waterfall(
                            currentBeat = currentBeat,
                            fallNotes = fallNotes,
                            range = range,
                            whiteW = whiteW,
                            handFilter = handFilterChar,
                            topY = fallTopPx,
                            hitY = keyboardTopPx,
                            fingering = state.fingering,
                            key = score.meta.key,
                            hitMidis = if (state.followOn) followFrame?.hitMidis ?: emptySet() else emptySet(),
                            hitStepBeat = if (state.followOn) followFrame?.stepBeat else null,
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .fillMaxSize(),
                        )

                        Keyboard(
                            range = range,
                            whiteW = whiteW,
                            labels = state.keyLabels,
                            key = score.meta.key,
                            activeKeys = keyboardActiveKeys,
                            pressedMidis = keyboardGreenMidis,
                            wrongMidis = keyboardWrongMidis,
                            metroPulse = state.metroPulse,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            height = keyboardHeightDp,
                        )
                        // 侧边悬浮信息卡片:调号/拍号/小节(从顶栏移出,节省工具栏空间)
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                                .shadow(4.dp, RoundedCornerShape(8.dp))
                                .background(com.musicsheet.tv.ui.theme.Card, RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                keyLabelText,
                                color = com.musicsheet.tv.ui.theme.Accent,
                                fontSize = 13.sp,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            )
                            Text(timeLabelText, color = com.musicsheet.tv.ui.theme.Ink2, fontSize = 12.sp)
                            val shownMeasure = if (state.abSelecting) {
                                val total = score.meta.totalMeasures
                                if (state.abSelectRowEnd && state.abSelectMeasure > 0) {
                                    (state.abSelectMeasure - 1).coerceIn(0, (total - 1).coerceAtLeast(0))
                                } else {
                                    state.abSelectMeasure.coerceIn(0, (total - 1).coerceAtLeast(0))
                                }
                            } else state.currentMeasure
                            Text(
                                "第 ${shownMeasure.coerceIn(0, (score.meta.totalMeasures - 1).coerceAtLeast(0)) + 1}/${score.meta.totalMeasures} 小节",
                                color = com.musicsheet.tv.ui.theme.Ink2,
                                fontSize = 12.sp,
                            )
                        }
                        // 提示卡片:放在舞台最上层,舞台上方居中,3 秒后消失;
                        // 跟弹开启且未接琴期间常显「未检测到电子琴」
                        val persistentMidiNotice = if (state.followOn && !state.midiConnected) "未检测到电子琴" else null
                        val noticeText = state.notice ?: persistentMidiNotice
                        if (noticeText != null) {
                            Text(
                                noticeText,
                                color = com.musicsheet.tv.ui.theme.Accent,
                                fontSize = 13.sp,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 12.dp)
                                    .shadow(4.dp, RoundedCornerShape(6.dp))
                                    .background(com.musicsheet.tv.ui.theme.Card, RoundedCornerShape(6.dp))
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
                // 隐藏焦点锚点:不抢视觉、不参与布局,只用来承接"谱面播放头焦点",
                // 让顶栏按钮失去焦点框并让 onFocusChanged 驱动 playheadFocused。
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .align(Alignment.Center)
                        .focusRequester(playheadFocusRequester)
                        .onFocusChanged { playheadFocused = it.isFocused }
                        .focusable()
                )
            }
        }
    }
    }
}

/** 播放头 D-pad 导航用的 onset(真实音符;x 为谱面内部坐标,跨行按 x 最接近定位同列)。 */
private data class PlayheadNavOnset(val beat: Double, val x: Double, val sysIdx: Int)

private fun buildPlayheadNavOnsets(
    layout: com.musicsheet.tv.ui.practice.widgets.ScoreSheetLayout?
): List<PlayheadNavOnset> {
    if (layout == null) return emptyList()
    val raw = ArrayList<PlayheadNavOnset>()
    layout.systems.forEachIndexed { sysIdx, sys ->
        val tStarts = com.musicsheet.tv.core.model.noteStartBeats(sys.treblePiece)
        val tNotes = sys.treblePiece.notes
        val tX = sys.trebleLayout.noteX
        for (i in tNotes.indices) {
            val n = tNotes[i]
            if (n.midi != null && i < tStarts.size && i < tX.size) {
                raw.add(PlayheadNavOnset(sys.beatStart + tStarts[i], tX[i], sysIdx))
            }
        }
        val bStarts = com.musicsheet.tv.core.model.noteStartBeats(sys.bassPiece)
        val bNotes = sys.bassPiece.notes
        val bX = sys.bassLayout.noteX
        for (i in bNotes.indices) {
            val n = bNotes[i]
            if (n.midi != null && i < bStarts.size && i < bX.size) {
                raw.add(PlayheadNavOnset(sys.beatStart + bStarts[i], bX[i], sysIdx))
            }
        }
    }
    raw.sortBy { it.beat }
    val eps = com.musicsheet.tv.core.model.BEAT_EPS
    val out = ArrayList<PlayheadNavOnset>(raw.size)
    for (o in raw) {
        if (out.isEmpty() || kotlin.math.abs(o.beat - out.last().beat) > eps) out.add(o)
    }
    return out
}

/**
 * AB 选区光标解析:全局小节线边界 + 是否行尾 → (system 下标, 行内小节线位置 0..measureCount)。
 * 同一个全局边界值在换行处可表示上一行行尾或下一行行首,类似文本编辑器光标。
 */
private fun resolveAbCursor(
    systems: List<SystemGeom>,
    boundary: Int,
    rowEnd: Boolean,
    totalMeasures: Int,
): Pair<Int, Int> {
    if (systems.isEmpty()) return -1 to 0
    if (rowEnd) {
        val idx = systems.indexOfFirst { it.startMeasure + it.measureCount == boundary }
        if (idx >= 0) return idx to systems[idx].measureCount
    }
    if (boundary >= totalMeasures) {
        val idx = systems.lastIndex
        return idx to systems[idx].measureCount
    }
    val idx = systems.indexOfFirst { boundary >= it.startMeasure && boundary < it.startMeasure + it.measureCount }
    if (idx < 0) return -1 to 0
    return idx to (boundary - systems[idx].startMeasure)
}

private fun KeyName.wire(): String = when (this) {
    KeyName.C -> "C"; KeyName.G -> "G"; KeyName.D -> "D"; KeyName.A -> "A"
    KeyName.E -> "E"; KeyName.B -> "B"; KeyName.F_SHARP -> "F#"; KeyName.F -> "F"
    KeyName.B_FLAT -> "Bb"; KeyName.E_FLAT -> "Eb"; KeyName.A_FLAT -> "Ab"
    KeyName.D_FLAT -> "Db"; KeyName.G_FLAT -> "Gb"
}

@Composable
private fun LoadingView() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        androidx.compose.material3.Text("加载曲谱…", color = Color.White)
    }
}

@Composable
private fun ErrorView(msg: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            androidx.compose.material3.Text("加载失败", color = Color.White)
            androidx.compose.material3.Text(msg, color = Color.Gray)
        }
    }
}
