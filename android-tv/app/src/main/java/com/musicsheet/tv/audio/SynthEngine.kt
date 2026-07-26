package com.musicsheet.tv.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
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

    private var track: AudioTrack? = null
    @Volatile private var running = false
    private var renderThread: Thread? = null

    // 待播音符队列(按 startTimeSec 排序的活跃音)
    private val pending = mutableListOf<PendingNote>()
    // 正在响的音(已开始,未结束):midi, startSample, durSamples, 当前样本位置
    private val active = mutableListOf<ActiveTone>()

    private data class ActiveTone(
        val midi: Int, val freq: Double, val startSample: Long,
        val totalSamples: Int, val durSamples: Int,
    )

    private var currentSample: Long = 0  // 已渲染样本数(渲染进度,供 renderBlock 定位)
    private var playbackStartTimeNs: Long = 0L  // 音频时钟起点(系统墙钟)

    /** 启动音频输出 */
    fun start() {
        if (running) return
        playbackStartTimeNs = System.nanoTime()
        currentSample = 0
        running = true
        // AudioTrack 可选:无 audio sink 时(MiTV 某些场景)track 可能为 null,
        // 但时钟仍用墙钟推进,beat/动画照常走。
        try {
            val minBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(BLOCK_SAMPLES * 4)
            track = AudioTrack(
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
            track?.play()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack init failed, running clock-only: ${e.message}")
            track = null
        }
        renderThread = Thread({ renderLoop() }, "SynthRender").apply { isDaemon = true; start() }
        Log.i(TAG, "SynthEngine started, sampleRate=$SAMPLE_RATE track=${track != null}")
    }

    /** 停止 */
    fun stop() {
        running = false
        renderThread?.join(100)
        renderThread = null
        track?.stop(); track?.release(); track = null
        synchronized(pending) { pending.clear(); active.clear() }
        Log.i(TAG, "SynthEngine stopped")
    }

    /**
     * 当前音频时钟(秒)。★基于系统墙钟,不依赖 [currentSample] / AudioTrack.write。
     * 这样即使 AudioTrack 在无 audio sink 设备上 write() 阻塞,beat/动画仍按真实时间推进。
     */
    fun currentTimeSec(): Double {
        return (System.nanoTime() - playbackStartTimeNs) / 1_000_000_000.0
    }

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

    private fun renderLoop() {
        val buf = ShortArray(BLOCK_SAMPLES)
        while (running) {
            // 渲染位置同步到墙钟:即使 write() 阻塞,currentSample 仍按真实时间推进,
            // 保证下次 renderBlock 的 nowSec 准确(音符触发不滞后)。
            val targetSample = ((System.nanoTime() - playbackStartTimeNs) / 1_000_000_000.0 * SAMPLE_RATE).toLong()
            // 若落后多块则追赶(最多渲染到当前时钟位置,避免一次性补几十块卡死)
            while (currentSample + BLOCK_SAMPLES <= targetSample) {
                renderBlock(buf)
                track?.write(buf, 0, BLOCK_SAMPLES, AudioTrack.WRITE_BLOCKING)
                currentSample += BLOCK_SAMPLES
            }
            // 短睡避免空转(track==null 或已追上时)
            try { Thread.sleep(2) } catch (_: InterruptedException) { break }
        }
    }

    private fun renderBlock(buf: ShortArray) {
        // 先把到时间的 pending 转成 active
        val nowSec = currentSample.toDouble() / SAMPLE_RATE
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
                    val startSample = (p.startTimeSec * SAMPLE_RATE).toLong()
                    active.add(ActiveTone(p.midi, freq, startSample, totalSamples, durSamples))
                    iter.remove()
                }
            }
        }
        // 渲染这个 block 的每个样本
        for (i in 0 until BLOCK_SAMPLES) {
            val sampleIdx = currentSample + i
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
