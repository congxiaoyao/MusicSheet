package com.musicsheet.tv.ui.library

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.ScoreMeta
import com.musicsheet.tv.data.ScoreRepository
import com.musicsheet.tv.data.remote.ScoreApi
import com.musicsheet.tv.data.settings.ServerConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

// 曲谱库页状态
enum class SortMode { RECENT, TITLE, BARS }
enum class ViewMode2 { GRID, LIST }

data class LibraryUiState(
    val loading: Boolean = false,
    val metas: List<ScoreMeta> = emptyList(),
    val scores: Map<String, Score> = emptyMap(),   // 缩略图懒加载的整曲
    val error: String? = null,
    val searchQuery: String = "",
    val sortMode: SortMode = SortMode.RECENT,
    val viewMode: ViewMode2 = ViewMode2.GRID,
    val baseUrl: String = "",
    val serverConfigOpen: Boolean = false,  // 服务器地址配置浮层
) {
    /** 过滤 + 排序后的列表 */
    val filteredSorted: List<ScoreMeta>
        get() {
            var list = metas
            if (searchQuery.isNotBlank()) {
                val q = searchQuery.lowercase()
                list = list.filter { it.title.lowercase().contains(q) }
            }
            list = when (sortMode) {
                SortMode.RECENT -> list.sortedByDescending { it.updatedAt }
                SortMode.TITLE -> list.sortedWith(compareBy({ it.title }, { it.updatedAt }))
                SortMode.BARS -> list.sortedByDescending { it.totalMeasures }
            }
            return list
        }
}

class LibraryViewModel(app: Application) : AndroidViewModel(app) {

    private var api: ScoreApi = ScoreApi(OkHttpClient()) { ServerConfig.DEFAULT_BASE_URL }
    private var repo: ScoreRepository = ScoreRepository(api)

    private val _state = MutableStateFlow(LibraryUiState(loading = true))
    val state: StateFlow<LibraryUiState> = _state.asStateFlow()

    /** 曲库首曲 id(供广播 open 无 id 时用);列表为空返回 null。 */
    fun firstScoreId(): String? = _state.value.metas.firstOrNull()?.id

    init {
        // 从 DataStore 读保存的服务器地址,重建 api 后刷新
        viewModelScope.launch {
            val savedUrl = runCatching { ServerConfig.baseUrlFlow(app).first() }.getOrDefault(ServerConfig.DEFAULT_BASE_URL)
            Log.i(TAG, "init savedBaseUrl=$savedUrl")
            api = ScoreApi(OkHttpClient()) { savedUrl }
            repo = ScoreRepository(api)
            _state.value = _state.value.copy(baseUrl = savedUrl)
            refresh()
        }
    }

    /** 设置服务器地址(保存到 DataStore + 重建 api + 刷新) */
    fun setBaseUrl(url: String) {
        viewModelScope.launch {
            val trimmed = url.trim().ifBlank { ServerConfig.DEFAULT_BASE_URL }
            ServerConfig.setBaseUrl(getApplication(), trimmed)
            api = ScoreApi(OkHttpClient()) { trimmed }
            repo = ScoreRepository(api)
            _state.value = _state.value.copy(baseUrl = trimmed)
            Log.i(TAG, "setBaseUrl=$trimmed")
            refresh()
        }
    }

    fun refresh() {
        Log.i(TAG, "refresh() start")
        viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, error = null)
            try {
                val metas = repo.listMetas(forceRefresh = true)
                Log.i(TAG, "refresh() success metas=${metas.size}")
                _state.value = _state.value.copy(loading = false, metas = metas)
                // 懒加载缩略图(前两小节需要整曲数据)
                loadThumbnails(metas)
            } catch (e: Exception) {
                Log.e(TAG, "refresh() failed", e)
                _state.value = _state.value.copy(loading = false, error = e.message ?: "加载失败")
            }
        }
    }

    private fun loadThumbnails(metas: List<ScoreMeta>) {
        viewModelScope.launch {
            for (m in metas) {
                if (_state.value.scores.containsKey(m.id)) continue
                try {
                    val score = repo.getScore(m.id)
                    _state.value = _state.value.copy(
                        scores = _state.value.scores + (m.id to score)
                    )
                } catch (_: Exception) { /* 单个失败不影响整体 */ }
            }
        }
    }

    fun setSearchQuery(q: String) { _state.value = _state.value.copy(searchQuery = q) }
    fun setSortMode(m: SortMode) { _state.value = _state.value.copy(sortMode = m) }
    fun setViewMode(v: ViewMode2) { _state.value = _state.value.copy(viewMode = v) }
    fun toggleServerConfig() { _state.value = _state.value.copy(serverConfigOpen = !_state.value.serverConfigOpen) }

    companion object {
        private const val TAG = "LibraryVM"
        val Factory = ViewModelProvider.AndroidViewModelFactory.Companion
    }
}
