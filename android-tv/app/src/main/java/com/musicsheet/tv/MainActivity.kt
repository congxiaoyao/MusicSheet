package com.musicsheet.tv

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme as M3MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import com.musicsheet.tv.ui.library.LibraryScreen
import com.musicsheet.tv.ui.library.LibraryViewModel
import com.musicsheet.tv.ui.practice.PracticeScreen
import com.musicsheet.tv.ui.practice.PracticeViewModel
import com.musicsheet.tv.ui.theme.MusicSheetTVTheme

class MainActivity : ComponentActivity() {
    private val remoteReceiver = RemoteControlReceiver()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 练琴/看谱时保持屏幕常亮,避免系统屏保(小米电视自带屏保是单独的 app)闲时切走。
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        // 注册广播接收器(adb 操作口子)
        val filter = IntentFilter("com.musicsheet.tv.CMD")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(remoteReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(remoteReceiver, filter)
        }
        setContent {
            MusicSheetTVTheme {
                AppRoot(modifier = Modifier.fillMaxSize())
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(remoteReceiver)
    }
}

sealed class Screen {
    data object Library : Screen()
    data class Practice(val scoreId: String) : Screen()
}

@Composable
fun AppRoot(modifier: Modifier = Modifier) {
    var currentScreen by remember { mutableStateOf<Screen>(Screen.Library) }

    // 广播导航口子:open(进某曲/第一首) / back(回曲库)。id 为空则由 Library 决定第一首。
    androidx.compose.runtime.DisposableEffect(Unit) {
        RemoteControl.openScore = { id ->
            if (id != null) currentScreen = Screen.Practice(id)
            else RemoteControl.pendingOpenFirst = true  // 交给 LibraryScreen 用首曲 id 打开
        }
        RemoteControl.goBack = { currentScreen = Screen.Library }
        onDispose { RemoteControl.openScore = null; RemoteControl.goBack = null }
    }

    AnimatedContent(
        targetState = currentScreen,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "screen",
    ) { screen ->
        when (screen) {
            Screen.Library -> {
                val vm: LibraryViewModel = viewModel()
                val libState by vm.state.collectAsState()
                // 广播 open(无 id)时用曲库首曲打开(等 metas 到位后触发)
                androidx.compose.runtime.LaunchedEffect(RemoteControl.pendingOpenFirst, libState.metas) {
                    if (RemoteControl.pendingOpenFirst && libState.metas.isNotEmpty()) {
                        RemoteControl.pendingOpenFirst = false
                        libState.metas.firstOrNull()?.id?.let { currentScreen = Screen.Practice(it) }
                    }
                }
                LibraryScreen(
                    viewModel = vm,
                    onOpenScore = { id -> currentScreen = Screen.Practice(id) },
                    modifier = modifier,
                )
            }
            is Screen.Practice -> {
                val vm: PracticeViewModel = viewModel(key = "practice_${screen.scoreId}")
                // 设置全局 VM 引用供广播接收器使用。切曲时 AnimatedContent 可能短暂同时保留新旧 Practice，
                // 旧页面 dispose 不能无条件清空新页面刚写入的 vm，否则后续 play/settings 广播会误判“不在练琴页”。
                androidx.compose.runtime.DisposableEffect(vm) {
                    RemoteControl.vm = vm
                    onDispose { if (RemoteControl.vm === vm) RemoteControl.vm = null }
                }
                PracticeScreen(
                    viewModel = vm,
                    scoreId = screen.scoreId,
                    onBack = { currentScreen = Screen.Library },
                    modifier = modifier,
                )
            }
        }
    }
}
