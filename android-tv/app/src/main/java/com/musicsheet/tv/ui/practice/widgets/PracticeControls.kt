package com.musicsheet.tv.ui.practice.widgets

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.layout.size as layoutSize
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import com.musicsheet.tv.ui.theme.Accent

// 单手过滤模式
enum class HandFilter { BOTH, RIGHT, LEFT }

// 播放状态
enum class PlayState { STOPPED, PLAYING, PAUSED }

/** 控制条按钮(浅色,对齐 Web .pr-ab-btn/.pr-metro:透明底 + hover 白底边框) */
@Composable
private fun CtrlButton(
    icon: ImageVector? = null,
    text: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = com.musicsheet.tv.ui.theme.Muted2,
    bg: Color = androidx.compose.ui.graphics.Color.Transparent,
    highlighted: Boolean = false,
) {
    val borderColor = if (highlighted) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Line
    val bgColor = if (highlighted) com.musicsheet.tv.ui.theme.Card else bg
    val contentColor = if (highlighted) com.musicsheet.tv.ui.theme.Accent else tint
    Box(
        modifier = modifier
            .size(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(bgColor)
            .then(Modifier.border(1.dp, borderColor, RoundedCornerShape(10.dp)))
            .clickable(onClick = onClick)
            .tvFocusable(10),
        contentAlignment = Alignment.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = text, tint = contentColor)
        } else if (text != null) {
            Text(text, color = contentColor, fontSize = 13.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
        }
    }
}

/** 【P2-6】TV 焦点视觉:遥控器操作时必须能看出焦点在哪。
 *  旧实现所有控件只加 `.focusable()` 而无任何反馈(LibraryScreen 反倒做了 scale+border)。
 *  这里统一为「accent 描边 + 轻微放大」,与 ScoreCard 的 focus 规范一致。
 *
 *  用法:`Modifier.tvFocusable(shape)` 替代裸 `.focusable()`。
 *  注:`graphicsLayer` 做缩放不影响布局(不挤动相邻控件),`border` 用 accent 2dp 保证远距离可见。
 */
@Composable
private fun Modifier.tvFocusable(
    cornerDp: Int = 9,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused) 1.12f else 1f,
        tween(140), label = "tvFocusScale",
    )
    val shape = RoundedCornerShape(cornerDp.dp)
    return this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .then(
            if (focused) Modifier
                // 对齐播放头焦点态:accent 蓝描边 + 白色内描边 + 淡蓝底,远距离也能看清当前焦点
                .background(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.14f), shape)
                .border(3.dp, com.musicsheet.tv.ui.theme.Accent, shape)
                .border(1.dp, Color.White, shape)
            else Modifier
        )
        .onFocusChanged { focused = it.isFocused }
        .focusable()
}

/** 练琴页顶部控制条 —— 移植自 Web practice-controls.ts */
@Composable
fun PracticeControls(
    title: String,
    keyLabel: String,
    timeLabel: String,
    currentMeasure: Int,
    totalMeasures: Int,
    playState: PlayState,
    handFilter: HandFilter,
    metroOn: Boolean,
    speed: Float,
    baseBpm: Int,
    abOn: Boolean,
    settingsOpen: Boolean,
    scoreMode: com.musicsheet.tv.render.ScoreMode,
    keyLabels: KeyLabels,
    fingering: com.musicsheet.tv.ui.practice.coords.FingeringMode,
    scoreWidthDp: Int,
    abPanelOpen: Boolean,
    abInterval: Double,
    abGridMarking: Boolean,
    abGridCursor: Int,
    /** 【P1-3】网格标记阶段:false=等待标 A,true=等待标 B。用于提示文案与已标 A 高亮。 */
    abMarkingB: Boolean = false,
    /** 【P1-3】已标定的 A 小节(网格上用弱 accent 标出)。 */
    abPendingA: Int? = null,
    whiteW: Float,
    onBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onHand: (HandFilter) -> Unit,
    onMetro: () -> Unit,
    onSpeedChange: (Float) -> Unit,
    onToggleAb: () -> Unit,
    onToggleAbPanel: () -> Unit,
    onSetAbPreset: (String) -> Unit,
    onSetAbInterval: (Double) -> Unit,
    onToggleAbGridMarking: () -> Unit,
    onClearAb: () -> Unit,
    onToggleSettings: () -> Unit,
    onSetScoreMode: (com.musicsheet.tv.render.ScoreMode) -> Unit,
    onSetKeyLabels: (KeyLabels) -> Unit,
    onSetFingering: (com.musicsheet.tv.ui.practice.coords.FingeringMode) -> Unit,
    onSetScoreWidth: (Int) -> Unit,
    onSetWhiteW: (Float) -> Unit,
    /** 【P0-4】调基础 BPM(40..240)。Web 的 baseBpm 每曲持久化,TV 端用设置浮层分档+步进提供入口。 */
    onSetBaseBpm: (Int) -> Unit = {},
    /** 进入练琴页时的初始焦点目标(播放按钮)。 */
    playFocusRequester: FocusRequester? = null,
    onPlayFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .shadow(8.dp, RectangleShape, clip = false, ambientColor = Color(0x22101828), spotColor = Color(0x22101828))
            .background(com.musicsheet.tv.ui.theme.BarBg)
            .drawBehind {
                val bw = 1.dp.toPx()
                drawRect(
                    color = com.musicsheet.tv.ui.theme.BarBorder.copy(alpha = 0.82f),
                    topLeft = Offset(0f, size.height - bw),
                    size = Size(size.width, bw),
                )
            }
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 返回(34×34 圆角10 灰,对齐 .pr-back)
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(onClick = onBack)
                .tvFocusable(10),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = com.musicsheet.tv.ui.theme.Muted) }
        // 标题(16sp/700 墨色,对齐 .pr-title)
        Text(
            title,
            color = com.musicsheet.tv.ui.theme.Ink,
            fontSize = 15.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 210.dp),
        )
        // 徽章(胶囊形 圆角999,对齐 .pr-meta span)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(com.musicsheet.tv.ui.theme.ChipBg)
                .border(1.dp, com.musicsheet.tv.ui.theme.ChipBorder, RoundedCornerShape(50))
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) { Text(keyLabel, color = com.musicsheet.tv.ui.theme.Ink2, fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(com.musicsheet.tv.ui.theme.ChipBg)
                .border(1.dp, com.musicsheet.tv.ui.theme.ChipBorder, RoundedCornerShape(50))
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) { Text(timeLabel, color = com.musicsheet.tv.ui.theme.Ink2, fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) }
        // 当前小节号常显(对齐 03 §4.7 TV 增强)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(com.musicsheet.tv.ui.theme.ChipBg)
                .border(1.dp, com.musicsheet.tv.ui.theme.ChipBorder, RoundedCornerShape(50))
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) { Text("第 ${currentMeasure + 1}/$totalMeasures 小节", color = com.musicsheet.tv.ui.theme.Ink2, fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) }

        Spacer(Modifier.width(8.dp))

        // 播放/暂停(40×40 圆形深色 action,对齐 .pr-play)
        PlayPauseButton(
            isPlaying = playState == PlayState.PLAYING,
            onClick = onTogglePlay,
            focusRequester = playFocusRequester,
            onFocusChanged = onPlayFocusChanged,
        )

        // AB 循环(激活只文字变色 + 左圆点常亮,对齐 .pr-ab-btn)
        AbToggleButton(on = abOn, panelOpen = abPanelOpen, onClick = onToggleAbPanel)

        Spacer(Modifier.weight(1f))

        // 单手过滤(分段容器 SegBg,对齐 .pr-hand)
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(com.musicsheet.tv.ui.theme.SegBg)
                .padding(2.dp),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            HandFilter.values().forEach { hf ->
                val label = when (hf) { HandFilter.BOTH -> "双手"; HandFilter.RIGHT -> "右手"; HandFilter.LEFT -> "左手" }
                val selected = handFilter == hf
                val selColor = when (hf) {
                    HandFilter.RIGHT -> com.musicsheet.tv.ui.theme.HandRightStrong
                    HandFilter.LEFT -> com.musicsheet.tv.ui.theme.HandLeftStrong
                    HandFilter.BOTH -> com.musicsheet.tv.ui.theme.Ink2
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (selected) com.musicsheet.tv.ui.theme.Card else androidx.compose.ui.graphics.Color.Transparent)
                        .clickable { onHand(hf) }
                        .tvFocusable(7)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(label, color = if (selected) selColor else com.musicsheet.tv.ui.theme.Muted2, fontSize = 12.sp, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium)
                }
            }
        }
        // 速度调节(−/BPM/+,容器圆角11 白底边框,对齐 .pr-tempo)
        // 【P0-4】读数改为 round(baseBpm × speed) —— 对齐 Web setBpm(base×speed) 回显。
        //   旧实现显示裸 baseBpm 而 −/+ 调的是 speed,导致"音变快了但数字一动不动",用户以为按钮坏了。
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(11.dp))
                .background(com.musicsheet.tv.ui.theme.Card)
                .border(1.dp, com.musicsheet.tv.ui.theme.Line, RoundedCornerShape(11.dp))
                .padding(3.dp)
                .height(26.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            CtrlButton(text = "−", onClick = { onSpeedChange((speed - 0.05f).coerceIn(0.4f, 1.6f)) }, modifier = Modifier.size(26.dp))
            Text(
                "${kotlin.math.round(baseBpm * speed).toInt()}",
                color = com.musicsheet.tv.ui.theme.Ink, fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            CtrlButton(text = "+", onClick = { onSpeedChange((speed + 0.05f).coerceIn(0.4f, 1.6f)) }, modifier = Modifier.size(26.dp))
        }
        Text("bpm", color = com.musicsheet.tv.ui.theme.Muted, fontSize = 8.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        // 【P0-4】变速倍率提示(speed≠1 时显示 ×N,让用户知道当前读数是 base 的几倍)
        if (kotlin.math.abs(speed - 1f) > 0.001f) {
            Text("×${String.format("%.2f", speed)}", color = com.musicsheet.tv.ui.theme.Accent,
                fontSize = 10.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        }

        // 设置齿轮(开关浮层)
        CtrlButton(text = "设置", onClick = onToggleSettings, highlighted = settingsOpen)
    }

    // AB 面板浮层(浅色卡片:选区预设 + 间隔调节 + 循环开关 + 网格)
    if (abPanelOpen) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(com.musicsheet.tv.ui.theme.Card)
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text("AB选区:", color = com.musicsheet.tv.ui.theme.Muted, fontSize = 13.sp)
            // 分段容器(对齐 .pr-seg:SegBg 底 + 选中白底 accent 字)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(com.musicsheet.tv.ui.theme.SegBg)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                listOf("full" to "整曲", "first" to "前半", "second" to "后半").forEach { (preset, label) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(com.musicsheet.tv.ui.theme.Card)
                            .clickable { onSetAbPreset(preset) }
                            .tvFocusable(4)
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    ) { Text(label, color = com.musicsheet.tv.ui.theme.Ink2, fontSize = 12.sp) }
                }
            }
            Text("间隔:", color = com.musicsheet.tv.ui.theme.Muted, fontSize = 13.sp)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(com.musicsheet.tv.ui.theme.SegBg)
                    .padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                listOf(0.0 to "0", 1.0 to "1", 2.0 to "2", 4.0 to "4").forEach { (beats, label) ->
                    val selected = abInterval == beats
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (selected) com.musicsheet.tv.ui.theme.Card else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable { onSetAbInterval(beats) }
                            .tvFocusable(4)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) { Text("${label}拍", color = if (selected) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Muted2, fontSize = 12.sp, fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium) }
                }
            }
            // 循环开关 + 清除 + 精确选区
            CtrlButton(text = if (abOn) "循环开" else "循环关", onClick = onToggleAb, highlighted = abOn)
            CtrlButton(text = "清除", onClick = onClearAb)
            CtrlButton(text = "精确", onClick = onToggleAbGridMarking, highlighted = abGridMarking)
        }
        // 小节网格(精确选区模式:浅色卡片,光标 accent 高亮)
        if (abGridMarking) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(com.musicsheet.tv.ui.theme.ScorePaperDim)
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    if (abMarkingB) "←→移光标 OK标B点:" else "←→移光标 OK标A点:",
                    color = if (abMarkingB) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Muted,
                    fontSize = 13.sp,
                    fontWeight = if (abMarkingB) androidx.compose.ui.text.font.FontWeight.SemiBold
                        else androidx.compose.ui.text.font.FontWeight.Normal,
                )
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                (0 until totalMeasures).forEach { mi ->
                    val isCursor = mi == abGridCursor
                    val isPendingA = abPendingA != null && mi == abPendingA
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(
                                when {
                                    isCursor -> com.musicsheet.tv.ui.theme.Accent
                                    isPendingA -> com.musicsheet.tv.ui.theme.AccentSoft
                                    else -> com.musicsheet.tv.ui.theme.SegBg
                                }
                            )
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            if (isPendingA && !isCursor) "A" else "${mi + 1}",
                            color = when {
                                isCursor -> Color.White
                                isPendingA -> com.musicsheet.tv.ui.theme.Accent
                                else -> com.musicsheet.tv.ui.theme.Ink2
                            },
                            fontSize = 12.sp,
                            fontWeight = if (isPendingA) androidx.compose.ui.text.font.FontWeight.Bold
                                else androidx.compose.ui.text.font.FontWeight.Normal,
                        )
                    }
                }
                }
            }
        }
        }
    }

    // 设置浮层(浅色卡片:谱面模式/标注/指法/宽度/键宽 分段控件)
    if (settingsOpen) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(com.musicsheet.tv.ui.theme.Card)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SegGroup("谱面", listOf(
                com.musicsheet.tv.render.ScoreMode.STAFF to "五线谱",
                com.musicsheet.tv.render.ScoreMode.BOTH to "双谱",
                // JIANPU 暂时隐藏(本期专注双谱,JianpuRenderer 代码保留)
            ), scoreMode, onSetScoreMode)
            SegGroup("标注", listOf(
                KeyLabels.NAME to "音名",
                KeyLabels.SOLFEGE to "唱名",
                KeyLabels.OCTAVE to "八度",
                KeyLabels.NONE to "关",
            ), keyLabels, onSetKeyLabels)
            SegGroup("指法", listOf(
                com.musicsheet.tv.ui.practice.coords.FingeringMode.FOLLOW to "原调",
                com.musicsheet.tv.ui.practice.coords.FingeringMode.CFIXED to "移调",
            ), fingering, onSetFingering)
            SegGroup("宽度", listOf(640 to "窄", 848 to "中", 1056 to "宽"), scoreWidthDp, onSetScoreWidth)
            SegGroup("键宽", listOf(24f to "小", 44f to "中", 60f to "大"), whiteW, onSetWhiteW)
            ToggleChip("节拍器", metroOn, onMetro)
        }
    }
}

@Composable
private fun ToggleChip(label: String, on: Boolean, onToggle: () -> Unit) {
    Text("$label:", color = com.musicsheet.tv.ui.theme.Muted, fontSize = 13.sp)
    Box(
        modifier = Modifier
            .height(26.dp)
            .defaultMinSize(minWidth = 48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (on) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.SegBg)
            .clickable(onClick = onToggle)
            .tvFocusable(13)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (on) "开" else "关", color = if (on) Color.White else com.musicsheet.tv.ui.theme.Muted2, fontSize = 12.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
    }
}

/** 分段控件组(SegBg 容器 + 选中白底 accent 字,对齐 .pr-seg) */
@Composable
private fun <T> SegGroup(label: String, options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Text("$label:", color = com.musicsheet.tv.ui.theme.Muted, fontSize = 13.sp)
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(com.musicsheet.tv.ui.theme.SegBg)
            .padding(2.dp),
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        options.forEach { (value, text) ->
            val sel = value == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (sel) com.musicsheet.tv.ui.theme.Card else androidx.compose.ui.graphics.Color.Transparent)
                    .clickable { onSelect(value) }
                    .tvFocusable(4)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            ) {
                Text(text, color = if (sel) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Muted2,
                    fontSize = 12.sp, fontWeight = if (sel) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium)
            }
        }
    }
}

/** AB 按钮(激活文字变色加粗 + 左圆点常亮,对齐 .pr-ab-btn) */
@Composable
private fun AbToggleButton(on: Boolean, panelOpen: Boolean, onClick: () -> Unit) {
    val active = on || panelOpen
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) com.musicsheet.tv.ui.theme.Card else androidx.compose.ui.graphics.Color.Transparent)
            .then(if (active) Modifier.border(1.dp, com.musicsheet.tv.ui.theme.AccentSoft, RoundedCornerShape(9.dp)) else Modifier)
            .clickable(onClick = onClick)
            .tvFocusable(9)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            // 左圆点(激活 accent 常亮,否则灰)
            Box(Modifier.size(6.dp).clip(CircleShape).background(if (on) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Line))
            Text("AB", color = if (active) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Muted2,
                fontSize = 12.sp, fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium)
        }
    }
}

/** 节拍器按钮(.dot 图标,脉冲时亮起,对齐 .pr-metro) */
@Composable
private fun MetroButton(on: Boolean, pulse: Boolean, onClick: () -> Unit) {
    val active = on || pulse
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) com.musicsheet.tv.ui.theme.AccentSoft else androidx.compose.ui.graphics.Color.Transparent)
            .then(if (active) Modifier.border(1.dp, com.musicsheet.tv.ui.theme.AccentSoft, RoundedCornerShape(9.dp)) else Modifier)
            .clickable(onClick = onClick)
            .tvFocusable(9)
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                Modifier.size(20.dp).clip(RoundedCornerShape(6.dp))
                    .background(if (active) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color.Transparent),
                contentAlignment = Alignment.Center,
            ) {
                Text("♩", color = if (active) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Muted2, fontSize = 16.sp)
            }
            Text("节拍", color = if (active) com.musicsheet.tv.ui.theme.Accent else com.musicsheet.tv.ui.theme.Muted2,
                fontSize = 12.sp, fontWeight = if (active) androidx.compose.ui.text.font.FontWeight.SemiBold else androidx.compose.ui.text.font.FontWeight.Medium)
        }
    }
}

/** 播放/暂停按钮:40×40 圆形深色 action(对齐 .pr-play),播放时光环 */
@Composable
private fun PlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onFocusChanged: (Boolean) -> Unit = {},
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.12f else 1f, tween(140), label = "playFocusScale")
    Box(
        modifier = Modifier
            .size(40.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .background(com.musicsheet.tv.ui.theme.ActionDark)
            .border(
                width = if (isPlaying) 4.dp else 1.dp,
                color = if (isPlaying) com.musicsheet.tv.ui.theme.AccentRing
                else com.musicsheet.tv.ui.theme.ActionDark,
                shape = CircleShape,
            )
            .then(
                if (focused) Modifier
                    // 与 tvFocusable / 播放头焦点统一样式:accent 蓝描边 + 白色内描边
                    .border(3.dp, com.musicsheet.tv.ui.theme.Accent, CircleShape)
                    .border(1.dp, Color.White, CircleShape)
                else Modifier
            )
            .drawBehind {
                if (focused) drawCircle(com.musicsheet.tv.ui.theme.Accent.copy(alpha = 0.32f), radius = size.minDimension * 0.7f)
            }
            .clickable(onClick = onClick)
            .onFocusChanged { focused = it.isFocused; onFocusChanged(it.isFocused) }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusable(),
        contentAlignment = Alignment.Center,
    ) {
        if (isPlaying) {
            // 暂停符号:两条竖线
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.size(width = 4.dp, height = 16.dp).background(Color.White))
                Box(Modifier.size(width = 4.dp, height = 16.dp).background(Color.White))
            }
        } else {
            Icon(Icons.Default.PlayArrow, contentDescription = "播放", tint = Color.White, modifier = Modifier.size(22.dp))
        }
    }
}
