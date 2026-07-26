package com.musicsheet.tv.data

import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.ScoreMeta
import com.musicsheet.tv.data.remote.ScoreApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// 曲谱仓库:门面层,封装 API 调用 + 内存缓存。

class ScoreRepository(private val api: ScoreApi) {
    private val metasLock = Mutex()
    private val scoreLock = Mutex()
    private var metasCache: List<ScoreMeta>? = null
    private val scoreCache = mutableMapOf<String, Score>()

    /** 列曲谱(带缓存)。forceRefresh 强制重新拉取。 */
    suspend fun listMetas(forceRefresh: Boolean = false): List<ScoreMeta> {
        metasLock.withLock {
            if (!forceRefresh && metasCache != null) return metasCache!!
            val result = api.listPieces()
            metasCache = result
            return result
        }
    }

    /** 读整曲(带缓存)。 */
    suspend fun getScore(id: String, forceRefresh: Boolean = false): Score {
        scoreLock.withLock {
            if (!forceRefresh && scoreCache[id] != null) return scoreCache[id]!!
            val score = api.getPiece(id)
            scoreCache[id] = score
            return score
        }
    }

    /** 使某曲谱缓存失效(返回练琴页后可能需要刷新) */
    fun invalidate(id: String) {
        scoreLock.let { scoreCache.remove(id) }
    }

    fun invalidateAll() {
        metasCache = null
        scoreCache.clear()
    }
}
