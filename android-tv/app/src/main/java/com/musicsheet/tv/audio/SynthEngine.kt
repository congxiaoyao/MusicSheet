package com.musicsheet.tv.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.util.Log
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

// 合成音频引擎 —— 移植自 Web player.ts scheduleNote
// 三角波(基波)+ 正弦波(二次谐波,增益 0.18),ADSR 包络。
// 用 AudioTrack 实时生成 PCM(短时缓冲混音)。
//
// 设计:每次 renderIntervalMs 渲染一段 PCM(覆盖 N ms),把这段内所有"正在响"的音
// 按时间叠加进去。noteOn 把音加入待播队列(按音频时间点触发)。

data class PendingNote(
    val midi: Int,
    val startTimeSec: Double,   // 相对当前音频时钟的触发时间
    val durSec: Double,
)

class SynthEngine {
    companion object {
        private const val TAG = "SynthEngine"
        private const val SAMPLE_RATE = 44100
        // 每次渲染的块大小(样本数)。~5.8ms 一块,够低延迟。
        private const val BLOCK_SAMPLES = 256
    }

    private val lifecycleLock = Any()
    private var track: AudioTrack? = null
    @Volatile private var running = false
    /** 会话代次:每次 start/stop 递增;旧 renderLoop 发现代次不匹配立即退出,避免与新会话并存。 */
    @Volatile private var sessionGen = 0L
    private var renderThread: Thread? = null

    // 待播音符队列(按 startTimeSec 排序的活跃音)
    private val pending = mutableListOf<PendingNote>()
    // 正在响的音(已开始,未结束):midi, startSample, durSamples, 当前样本位置
    private val active = mutableListOf<ActiveTone>()

    private data class ActiveTone(
        val midi: Int, val freq: Double, val startSample: Long,
        val totalSamples: Int, val durSamples: Int,
    )

    @Volatile private var playbackStartTimeNs: Long = 0L  // 渲染时钟起点(系统墙钟)
    /** AudioTrack 播放时间戳缓存(用于把可视化时钟对齐到"人耳实际听到"的音频位置)。 */
    @Volatile private var tsGen: Long = 0L
    @Volatile private var tsFramePosition: Long = -1L
    @Volatile private var tsNanoTime: Long = 0L

    /** 启动音频输出 */
    fun start() {
        synchronized(lifecycleLock) {
            if (running) return
            // 兜底:若上一轮渲染线程还没退干净,先等它退出再建新会话(避免旧线程写已释放 track)。
            val oldThread = renderThread
            if (oldThread != null && oldThread !== Thread.currentThread()) {
                try { oldThread.join(500) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            renderThread = null
            val oldTrack = track
            track = null
            if (oldTrack != null) {
                try { oldTrack.stop() } catch (_: Throwable) {}
                try { oldTrack.release() } catch (_: Throwable) {}
            }
            playbackStartTimeNs = System.nanoTime()
            tsGen = 0L
            tsFramePosition = -1L
            tsNanoTime = 0L
            synchronized(pending) { pending.clear(); active.clear() }
            val newTrack = createTrack()
            track = newTrack
            val gen = ++sessionGen
            running = true
            val t = Thread({ renderLoop(gen, newTrack) }, "SynthRender")
            t.isDaemon = true
            renderThread = t
            t.start()
            Log.i(TAG, "SynthEngine started, sampleRate=$SAMPLE_RATE track=${newTrack != null}")
        }
    }

    /** 创建并启动 AudioTrack。无 audio sink/初始化失败时返回 null(时钟仍走墙钟,静音运行)。 */
    private fun createTrack(): AudioTrack? {
        return try {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(BLOCK_SAMPLES * 4)
            val t = AudioTrack(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
                AudioFormat.Builder()
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build(),
                minBuf, AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE
            )
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                Log.w(TAG, "AudioTrack not initialized, state=${t.state}")
                try { t.release() } catch (_: Throwable) {}
                return null
            }
            try {
                t.play()
            } catch (e: Exception) {
                try { t.release() } catch (_: Throwable) {}
                Log.w(TAG, "AudioTrack.play failed: ${e.message}")
                return null
            }
            t
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack init failed, running clock-only: ${e.message}")
            null
        }
    }

    /** 停止 */
    fun stop() {
        val t: Thread?
        val oldTrack: AudioTrack?
        synchronized(lifecycleLock) {
            running = false
            sessionGen++  // 让旧 renderLoop 立即失效
            t = renderThread
            renderThread = null
            oldTrack = track
            track = null
        }
        // 先等渲染线程退出,再 stop/release AudioTrack —— 修复主线程释放 track
        // 与后台 write 竞态导致的 IllegalStateException("Unable to retrieve AudioTrack pointer for write()") 崩溃。
        if (t != null && t !== Thread.currentThread()) {
            try { t.join(500) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        if (oldTrack != null) {
            try { oldTrack.stop() } catch (_: Throwable) {}
            try { oldTrack.release() } catch (_: Throwable) {}
        }
        tsGen = 0L
        tsFramePosition = -1L
        tsNanoTime = 0L
        synchronized(pending) { pending.clear(); active.clear() }
        Log.i(TAG, "SynthEngine stopped")
    }

    /**
     * 渲染时钟(秒):自本次 start() 起的墙钟时间,同时对应渲染样本位置。
     * 用于音频调度(决定某个音渲染进 PCM 的时间点),不代表扬声器已播到这里。
     */
    fun renderTimeSec(): Double {
        return (System.nanoTime() - playbackStartTimeNs) / 1_000_000_000.0
    }

    /**
     * 可听时钟(秒):估算"此刻正在从扬声器出来"的音频对应渲染时间轴的位置。
     * 用 AudioTrack 播放时间戳(帧位置+呈现时间)外推;不支持时退回播放头位置。
     * 用途:UI 播放头 / beat 推进 —— 墙钟会比实际出声早一个 AudioTrack/HAL 延迟
     * (MiTV 实测缓冲约 144ms),直接用墙钟会让指示器、方块明显跑在声音前面。
     * 音乐调度仍用 [renderTimeSec];无 AudioTrack(静音时钟模式)时返回墙钟。
     */
    fun audibleTimeSec(): Double {
        val wallSec = renderTimeSec()
        val t = track ?: return wallSec
        val nowNs = System.nanoTime()
        val gen = sessionGen
        if (tsGen == gen && tsNanoTime > 0L) {
            val frames = tsFramePosition +
                (nowNs - tsNanoTime) * SAMPLE_RATE / 1_000_000_000.0
            val maxFrames = wallSec * SAMPLE_RATE
            return frames.coerceIn(0.0, maxFrames) / SAMPLE_RATE
        }
        val head = try {
            t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        } catch (_: Throwable) { 0L }
        if (head > 0L) return head.toDouble() / SAMPLE_RATE
        // 刚 start 尚未有任何播放进度:返回 0,UI 会停在起始拍直到声音真正开始。
        // 若设备长期既无 timestamp 也无 playbackHead(>1s),则退回墙钟并扣掉缓冲延迟兜底。
        if (wallSec > 1.0) {
            val bufferSec = try {
                t.bufferSizeInFrames.toDouble() / SAMPLE_RATE
            } catch (_: Throwable) { 0.15 }
            return (wallSec - bufferSec.coerceIn(0.05, 0.3)).coerceAtLeast(0.0)
        }
        return 0.0
    }

    /** @deprecated 保留旧调用兼容;渲染调度请用 renderTimeSec(),UI 请用 audibleTimeSec()。 */
    fun currentTimeSec(): Double = renderTimeSec()

    /** 加入一个待播音符(相对当前音频时钟的触发时间) */
    fun noteOn(midi: Int, startSec: Double, durSec: Double) {
        val note = PendingNote(midi, startSec, durSec)
        synchronized(pending) {
            pending.add(note)
            // 按 startTime 排序
            pending.sortBy { it.startTimeSec }
        }
    }

    /** 立即停止所有声 */
    fun allOff() {
        synchronized(pending) {
            pending.clear()
            active.clear()
        }
    }

    /**
     * 渲染循环(每会话一个线程;gen 不匹配或 running=false 立即退出)。
     * 用 WRITE_NON_BLOCKING 分块写入,避免 stop() 时卡被阻塞的 write 卡住释放时序:
     *  - write 忙等时每 1ms 检查 running/gen,能毫秒级退出;
     *  - stop() 先 join 线程再 release track,杜绝 use-after-release 崩溃。
     */
    private fun renderLoop(gen: Long, localTrack: AudioTrack?) {
        val buf = ShortArray(BLOCK_SAMPLES)
        val ts = AudioTimestamp()
        var rendered = 0L
        var lastClockPoll = 0L
        try {
            while (running && gen == sessionGen) {
                val nowNs = System.nanoTime()
                if (localTrack != null && nowNs - lastClockPoll >= 100_000_000L) {
                    lastClockPoll = nowNs
                    pollClock(localTrack, ts, gen)
                }
                val targetSample = ((nowNs - playbackStartTimeNs) / 1_000_000_000.0 * SAMPLE_RATE).toLong()
                while (rendered + BLOCK_SAMPLES <= targetSample && running && gen == sessionGen) {
                    renderBlock(buf, rendered)
                    if (localTrack != null) {
                        if (!writeBlock(localTrack, buf, gen)) return
                    }
                    rendered += BLOCK_SAMPLES
                }
                try { Thread.sleep(2) } catch (_: InterruptedException) { break }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "renderLoop exit: ${t.message}")
        }
    }

    /** 读取 AudioTrack 播放时间戳(约每 100ms 一次);失败则留给 playbackHeadPosition 兜底。 */
    private fun pollClock(localTrack: AudioTrack, ts: AudioTimestamp, gen: Long) {
        try {
            val ok = localTrack.getTimestamp(ts)
            if (ok && ts.nanoTime > 0L && ts.framePosition >= 0L && running && gen == sessionGen) {
                tsFramePosition = ts.framePosition
                tsNanoTime = ts.nanoTime
                tsGen = gen
            }
        } catch (_: Throwable) { /* 不支持则由 playbackHeadPosition 兜底 */ }
    }

    /** 非阻塞写入整个 block;返回 false 表示会话失效/写出错,调用方结束渲染线程。 */
    private fun writeBlock(localTrack: AudioTrack, buf: ShortArray, gen: Long): Boolean {
        var offset = 0
        while (offset < BLOCK_SAMPLES) {
            if (!running || gen != sessionGen) return false
            val n = try {
                localTrack.write(buf, offset, BLOCK_SAMPLES - offset, AudioTrack.WRITE_NON_BLOCKING)
            } catch (t: Throwable) {
                Log.w(TAG, "AudioTrack write failed: ${t.message}")
                return false
            }
            if (n < 0) {
                Log.w(TAG, "AudioTrack write error code=$n")
                return false
            }
            if (n == 0) {
                // 设备缓冲满:等 1ms 让播放线程消费,同时保持对 stop/会话切换的快速响应。
                try { Thread.sleep(1) } catch (_: InterruptedException) { return false }
                continue
            }
            offset += n
        }
        return true
    }

    private fun renderBlock(buf: ShortArray, startSample: Long) {
        // 先把到时间的 pending 转成 active
        val nowSec = startSample.toDouble() / SAMPLE_RATE
        synchronized(pending) {
            val iter = pending.iterator()
            while (iter.hasNext()) {
                val p = iter.next()
                if (p.startTimeSec <= nowSec + 0.01) {  // 到时间(容差 10ms)
                    val freq = 440.0 * 2.0.pow((p.midi - 69) / 12.0)
                    val release = min(0.25, p.durSec * 0.5)
                    val totalSec = p.durSec + release + 0.02
                    val totalSamples = (totalSec * SAMPLE_RATE).toInt()
                    val durSamples = (p.durSec * SAMPLE_RATE).toInt()
                    val noteStartSample = (p.startTimeSec * SAMPLE_RATE).toLong()
                    active.add(ActiveTone(p.midi, freq, noteStartSample, totalSamples, durSamples))
                    iter.remove()
                }
            }
        }
        // 渲染这个 block 的每个样本
        for (i in 0 until BLOCK_SAMPLES) {
            val sampleIdx = startSample + i
            var sum = 0.0
            synchronized(pending) {
                val ait = active.iterator()
                while (ait.hasNext()) {
                    val t = ait.next()
                    val rel = sampleIdx - t.startSample
                    if (rel < 0) continue  // 还没到这个音的开始
                    if (rel >= t.totalSamples) { ait.remove(); continue }
                    sum += synthSample(t, rel.toInt())
                }
            }
            // 限幅 + 转 16bit
            val v = (sum * 0.6 * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf[i] = v.toShort()
        }
    }

    /** 单音单样本合成:三角基波 + 正弦二次谐波,ADSR 包络 */
    private fun synthSample(t: ActiveTone, relSample: Int): Double {
        val sr = SAMPLE_RATE.toDouble()
        val attack = 0.006 * sr
        val decay = 0.12 * sr
        val sustainLevel = 0.35
        val release = min(0.25, (t.durSamples / sr) * 0.5) * sr
        val relPos = relSample.toDouble()
        // 包络
        val env = when {
            relPos < attack -> {
                // 指数上升 0.0001→1
                val p = relPos / attack
                0.0001 + (1.0 - 0.0001) * (1 - exp(-6 * p))
            }
            relPos < attack + decay -> {
                val p = (relPos - attack) / decay
                1.0 - (1.0 - sustainLevel) * p  // 线性 decay 1→sustain
            }
            relPos < t.durSamples -> sustainLevel
            else -> {
                // release
                val p = (relPos - t.durSamples) / release
                if (p < 1.0) sustainLevel * exp(-6 * p) else 0.0
            }
        }
        // 三角波(基波)
        val phase1 = (relSample % sr) * 2 * PI * t.freq / sr
        val tri = triangle(phase1)
        // 正弦二次谐波
        val phase2 = (relSample % sr) * 2 * PI * (t.freq * 2) / sr
        val sine2 = sin(phase2) * 0.18
        return env * (tri + sine2) * 0.9
    }

    /** 三角波:2/π * (sin + ...)简化为 |锯齿反转| 的三角近似 */
    private fun triangle(phase: Double): Double {
        // 标准三角波:2 * |2*(phase/2π - floor(phase/2π + 0.5))| - 1
        val x = phase / (2 * PI)
        val t = 2.0 * kotlin.math.abs(2.0 * (x - kotlin.math.floor(x + 0.5))) - 1.0
        return t
    }
}
