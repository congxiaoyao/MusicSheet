package com.musicsheet.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.musicsheet.tv.ui.practice.PracticeViewModel

// RemoteControl —— adb 广播操作口子(调试用)。
// 用法:
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action play
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action mode --es val both
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action seek --ei measure 5
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action metro
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action hand --es val right
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action open           # 进第一首
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action open --es id <scoreId>
//   adb shell am broadcast -a com.musicsheet.tv.CMD --es action back           # 返回曲库

/** 全局导航 + VM 引用(由 AppRoot / Practice 设置,供广播接收器操作) */
object RemoteControl {
    @Volatile var vm: PracticeViewModel? = null
    /** 打开某曲进入练琴页(scoreId 为空则打开第一首);由 AppRoot 注入。 */
    @Volatile var openScore: ((String?) -> Unit)? = null
    /** 返回曲库页;由 AppRoot 注入。 */
    @Volatile var goBack: (() -> Unit)? = null
    /** open 无 id 时置位,交给 LibraryScreen 用首曲 id 打开。 */
    @Volatile var pendingOpenFirst: Boolean = false
}

/** 广播接收器:解析 action 分发到 ViewModel */
class RemoteControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra("action") ?: return
        // 导航类命令(open/back)不依赖 practice VM,单独处理。
        when (action) {
            "open" -> {
                val id = intent.getStringExtra("id")
                RemoteControl.openScore?.invoke(id)
                    ?: Log.i("RemoteControl", "openScore 未就绪,忽略 open")
                return
            }
            "back" -> {
                RemoteControl.goBack?.invoke()
                    ?: Log.i("RemoteControl", "goBack 未就绪,忽略 back")
                return
            }
        }
        val vm = RemoteControl.vm ?: run {
            Log.i("RemoteControl", "vm 未就绪(不在练琴页),忽略 action=$action")
            return
        }
        Log.i("RemoteControl", "action=$action")
        when (action) {
            "play" -> vm.togglePlay()
            "pause" -> vm.togglePlay()
            "mode" -> {
                val mode = intent.getStringExtra("val") ?: "both"
                val scoreMode = when (mode.lowercase()) {
                    "staff", "五线谱" -> com.musicsheet.tv.render.ScoreMode.STAFF
                    "both", "双谱" -> com.musicsheet.tv.render.ScoreMode.BOTH
                    "jianpu", "简谱" -> com.musicsheet.tv.render.ScoreMode.JIANPU
                    else -> com.musicsheet.tv.render.ScoreMode.BOTH
                }
                vm.setScoreMode(scoreMode)
            }
            "metro" -> vm.toggleMetro()
            "seek" -> {
                val measure = intent.getIntExtra("measure", 0)
                // 用 seek 模式跳转
                vm.toggleSeekMode()
                vm.moveCursor(measure)
                vm.confirmSeek()
                vm.toggleSeekMode()
            }
            "hand" -> {
                val hand = intent.getStringExtra("val") ?: "both"
                val hf = when (hand.lowercase()) {
                    "right", "r", "右手" -> com.musicsheet.tv.ui.practice.widgets.HandFilter.RIGHT
                    "left", "l", "左手" -> com.musicsheet.tv.ui.practice.widgets.HandFilter.LEFT
                    else -> com.musicsheet.tv.ui.practice.widgets.HandFilter.BOTH
                }
                vm.setHandFilter(hf)
            }
        }
    }
}
