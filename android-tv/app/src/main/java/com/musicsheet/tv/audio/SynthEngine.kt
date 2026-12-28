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

// 合成音频引擎 —— 移植自 Web player.ts 的算法钢琴音色(纯合成,不使用采样)。
// 用 AudioTrack 实时生成 PCM(短时缓冲混音)。
//
// 音色模型(与 Web 端共用参数):
// - 加法合成 6 个非谐分音(f_n = n·f0·sqrt(1+B·n²)),高音偏亮、高次分音按音区滚降;
// - 两根轻微失谐的弦(±2.5 cents)叠加,产生自然拍频;
// - 钢琴式双段衰减包络(快衰减 + 慢持续衰减,高音衰减更快、琴键松开后短促释放);
// - 起音处叠加极短的带通噪声脉冲模拟琴槌;
// - 输出 tanh 软限幅,避免和弦叠加时硬削波失真。
// 设计:renderBlock 每 256 样本渲染一块,把块内所有活跃音的合成样本叠加。

data class PendingNote(
    val midi: Int,
    val startTimeSec: Double,   // 相对当前音频时钟的触发时间
    val durSec: Double,
)

/** 节拍器「嗒」声(短正弦 + 指数衰减,不用采样文件) */
private data class PendingClick(
    val startTimeSec: Double,
    val accent: Boolean,
)

class SynthEngine {
    companion object {
        private const val TAG = "SynthEngine"
        private const val SAMPLE_RATE = 44100
        // 每次渲染的块大小(样本数)。~5.8ms 一块,够低延迟。
        private const val BLOCK_SAMPLES = 256

        private const val PARTIAL_COUNT = 6
        private val PARTIAL_BASE = doubleArrayOf(1.0, 0.52, 0.29, 0.18, 0.115, 0.075)
        // 低次分音主要走慢衰减,高次分音更多走快衰减(模拟钢琴高次分音先消失)
        private val PARTIAL_SLOW_WEIGHT = doubleArrayOf(0.88, 0.76, 0.60, 0.45, 0.32, 0.22)
        private const val VOICE_GAIN = 0.42
        private const val STRING_DETUNE_CENTS = 2.5
        private const val STRING_WEIGHT_A = 0.52
        private const val STRING_WEIGHT_B = 0.48
        private const val HAMMER_NOISE_AMP = 0.032
        private const val REVERB_WET = 0.03
        // AudioTrack 时间戳到扬声器/功放/DSP 还有一小段固有延迟;UI 可听时钟再保守滞后一点,
        // 避免播放头视觉比实际听到的声音略快(约 30~50ms)。
        private const val AUDIBLE_SINK_LAG_SEC = 0.045

        // ── 节拍器「嗒」声参数 ──
        private const val CLICK_TOTAL_SEC = 0.05
        private const val CLICK_DECAY_SEC = 0.012
        private const val CLICK_GAIN = 0.22
        private const val CLICK_FREQ_NORMAL = 1050.0
        private const val CLICK_FREQ_ACCENT = 1570.0

        private const val SIN_TABLE_SIZE = 4096
        private const val SIN_TABLE_MASK = SIN_TABLE_SIZE - 1
        private val SIN_TABLE = DoubleArray(SIN_TABLE_SIZE) {
            sin(2.0 * PI * it / SIN_TABLE_SIZE)
        }
        private const val NOISE_TABLE_SIZE = 2048
        private const val NOISE_TABLE_MASK = NOISE_TABLE_SIZE - 1
        private val NOISE_TABLE = DoubleArray(NOISE_TABLE_SIZE).also { arr ->
            var seed = 0x12345
            var lp = 0.0
            for (i in arr.indices) {
                seed = seed * 1103515245 + 12345
                val white = ((seed ushr 8) and 0xFFFF) / 32768.0 - 1.0
                lp += 0.45 * (white - lp)  // 略微低通,更像琴槌闷响而非白噪嘶声
                arr[i] = lp
            }
        }
    }

    private val lifecycleLock = Any()
    private var track: AudioTrack? = null
    @Volatile private var running = false
    /** 会话代次:每次 start/stop 递增;旧 renderLoop 发现代次不匹配立即退出,避免与新会话并存。 */
    @Volatile private var sessionGen = 0L
    private var renderThread: Thread? = null

    // 待播音符队列(按 startTimeSec 排序的活跃音)
    private val pending = mutableListOf<PendingNote>()
    // 待播节拍器嗒声(与 pending 共用同一把锁)
    private val pendingClicks = mutableListOf<PendingClick>()
    // 正在响的音(已开始,未结束):midi, startSample, durSamples, 当前样本位置
    private val active = mutableListOf<ActiveTone>()
    // 正在响的嗒声
    private val activeClicks = mutableListOf<ActiveClick>()
    // 轻量房间混响(Freeverb 风格 4 comb + 4 allpass,算法生成,不用采样)
    private val reverb = Reverb()

    private class Reverb {
        private val combBufs = Array(4) { DoubleArray(intArrayOf(1116, 1188, 1277, 1356)[it]) }
        private val combIdx = IntArray(4)
        private val combStore = DoubleArray(4)
        private val apBufs = Array(4) { DoubleArray(intArrayOf(556, 441, 341, 225)[it]) }
        private val apIdx = IntArray(4)

        fun reset() {
            for (b in combBufs) b.fill(0.0)
            for (b in apBufs) b.fill(0.0)
            combIdx.fill(0)
            combStore.fill(0.0)
            apIdx.fill(0)
        }

        fun process(input: Double): Double {
            var acc = 0.0
            for (i in 0 until 4) {
                val buf = combBufs[i]
                val idx = combIdx[i]
                val delayed = buf[idx]
                combStore[i] = delayed * 0.75 + combStore[i] * 0.25
                buf[idx] = input + combStore[i] * 0.76
                combIdx[i] = if (idx + 1 == buf.size) 0 else idx + 1
                acc += delayed
            }
            var wet = acc * 0.25
            for (i in 0 until 4) {
                val buf = apBufs[i]
                val idx = apIdx[i]
                val delayed = buf[idx]
                val out = -wet + delayed
                buf[idx] = wet + delayed * 0.5
                apIdx[i] = if (idx + 1 == buf.size) 0 else idx + 1
                wet = out
            }
            return wet
        }
    }

    private class ActiveClick(
        val startSample: Long,
        val phaseInc: Double,
        val totalSamples: Int,
        var env: Double,
        val envDecay: Double,
    )

    private class ActiveTone(
        val startSample: Long,
        val durSamples: Int,
        val totalSamples: Int,
        val attackSamples: Int,
        val releaseDecay: Double,
        val slowDecay: Double,
        val fastDecay: Double,
        val phaseIncA: DoubleArray,
        val phaseIncB: DoubleArray,
        val amp: DoubleArray,
        val noiseOffset: Int,
        var noiseEnv: Double,
        val noiseDecay: Double,
    ) {
        var slowEnv: Double = 1.0
        var fastEnv: Double = 1.0
        var releaseGain: Double = 1.0
    }

    /** 按音符构造合成参数(每音只在开始时算一次,不在逐样本循环里做 pow/exp)。 */
    private fun buildActiveTone(midi: Int, startSample: Long, durSamples: Int): ActiveTone {
        val f0 = 440.0 * 2.0.pow((midi - 69) / 12.0)
        val pitchNorm = ((midi - 24) / 72.0).coerceIn(0.0, 1.0)
        // 琴弦非谐性系数(低音小、高音大)
        val inharmB = 0.00016 * 2.0.pow((midi - 60) / 18.0)
        // 音区越高,高次分音占比越低
        val brightness = 0.98 - 0.32 * pitchNorm
        val detune = 2.0.pow(STRING_DETUNE_CENTS / 1200.0)

        val rawAmp = DoubleArray(PARTIAL_COUNT)
        var ampSum = 0.0
        for (i in 0 until PARTIAL_COUNT) {
            val n = i + 1
            val partialFreq = f0 * n * kotlin.math.sqrt(1.0 + inharmB * n * n)
            if (partialFreq > 16000.0) continue
            var a = PARTIAL_BASE[i] * brightness.pow(n - 1)
            // 高频滚降(避免高音区金属感/刺耳)
            val hf = partialFreq / 7000.0
            a /= (1.0 + hf * hf)
            rawAmp[i] = a
            ampSum += a
        }
        if (ampSum <= 0.0) rawAmp[0] = 1.0
        val norm = if (ampSum > 0.0) ampSum else 1.0
        val amp = DoubleArray(PARTIAL_COUNT) { rawAmp[it] / norm * VOICE_GAIN }
        val incA = DoubleArray(PARTIAL_COUNT)
        val incB = DoubleArray(PARTIAL_COUNT)
        for (i in 0 until PARTIAL_COUNT) {
            val n = i + 1
            val partialFreq = f0 * n * kotlin.math.sqrt(1.0 + inharmB * n * n)
            incA[i] = partialFreq * detune * SIN_TABLE_SIZE / SAMPLE_RATE
            incB[i] = partialFreq / detune * SIN_TABLE_SIZE / SAMPLE_RATE
        }

        // 慢衰减时间常数:低音更长、高音更短(类似钢琴余振)
        val tauSlow = (2.6 * 2.0.pow(-(midi - 36) / 24.0)).coerceIn(0.45, 3.2)
        val tauFast = 0.11
        val slowDecay = exp(-1.0 / (tauSlow * SAMPLE_RATE))
        val fastDecay = exp(-1.0 / (tauFast * SAMPLE_RATE))
        val releaseSec = (0.12 - 0.06 * pitchNorm).coerceIn(0.06, 0.12)
        val releaseSamples = (releaseSec * SAMPLE_RATE).toInt().coerceAtLeast(64)
        val releaseDecay = exp(-6.5 / releaseSamples)
        val attackSamples = (0.004 * SAMPLE_RATE).toInt().coerceAtLeast(16)
        val noiseOffset = (midi * 101 + (startSample and 0x7FFFFFFF).toInt()) and NOISE_TABLE_MASK
        return ActiveTone(
            startSample = startSample,
            durSamples = durSamples,
            totalSamples = durSamples + releaseSamples,
            attackSamples = attackSamples,
            releaseDecay = releaseDecay,
            slowDecay = slowDecay,
            fastDecay = fastDecay,
            phaseIncA = incA,
            phaseIncB = incB,
            amp = amp,
            noiseOffset = noiseOffset,
            noiseEnv = HAMMER_NOISE_AMP,
            noiseDecay = exp(-1.0 / (0.003 * SAMPLE_RATE)),
        )
    }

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
            synchronized(pending) {
                pending.clear(); active.clear()
                pendingClicks.clear(); activeClicks.clear()
            }
            reverb.reset()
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
        synchronized(pending) {
            pending.clear(); active.clear()
            pendingClicks.clear(); activeClicks.clear()
        }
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
        val rawSec = if (tsGen == gen && tsNanoTime > 0L) {
            val frames = tsFramePosition +
                (nowNs - tsNanoTime) * SAMPLE_RATE / 1_000_000_000.0
            val maxFrames = wallSec * SAMPLE_RATE
            frames.coerceIn(0.0, maxFrames) / SAMPLE_RATE
        } else {
            val head = try {
                t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
            } catch (_: Throwable) { 0L }
            when {
                head > 0L -> head.toDouble() / SAMPLE_RATE
                // 刚 start 尚未有任何播放进度:返回 0,UI 会停在起始拍直到声音真正开始。
                // 若设备长期既无 timestamp 也无 playbackHead(>1s),则退回墙钟并扣掉缓冲延迟兜底。
                wallSec > 1.0 -> {
                    val bufferSec = try {
                        t.bufferSizeInFrames.toDouble() / SAMPLE_RATE
                    } catch (_: Throwable) { 0.15 }
                    wallSec - bufferSec.coerceIn(0.05, 0.3)
                }
                else -> 0.0
            }
        }
        return (rawSec - AUDIBLE_SINK_LAG_SEC).coerceAtLeast(0.0)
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

    /** 排入一个节拍器「嗒」声(startSec 是自本次 start() 起的渲染时间轴位置) */
    fun clickOn(startSec: Double, accent: Boolean) {
        synchronized(pending) {
            pendingClicks.add(PendingClick(startSec, accent))
            pendingClicks.sortBy { it.startTimeSec }
        }
    }

    /** 清掉未播/正在播的嗒声(节拍器中途关闭时调用) */
    fun clearClicks() {
        synchronized(pending) {
            pendingClicks.clear()
            activeClicks.clear()
        }
    }

    /** 立即停止所有声 */
    fun allOff() {
        synchronized(pending) {
            pending.clear()
            active.clear()
            pendingClicks.clear()
            activeClicks.clear()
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
                    val durSamples = (p.durSec * SAMPLE_RATE).toInt().coerceAtLeast(1)
                    val noteStartSample = (p.startTimeSec * SAMPLE_RATE).toLong()
                    active.add(buildActiveTone(p.midi, noteStartSample, durSamples))
                    iter.remove()
                }
            }
            val cIter = pendingClicks.iterator()
            while (cIter.hasNext()) {
                val c = cIter.next()
                if (c.startTimeSec <= nowSec + 0.01) {
                    val freq = if (c.accent) CLICK_FREQ_ACCENT else CLICK_FREQ_NORMAL
                    activeClicks.add(ActiveClick(
                        startSample = (c.startTimeSec * SAMPLE_RATE).toLong(),
                        phaseInc = freq * SIN_TABLE_SIZE / SAMPLE_RATE,
                        totalSamples = (CLICK_TOTAL_SEC * SAMPLE_RATE).toInt().coerceAtLeast(1),
                        env = CLICK_GAIN,
                        envDecay = exp(-1.0 / (CLICK_DECAY_SEC * SAMPLE_RATE)),
                    ))
                    cIter.remove()
                }
            }
        }
        // 渲染这个 block 的每个样本
        for (i in 0 until BLOCK_SAMPLES) {
            val sampleIdx = startSample + i
            var sum = 0.0
            var clickSum = 0.0
            synchronized(pending) {
                val ait = active.iterator()
                while (ait.hasNext()) {
                    val t = ait.next()
                    val rel = sampleIdx - t.startSample
                    if (rel < 0) continue  // 还没到这个音的开始
                    if (rel >= t.totalSamples) { ait.remove(); continue }
                    sum += synthSample(t, rel.toInt())
                }
                val cit = activeClicks.iterator()
                while (cit.hasNext()) {
                    val c = cit.next()
                    val rel = sampleIdx - c.startSample
                    if (rel < 0) continue
                    if (rel >= c.totalSamples) { cit.remove(); continue }
                    val idx = ((rel * c.phaseInc).toLong() and SIN_TABLE_MASK.toLong()).toInt()
                    clickSum += SIN_TABLE[idx] * c.env
                    c.env *= c.envDecay
                }
            }
            // 轻量房间混响 + 软限幅(tanh):和弦叠加不削波,同时给干声一点空间感
            // 节拍器嗒声直接混在 tanh 之前
            val wet = reverb.process(sum)
            val y = kotlin.math.tanh(sum + clickSum + wet * REVERB_WET) * 0.95
            val v = (y * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            buf[i] = v.toShort()
        }
    }

    /** 单音单样本合成(加法分音 + 双弦失谐 + 双段衰减 + 琴槌噪声;全部查表,无 sin/exp 运算)。 */
    private fun synthSample(t: ActiveTone, relSample: Int): Double {
        val attackGain = if (relSample < t.attackSamples) {
            relSample.toDouble() / t.attackSamples
        } else 1.0

        t.slowEnv *= t.slowDecay
        t.fastEnv *= t.fastDecay
        if (relSample >= t.durSamples) t.releaseGain *= t.releaseDecay

        val slowEnv = t.slowEnv
        val fastEnv = t.fastEnv
        val relL = relSample.toLong()
        var sum = 0.0
        for (n in 0 until PARTIAL_COUNT) {
            val a = t.amp[n]
            if (a < 1e-7) continue
            val w = PARTIAL_SLOW_WEIGHT[n]
            val env = w * slowEnv + (1.0 - w) * fastEnv
            val idxA = ((relL * t.phaseIncA[n]).toLong() and SIN_TABLE_MASK.toLong()).toInt()
            val idxB = ((relL * t.phaseIncB[n]).toLong() and SIN_TABLE_MASK.toLong()).toInt()
            sum += a * env * (SIN_TABLE[idxA] * STRING_WEIGHT_A + SIN_TABLE[idxB] * STRING_WEIGHT_B)
        }
        if (t.noiseEnv > 1e-5) {
            val nIdx = (t.noiseOffset + relSample) and NOISE_TABLE_MASK
            sum += NOISE_TABLE[nIdx] * t.noiseEnv
            t.noiseEnv *= t.noiseDecay
        }
        return sum * attackGain * t.releaseGain
    }
}
