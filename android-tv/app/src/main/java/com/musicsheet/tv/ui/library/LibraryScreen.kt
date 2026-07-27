package com.musicsheet.tv.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import com.musicsheet.tv.ui.theme.Accent

// 曲谱库页 —— 移植自 Web library.ts
// 用普通 material3 + Box/clickable(避 tv-material alpha Surface API)

@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenScore: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF0F1115))) {
        Column(modifier = Modifier.fillMaxSize().padding(top = 32.dp)) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 48.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("曲谱库", color = Color.White, fontSize = 36.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.size(12.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Accent.copy(alpha = 0.2f))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Text("${state.metas.size}", color = Accent, fontSize = 18.sp)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text("选一首进入练琴 · 卡片上的缩略图是该曲前两小节",
                        color = Color.Gray, fontSize = 16.sp)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SearchBox(query = state.searchQuery, onQueryChange = viewModel::setSearchQuery)
                    SortSegmented(mode = state.sortMode, onModeChange = viewModel::setSortMode)
                    // 服务器地址配置按钮
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (state.serverConfigOpen) Accent else Color(0xFF22262F))
                            .clickable { viewModel.toggleServerConfig() }
                            .focusable()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) { Text("服务器", color = if (state.serverConfigOpen) Color.White else Color.Gray, fontSize = 15.sp) }
                }
            }

            // 服务器地址配置浮层
            if (state.serverConfigOpen) {
                ServerConfigPanel(
                    currentUrl = state.baseUrl,
                    onSave = { viewModel.setBaseUrl(it) },
                    onClose = { viewModel.toggleServerConfig() },
                )
            }

            Spacer(Modifier.height(24.dp))

            val list = state.filteredSorted
            when {
                state.loading -> LoadingView()
                state.error != null -> ErrorView(state.error!!) { viewModel.refresh() }
                list.isEmpty() && state.searchQuery.isBlank() -> EmptyView()
                list.isEmpty() -> NoMatchView(state.searchQuery)
                else -> {
                    val firstCardFocus = remember { FocusRequester() }
                    LaunchedEffect(list.size) {
                        if (list.isNotEmpty()) runCatching { firstCardFocus.requestFocus() }
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 300.dp),
                        contentPadding = PaddingValues(horizontal = 48.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        gridItems(list, key = { it.id }) { meta ->
                            var focused by remember { mutableStateOf(false) }
                            ScoreCard(
                                meta = meta,
                                score = state.scores[meta.id],
                                isFocused = focused,
                                onClick = { onOpenScore(meta.id) },
                                modifier = Modifier
                                    .onFocusChanged { focused = it.hasFocus }
                                    .then(if (meta.id == list.first().id) Modifier.focusRequester(firstCardFocus) else Modifier),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchBox(query: String, onQueryChange: (String) -> Unit) {
    var text by remember(query) { mutableStateOf(query) }
    // ★ Android TV:搜索框默认不进入输入态(避免进入页面时自动拉起软键盘)。
    //   遥控器聚焦到搜索框后,按确认键(DPad center)才打开输入模式;失焦自动退出输入模式。
    var editing by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .width(240.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(if (editing) Color(0xFF2D3139) else Color(0xFF22262F))
            .border(1.dp, if (editing) Accent else Color(0xFF2D3139), RoundedCornerShape(20.dp))
            .onFocusChanged { if (!it.hasFocus) editing = false }
            // ★ focusable + clickable:TV 上聚焦后按确认(DPad center)触发 onClick → 进入输入模式。
            //   避免进入页面时焦点落到 TextField 自动拉起软键盘。
            .focusable()
            .clickable { editing = true },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.Search, contentDescription = "搜索", tint = if (editing) Accent else Color.Gray)
            Spacer(Modifier.size(8.dp))
            // 非编辑态显示当前查询文本(纯展示);编辑态才放可输入的 BasicTextField
            if (editing) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it; onQueryChange(it) },
                    textStyle = TextStyle(color = Color.White, fontSize = 16.sp),
                    singleLine = true,
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { }),
                )
            } else {
                Text(
                    if (text.isNotEmpty()) text else "搜索...",
                    color = if (text.isNotEmpty()) Color.White else Color.Gray,
                    fontSize = 16.sp,
                )
            }
        }
    }
}

@Composable
private fun SortSegmented(mode: SortMode, onModeChange: (SortMode) -> Unit) {
    val items = listOf(SortMode.RECENT to "最近", SortMode.TITLE to "标题", SortMode.BARS to "小节")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEach { (m, label) ->
            val selected = mode == m
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (selected) Accent else Color(0xFF22262F))
                    .clickable { onModeChange(m) }
                    .focusable()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(label, color = if (selected) Color.White else Color.Gray, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun LoadingView() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("加载中…", color = Color.White, fontSize = 24.sp)
    }
}

@Composable
private fun EmptyView() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("曲谱库还是空的", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text("请在 Web 版添加曲谱后再打开", color = Color.Gray, fontSize = 18.sp)
        }
    }
}

@Composable
private fun NoMatchView(q: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("没有匹配「$q」的曲谱", color = Color.Gray, fontSize = 22.sp)
    }
}

@Composable
private fun ErrorView(msg: String, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("无法加载曲谱库", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(msg, color = Color.Gray, fontSize = 16.sp)
            Spacer(Modifier.height(16.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Accent)
                    .clickable(onClick = onRetry)
                    .focusable()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text("重试", color = Color.White)
            }
        }
    }
}

/** 服务器地址配置浮层(输入框 + 保存/取消) */
@Composable
private fun ServerConfigPanel(
    currentUrl: String,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember(currentUrl) { mutableStateOf(currentUrl) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF1A1D24))
            .padding(horizontal = 48.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("服务器:", color = Color.Gray, fontSize = 15.sp)
        Box(
            modifier = Modifier
                .width(360.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF22262F))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                singleLine = true,
                cursorBrush = SolidColor(Accent),
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Accent)
                .clickable { onSave(text); onClose() }
                .focusable()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text("保存", color = Color.White, fontSize = 15.sp) }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF22262F))
                .clickable(onClick = onClose)
                .focusable()
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text("取消", color = Color.Gray, fontSize = 15.sp) }
    }
}
