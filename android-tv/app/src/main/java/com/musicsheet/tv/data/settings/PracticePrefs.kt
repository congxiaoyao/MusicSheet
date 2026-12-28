package com.musicsheet.tv.data.settings

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

// 练琴偏好持久化(DataStore,替代 Web localStorage)
// 全局:baseBpm/metroOn/scoreMode;每曲:bpm by scoreId

private val Context.practicePrefs by preferencesDataStore(name = "practice_prefs")

object PracticePrefs {
    private val KEY_BASE_BPM = intPreferencesKey("base_bpm")
    private val KEY_METRO_ON = booleanPreferencesKey("metro_on")
    private val KEY_SCORE_MODE = stringPreferencesKey("score_mode")
    private val KEY_HAND_FILTER = stringPreferencesKey("hand_filter")
    private val KEY_WHITE_W = floatPreferencesKey("white_w")
    // 【P1-4】补齐 Web localStorage practiceSettings 的全部字段(labels/fingering/scoreWidth)。
    //   旧实现 setKeyLabels/setFingering/setScoreWidth/setWhiteW 只改内存,退出重进设置全丢。
    private val KEY_KEY_LABELS = stringPreferencesKey("key_labels")
    private val KEY_FINGERING = stringPreferencesKey("fingering")
    private val KEY_SCORE_WIDTH = intPreferencesKey("score_width")
    private val KEY_FOLLOW_BACKING = booleanPreferencesKey("follow_backing")

    data class GlobalPrefs(
        val baseBpm: Int = 100,
        val metroOn: Boolean = false,
        val scoreMode: String = "STAFF",
        val handFilter: String = "BOTH",
        val whiteW: Float = 44f,
        val keyLabels: String = "NAME",
        val fingering: String = "FOLLOW",
        val scoreWidth: Int = 900,
        val followBacking: Boolean = false,
    )

    fun globalFlow(context: Context): Flow<GlobalPrefs> =
        context.practicePrefs.data.map { p ->
            GlobalPrefs(
                baseBpm = p[KEY_BASE_BPM] ?: 100,
                metroOn = p[KEY_METRO_ON] ?: false,
                scoreMode = p[KEY_SCORE_MODE] ?: "STAFF",
                handFilter = p[KEY_HAND_FILTER] ?: "BOTH",
                whiteW = p[KEY_WHITE_W] ?: 44f,
                keyLabels = p[KEY_KEY_LABELS] ?: "NAME",
                fingering = p[KEY_FINGERING] ?: "FOLLOW",
                scoreWidth = p[KEY_SCORE_WIDTH] ?: 900,
                followBacking = p[KEY_FOLLOW_BACKING] ?: false,
            )
        }

    suspend fun saveBaseBpm(context: Context, bpm: Int) {
        context.practicePrefs.edit { it[KEY_BASE_BPM] = bpm }
    }

    suspend fun saveMetro(context: Context, on: Boolean) {
        context.practicePrefs.edit { it[KEY_METRO_ON] = on }
    }

    suspend fun saveScoreMode(context: Context, mode: String) {
        context.practicePrefs.edit { it[KEY_SCORE_MODE] = mode }
    }

    suspend fun saveHandFilter(context: Context, hf: String) {
        context.practicePrefs.edit { it[KEY_HAND_FILTER] = hf }
    }
    // 【P1-4】新增:键宽/标注/指法/谱面宽度 持久化(补齐 Web practiceSettings 全字段)
    suspend fun saveWhiteW(context: Context, w: Float) {
        context.practicePrefs.edit { it[KEY_WHITE_W] = w }
    }
    suspend fun saveKeyLabels(context: Context, labels: String) {
        context.practicePrefs.edit { it[KEY_KEY_LABELS] = labels }
    }
    suspend fun saveFingering(context: Context, f: String) {
        context.practicePrefs.edit { it[KEY_FINGERING] = f }
    }
    suspend fun saveScoreWidth(context: Context, w: Int) {
        context.practicePrefs.edit { it[KEY_SCORE_WIDTH] = w }
    }

    /** 跟弹的单手伴奏开关(持久化,记住上次选择) */
    suspend fun saveFollowBacking(context: Context, on: Boolean) {
        context.practicePrefs.edit { it[KEY_FOLLOW_BACKING] = on }
    }

    // 每曲 BPM(对齐 Web musicsheet:practice:bpm:{scoreId})
    private fun bpmKey(scoreId: String) = intPreferencesKey("bpm_$scoreId")

    fun bpmFlow(context: Context, scoreId: String): Flow<Int> =
        context.practicePrefs.data.map { it[bpmKey(scoreId)] ?: 100 }

    suspend fun saveBpm(context: Context, scoreId: String, bpm: Int) {
        context.practicePrefs.edit { it[bpmKey(scoreId)] = bpm }
    }

    // 每曲 AB 状态(对齐 Web musicsheet:practice:ab:{scoreId})
    // 序列化为 "on|start|end|interval" 格式
    private fun abKey(scoreId: String) = stringPreferencesKey("ab_$scoreId")

    fun abFlow(context: Context, scoreId: String): Flow<String?> =
        context.practicePrefs.data.map { it[abKey(scoreId)] }

    suspend fun saveAbState(context: Context, scoreId: String, state: com.musicsheet.tv.ui.practice.AbState) {
        val sel = state.selection
        val str = if (sel != null) {
            "${state.on}|${sel.startMeasure}|${sel.endMeasure}|${state.intervalBeats}"
        } else "${state.on}||||${state.intervalBeats}"
        context.practicePrefs.edit { it[abKey(scoreId)] = str }
    }

    fun parseAbState(str: String?): com.musicsheet.tv.ui.practice.AbState {
        if (str.isNullOrBlank()) return com.musicsheet.tv.ui.practice.AbState()
        val parts = str.split("|")
        val on = parts.getOrNull(0)?.toBooleanStrictOrNull() ?: false
        val start = parts.getOrNull(1)?.toIntOrNull()
        val end = parts.getOrNull(2)?.toIntOrNull()
        val interval = parts.getOrNull(3)?.toDoubleOrNull() ?: parts.getOrNull(4)?.toDoubleOrNull() ?: 0.0
        val sel = if (start != null && end != null) com.musicsheet.tv.ui.practice.AbSelection(start, end) else null
        return com.musicsheet.tv.ui.practice.AbState(on, sel, interval)
    }
}
