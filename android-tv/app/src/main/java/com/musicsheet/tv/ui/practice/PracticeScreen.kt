package com.musicsheet.tv.ui.practice

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.core.model.ActiveStaff
import com.musicsheet.tv.core.model.Piece
import com.musicsheet.tv.core.model.rangeToPiece
import com.musicsheet.tv.core.model.beatsPerBar
import com.musicsheet.tv.render.ScoreMode
import com.musicsheet.tv.ui.practice.coords.KeyRange
import com.musicsheet.tv.ui.practice.coords.computeAutoRange
import com.musicsheet.tv.ui.practice.widgets.HandFilter
import com.musicsheet.tv.ui.practice.widgets.Keyboard
import com.musicsheet.tv.ui.practice.widgets.PracticeControls
import com.musicsheet.tv.ui.practice.widgets.ScoreSheet
import com.musicsheet.tv.ui.practice.widgets.Waterfall
import com.musicsheet.tv.ui.practice.widgets.parseFallNotes
import com.musicsheet.tv.ui.practice.widgets.computeSheetLayout

// 练琴页 —— 移植自 Web practice-app.ts
// 阶段 4:静态布局(控制条 + 谱表滚动区 + 键盘)。动画联动在阶段 6。

@Composable
fun PracticeScreen(
    viewModel: PracticeViewModel,
    scoreId: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(scoreId) { viewModel.load(scoreId) }
    val state by viewModel.state.collectAsState()
    val score = state.score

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
            // AB 网格标记模式:←/→ 移网格光标,OK 标 A/B,BACK 退出
            if (state.abGridMarking) {
                when (key.nativeKeyEvent.keyCode) {
                    android.view.KeyEvent.KEYCODE_DPAD_LEFT -> { viewModel.moveAbGrid(-1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> { viewModel.moveAbGrid(1); true }
                    android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> { viewModel.confirmAbGrid(); true }
                    android.view.KeyEvent.KEYCODE_BACK -> { viewModel.toggleAbGridMarking(); true }
                    else -> false
                }
            } else
            // seek 模式:←/→ 移光标,OK 确认 seek,BACK 退出
            when (key.nativeKeyEvent.keyCode) {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (state.seekMode) { viewModel.moveCursor(-1); true } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (state.seekMode) { viewModel.moveCursor(1); true } else false
                }
                android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.KEYCODE_ENTER -> {
                    if (state.seekMode) { viewModel.confirmSeek(); true } else false
                }
                android.view.KeyEvent.KEYCODE_BACK -> {
                    if (state.seekMode) { viewModel.toggleSeekMode(); true } else false
                }
                android.view.KeyEvent.KEYCODE_MENU -> {
                    viewModel.toggleSeekMode(); true
                }
                // 遥控器媒体键(对齐 03 §4.7):PLAY/PAUSE 切换播放
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    viewModel.togglePlay(); true
                }
                else -> false
            }
        }
    ) {
        when {
            state.loading -> LoadingView()
            state.error != null -> ErrorView(state.error!!)
            score != null -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    // 顶部控制条
                    PracticeControls(
                        title = score.meta.title,
                        keyLabel = "${score.meta.key.name.wire()} 大调",
                        timeLabel = "${score.meta.time.num}/${score.meta.time.den}",
                        currentMeasure = com.musicsheet.tv.core.model.measureOfBeat(
                            state.currentBeat.toDouble(),
                            com.musicsheet.tv.core.model.beatsPerBar(score.meta.time)
                        ).coerceIn(0, score.meta.totalMeasures - 1),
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
                    )
                    // 整体进度条(beat/totalBeats,对齐 03 §4.7 TV 增强)
                    val totalBeats = score.meta.totalMeasures * com.musicsheet.tv.core.model.beatsPerBar(score.meta.time).toFloat()
                    val progress = if (totalBeats > 0) (state.currentBeat / totalBeats).coerceIn(0f, 1f) else 0f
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
                        val keyboardHeightDp = 140.dp
                        val keyboardHeightPx = with(LocalDensity.current) { keyboardHeightDp.toPx() }
                        // 谱表(居中定宽列,可滚动)
                        val lineWidthDp = state.scoreWidthDp.dp
                        val scrollState = rememberScrollState()
                        val sheetLayout = remember(score, lineWidthDp) {
                            computeSheetLayout(score, state.scoreWidthDp.toDouble() * 3.0)
                        }
                        val density = LocalDensity.current
                        // 提词器滚动 + 行底回调链路(对齐 Web computeScrollTarget:1103 / notifyLineLayout:1219)
                        // 换行才滚闸门:lastSysIdx 记上次系统,仅变化时 animateScrollTo(对齐 onTick:1248-1254)
                        var lastSysIdx by remember { mutableStateOf(-1) }
                        // 行底突跳钳制记录(对齐 practice-app.ts updateBounds 换行钳制)
                        var lastLineBottomPx by remember { mutableStateOf(0f) }
                        val beatDouble = state.currentBeat.toDouble()
                        val curSysIdx = if (sheetLayout.systems.isNotEmpty()) {
                            sheetLayout.systems.indexOfFirst { beatDouble >= it.beatStart && beatDouble < it.beatEnd }
                        } else -1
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
                        Column(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxSize()
                                .verticalScroll(scrollState)
                                .padding(top = topPadDp, bottom = 160.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            ScoreSheet(
                                score = score,
                                lineWidthDp = lineWidthDp,
                                sheetLayout = sheetLayout,
                                mode = state.scoreMode,
                                currentBeat = state.currentBeat,
                                seekMode = state.seekMode,
                                cursorMeasure = state.cursorMeasure,
                                abSelection = state.abState.selection,
                                scrollOffsetPx = scrollState.value.toFloat(),
                                viewportHeightPx = stageHeightPx,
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
                        val range = remember(allMidis) { computeAutoRange(allMidis) }
                        val whiteW = state.whiteW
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
                        val activeKeys = remember(state.currentBeat, staffs, handFilterChar, state.fingering, score, state.refreshTick) {
                            com.musicsheet.tv.ui.practice.coords.computeActiveMidis(
                                state.currentBeat.toDouble(), staffs, handFilterChar
                            ).mapNotNull { an ->
                                // 应用指法映射:cfixed 时把原始 midi 映射到 C 调白键位置
                                val sel = staffs.find { it.hand == an.hand }
                                val noteIdx = sel?.let { com.musicsheet.tv.ui.practice.coords.noteIndexAtBeat(state.currentBeat.toDouble(), it.starts, it.notes) } ?: -1
                                val note = sel?.notes?.getOrNull(noteIdx)
                                val mapped = if (note != null) {
                                    com.musicsheet.tv.ui.practice.coords.highlightMidi(note, score.meta.key, state.fingering)
                                } else an.midi
                                if (mapped != null) com.musicsheet.tv.ui.practice.widgets.ActiveKey(mapped, an.hand) else null
                            }.toSet()
                        }

                        // 瀑布 Overlay:浮层式,上边界=当前行底,下边界=键盘顶(对齐 Web .pa-fall)
                        Waterfall(
                            currentBeat = state.currentBeat,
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
                            metroPulse = state.metroPulse,
                            modifier = Modifier.align(Alignment.BottomCenter),
                            height = keyboardHeightDp,
                        )
                    }
                }
            }
        }
    }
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
