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
            // ── 本轮新增命令(供阶段一~三改动的模拟器校验用) ──
            // adb shell am broadcast -a com.musicsheet.tv.CMD --es action labels --es val name|solfege|octave|none
            "labels" -> {
                val v = intent.getStringExtra("val") ?: "name"
                val l = when (v.lowercase()) {
                    "name", "音名" -> com.musicsheet.tv.ui.practice.widgets.KeyLabels.NAME
                    "solfege", "唱名" -> com.musicsheet.tv.ui.practice.widgets.KeyLabels.SOLFEGE
                    "octave", "八度" -> com.musicsheet.tv.ui.practice.widgets.KeyLabels.OCTAVE
                    else -> com.musicsheet.tv.ui.practice.widgets.KeyLabels.NONE
                }
                vm.setKeyLabels(l)
            }
            // --es action fingering --es val cfixed|follow
            "fingering" -> {
                val v = intent.getStringExtra("val") ?: "follow"
                vm.setFingering(
                    if (v.lowercase().startsWith("c")) com.musicsheet.tv.ui.practice.coords.FingeringMode.CFIXED
                    else com.musicsheet.tv.ui.practice.coords.FingeringMode.FOLLOW
                )
            }
            // --es action width --ei val 640|848|1056
            "width" -> vm.setScoreWidth(intent.getIntExtra("val", 900))
            // --es action keyw --ei val 24|44|60
            "keyw" -> vm.setWhiteW(intent.getIntExtra("val", 44).toFloat())
            // --es action bpm --ei val 60..200
            "bpm" -> vm.setBaseBpm(intent.getIntExtra("val", 100))
            // --es action speed --ei val 40..160(百分比,即 0.4~1.6)
            "speed" -> vm.setSpeed(intent.getIntExtra("val", 100) / 100f)
            // --es action ab(开关 AB 循环)
            "ab" -> vm.toggleAb()
            // --es action abinterval --ei val 0|1|2|4
            "abinterval" -> vm.setAbInterval(intent.getIntExtra("val", 0).toDouble())
            // AB 播放头选区调试口:进入选区 / OK 标 A(或 B) / 取消
            "absel" -> vm.enterAbSelect()
            "abok" -> vm.confirmAbSelect()
            "abcancel" -> vm.cancelAbSelect()
            // --es action settings(开关设置浮层,用于截图校验设置面板)
            "settings" -> vm.toggleSettings()
            "abpanel" -> vm.toggleAbPanel()
            // 跟弹调试口:开关跟弹 / 开关伴奏 / 模拟按一个琴键(约 100ms 后松开)
            "follow" -> vm.toggleFollow()
            "backing" -> vm.toggleBacking()
            "note" -> vm.simulateNote(intent.getIntExtra("val", 60))
        }
    }
}
