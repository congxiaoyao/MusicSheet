package com.musicsheet.tv.ui.practice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.midi.UsbMidiInput
import com.musicsheet.tv.render.ScoreMode
import com.musicsheet.tv.ui.practice.coords.KeyRange
import com.musicsheet.tv.ui.practice.coords.computeAutoRange
import com.musicsheet.tv.ui.practice.coords.mapPressedMidis
import com.musicsheet.tv.ui.practice.widgets.HandFilter
import com.musicsheet.tv.ui.practice.widgets.Keyboard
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
    // 离开练琴页时取消"左右切播放头停顿后续播"任务,防止回到曲库后自动出声
    DisposableEffect(scoreId) {
        onDispose { viewModel.cancelPlayheadResume() }
    }
    val state by viewModel.state.collectAsState()
    // 【P2-5】高频 beat 独立订阅 —— 与 state 解耦,顶栏/设置浮层只依赖 state(过小节才变),
    //   只有谱面/瀑布/键盘这三个逐帧绘制的组件读 currentBeat。
    val currentBeat by viewModel.beat.collectAsState()
    val score = state.score

    // ── USB-MIDI 电钢琴(自动识别 + 热插拔;弹奏时实时高亮屏幕键盘对应键) ──
    val appContext = LocalContext.current.applicationContext
    val midiPressedState = remember(scoreId) { mutableStateOf<Set<Int>>(emptySet()) }
    DisposableEffect(scoreId) {
        val midi = UsbMidiInput(
            context = appContext,
            onNoteOn = { note -> midiPressedState.value = midiPressedState.value + note },
            onNoteOff = { note -> midiPressedState.value = midiPressedState.value - note },
            onCleared = { midiPressedState.value = emptySet() },
        )
        midi.start()
        onDispose { midi.stop() }
    }
    val midiPressedKeys = remember(midiPressedState.value, score?.meta?.key, state.fingering) {
        val keySig = score?.meta?.key
        if (keySig == null) emptySet()
        else mapPressedMidis(midiPressedState.value, keySig, state.fingering)
    }

    val sheetLayout = remember(score, state.scoreWidthDp, state.scoreMode) {
        score?.let { computeSheetLayout(it, state.scoreWidthDp.toDouble()) }
    }
    val playFocusRequester = remember { FocusRequester() }
    val playheadFocusRequester = remember { FocusRequester() }
    var playheadFocused by remember { mutableStateOf(false) }
    var playButtonFocused by remember { mutableStateOf(false) }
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
        sheetLayout.systems.indexOfFirst { beatNow >= it.beatStart && beatNow < it.beatEnd }
    } else -1

    fun exitPlayheadFocus() {
        playheadFocused = false
        runCatching { playFocusRequester.requestFocus() }
    }

    fun enterPlayheadFocus() {
        playheadFocused = true
        runCatching { playheadFocusRequester.requestFocus() }
    }

    fun movePlayheadHorizontal(delta: Int) {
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
        viewModel.seekByPlayhead(target.beat, pauseThenResume = true)
    }

    fun movePlayheadVertical(delta: Int) {
        val layout = sheetLayout ?: return
        if (layout.systems.isEmpty()) return
        val cur = viewModel.currentBeatNow()
        var sysIdx = layout.systems.indexOfFirst { cur >= it.beatStart && cur < it.beatEnd }
        if (sysIdx < 0) sysIdx = layout.systems.lastIndex
        val targetSys = sysIdx + delta
        if (targetSys < 0) {
            // 首行再按上:焦点回顶栏(对齐需求:上→首行→顶栏)
            exitPlayheadFocus()
            return
        }
        if (targetSys >= layout.systems.size) return
        val curSys = layout.systems[sysIdx]
        val anchorX = navOnsets.lastOrNull {
            it.sysIdx == sysIdx && it.beat <= cur + com.musicsheet.tv.core.model.BEAT_EPS
        }?.x ?: curSys.trebleLayout.contentLeft
        val targets = navBeats.filter { it.sysIdx == targetSys }
        val target = targets.minByOrNull { kotlin.math.abs(it.x - anchorX) } ?: return
        viewModel.seekByPlayhead(target.beat, pauseThenResume = false)
    }

    fun handleBack() {
        when {
            state.abGridMarking -> viewModel.toggleAbGridMarking()
            state.seekMode -> viewModel.toggleSeekMode()
            playheadFocused -> exitPlayheadFocus()
            state.settingsOpen -> viewModel.toggleSettings()
            state.abPanelOpen -> viewModel.toggleAbPanel()
            else -> onBack()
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
            // AB 网格标记模式:←/→ 移网格光标,OK 标 A/B,BACK 退出
            if (state.abGridMarking) {
                return@onPreviewKeyEvent when (kc) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { viewModel.moveAbGrid(-1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { viewModel.moveAbGrid(1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> { viewModel.confirmAbGrid(); true }
                    android.view.KeyEvent.KEYCODE_BACK -> { handleBack(); true }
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
                    PracticeControls(
                        title = score.meta.title,
                        keyLabel = "${score.meta.key.name.wire()} 大调",
                        timeLabel = "${score.meta.time.num}/${score.meta.time.den}",
                        currentMeasure = state.currentMeasure.coerceIn(0, (score.meta.totalMeasures - 1).coerceAtLeast(0)),
                        totalMeasures = score.meta.totalMeasures,
                        playState = state.playState,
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
                        abGridMarking = state.abGridMarking,
                        abGridCursor = state.abGridCursor,
                        abMarkingB = state.abMarkingB,
                        abPendingA = state.abPendingA,
                        whiteW = state.whiteW,
                        onBack = onBack,
                        onTogglePlay = viewModel::togglePlay,
                        onHand = viewModel::setHandFilter,
                        onMetro = viewModel::toggleMetro,
                        onSpeedChange = viewModel::setSpeed,
                        onToggleAb = viewModel::toggleAb,
                        onToggleAbPanel = viewModel::toggleAbPanel,
                        onSetAbPreset = viewModel::setAbPreset,
                        onSetAbInterval = viewModel::setAbInterval,
                        onToggleAbGridMarking = viewModel::toggleAbGridMarking,
                        onClearAb = viewModel::clearAbSelection,
                        onToggleSettings = viewModel::toggleSettings,
                        onSetScoreMode = viewModel::setScoreMode,
                        onSetKeyLabels = viewModel::setKeyLabels,
                        onSetFingering = viewModel::setFingering,
                        onSetScoreWidth = viewModel::setScoreWidth,
                        onSetWhiteW = viewModel::setWhiteW,
                        onSetBaseBpm = viewModel::setBaseBpm,
                        playFocusRequester = playFocusRequester,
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
                        // AB 状态角标(AB 开启时右上角常显 A/B 小节)
                        if (state.abState.on && state.abState.selection != null) {
                            val sel = state.abState.selection!!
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
                        // 换行才滚:仅当系统变化时滚动到 staffTopY 锚定(目标 = topPad + staffTopY*scale - currentTopPad)
                        LaunchedEffect(curSysIdx, sheetLayout) {
                            val tgt = com.musicsheet.tv.ui.practice.coords.computeTeleprompterScrollTarget(
                                curSysIdx = curSysIdx,
                                systems = sheetLayout.systems,
                                scale = scale,
                                topPadPx = topPadPx,
                                currentTopPadPx = currentTopPadPx,
                                maxScroll = scrollState.maxValue,
                                lastSysIdx = lastSysIdx,
                            )
                            if (tgt != null) {
                                scrollState.animateScrollTo(tgt)
                                lastSysIdx = curSysIdx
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
                                playheadFocused = playheadFocused,
                                seekMode = state.seekMode,
                                cursorMeasure = state.cursorMeasure,
                                abSelection = state.abState.selection,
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
                        val activeKeys = remember(currentBeat, fallNotes, handFilterChar, state.fingering, score, state.refreshTick) {
                            val beat = currentBeat.toDouble()
                            // 视觉同步容差：瀑布方块有高度/圆角/阴影，截图上“已经落到白键附近”会比音频精确 beat 更早。
                            // Web/瀑布视觉里方块底部接近键床时用户会认为已经命中；这里给约 42px(0.25拍×170px/拍)
                            // 的视觉提前量，只影响键盘点亮，不影响播放/节拍/音频。
                            val visualLeadBeats = 0.25
                            val keys = fallNotes.mapNotNull { fn ->
                                if (handFilterChar != 'B' && fn.hand != handFilterChar) return@mapNotNull null
                                val dist = fn.beat - beat
                                if (!(dist <= visualLeadBeats && dist > -fn.duration + com.musicsheet.tv.core.model.BEAT_EPS)) {
                                    return@mapNotNull null
                                }
                                val mapped = com.musicsheet.tv.ui.practice.coords.highlightMidi(fn.note, score.meta.key, state.fingering)
                                    ?: fn.midi
                                com.musicsheet.tv.ui.practice.widgets.ActiveKey(mapped, fn.hand)
                            }.toSet()
                            keys
                        }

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
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .fillMaxSize(),
                        )

                        Keyboard(
                            range = range,
                            whiteW = whiteW,
                            labels = state.keyLabels,
                            key = score.meta.key,
                            activeKeys = activeKeys,
                            pressedMidis = midiPressedKeys,
                            metroPulse = state.metroPulse,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            height = keyboardHeightDp,
                        )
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
