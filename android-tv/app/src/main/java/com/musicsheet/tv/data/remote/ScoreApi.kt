package com.musicsheet.tv.data.remote

import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.ScoreMeta
import com.musicsheet.tv.core.serialize.deserializeScore
import com.musicsheet.tv.core.serialize.deserializeMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder

// HTTP 客户端:对接 Web 版 Node 服务器的 /api 端点。
// TV 版只读:GET /pieces(列表)、GET /pieces/:id(整曲)。

private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

class ScoreApi(
    private val client: OkHttpClient = OkHttpClient(),
    private val baseUrlProvider: () -> String,
) {
    private val baseUrl: String get() = baseUrlProvider().trimEnd('/')

    /** 列所有曲谱 meta(按 updatedAt 降序) */
    suspend fun listPieces(): List<ScoreMeta> = withContext(Dispatchers.IO) {
        val text = request("GET", "/pieces")
        // 返回 { pieces: ScoreMeta[] }
        val obj = JSON.parseToJsonElement(text).jsonObject
        val arr = obj["pieces"]?.jsonArray ?: error("响应缺少 pieces 字段")
        arr.map { deserializeMeta(it.toString()) }
    }

    /** 读整曲 Score(manifest + 全部小节) */
    suspend fun getPiece(id: String): Score = withContext(Dispatchers.IO) {
        val text = request("GET", "/pieces/${enc(id)}")
        // 服务端 /pieces/:id 直接返回 Score(不是 .mscore 打包格式)
        // Score = { meta, measures }
        parseScoreFromApi(text)
    }

    private fun parseScoreFromApi(text: String): Score {
        val obj = JSON.parseToJsonElement(text).jsonObject
        val meta = deserializeMeta(obj["meta"].toString())
        val measuresArr = obj["measures"]?.jsonArray ?: error("响应缺少 measures")
        // 复用 deserialize 的 measure 解析逻辑:构造 .mscore 格式文本反序列化
        val mscoreJson = buildString {
            append("""{"format":"musicsheet-score","version":1,"exportedAt":0,"score":""")
            append(obj.toString())
            append("}")
        }
        return deserializeScore(mscoreJson)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun request(method: String, path: String): String {
        val url = "$baseUrl/api$path"
        android.util.Log.i("ScoreApi", "request $method $url")
        val req = Request.Builder().url(url).method(method, null).build()
        try {
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string() ?: ""
                android.util.Log.i("ScoreApi", "response code=${resp.code} len=${body.length}")
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        JSON.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.content
                    }.getOrNull() ?: "请求失败(${resp.code})"
                    throw ScoreApiException(msg, resp.code)
                }
                return body
            }
        } catch (e: Exception) {
            android.util.Log.e("ScoreApi", "request failed: ${e.javaClass.simpleName}: ${e.message}")
            throw e
        }
    }
}

class ScoreApiException(message: String, val code: Int = 0) : Exception(message)
