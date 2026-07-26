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

/** 全局 VM 引用(由 AppRoot 在进入 Practice 时设置,离开时清空) */
object RemoteControl {
    @Volatile var vm: PracticeViewModel? = null
}

/** 广播接收器:解析 action 分发到 ViewModel */
class RemoteControlReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.getStringExtra("action") ?: return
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
