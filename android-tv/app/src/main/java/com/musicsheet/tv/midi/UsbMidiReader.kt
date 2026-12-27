package com.musicsheet.tv.midi

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * USB-MIDI raw 读取器(移植自 TVTest 项目 UsbMidiReader)。
 *
 * 小米电视 ROM 砍掉了 MidiService(android.media.midi 不可用),这里直接用
 * [UsbManager] + bulkTransfer 读取标准 USB Audio Class / MIDI Streaming 设备的 IN 端点。
 *
 * 目标设备(实测):HOLTEK MIDI KEYBOARD,VID=0x04D9 PID=0xB574,
 * interface 0(Audio class, subclass 3 MIDI Streaming),IN bulk endpoint 0x83。
 * 不带 VID/PID 时也按 Audio/MIDI Streaming interface 兜底识别其它电钢琴。
 *
 * USB-MIDI 包格式:每 4 字节一个事件包:
 *   byte0 = [cable(高4位)][cin(低4位)],byte1..3 = MIDI 数据。
 * cin 0x8=NoteOff, 0x9=NoteOn, 0xB=CC。
 * 该电钢琴偶发非标准 cin(3..7),parse() 里兼容(按 byte1=note, byte2=velocity 解析)。
 */
class UsbMidiReader(private val usbManager: UsbManager) {

    companion object {
        private const val TAG = "UsbMidiReader"

        // 实测得到的电钢琴标识(HOLTEK MIDI KEYBOARD)
        const val TARGET_VID = 0x04D9   // 1241
        const val TARGET_PID = 0xB574   // 46452

        private const val BULK_TIMEOUT_MS = 200
        private const val READ_BUFFER_SIZE = 64
        /**
         * HOLTEK 偶发"非标准模式"时设备不发 NoteOff(只报 NoteOn),按住多久都收不到松键包。
         * 兜底:非标准模式按单音处理,超过该时长自动松开,避免高亮残留;切回标准包时立即清。
         */
        private const val QUIRK_AUTO_RELEASE_MS = 600L
        private val ZERO_RAW = ByteArray(4)
    }

    /** 解析后的 MIDI 事件。tUsbNanos = bulkTransfer 返回时的时间戳。 */
    sealed class Event {
        abstract val raw: ByteArray
        abstract val tUsbNanos: Long

        data class NoteOn(val note: Int, val velocity: Int, override val raw: ByteArray, override val tUsbNanos: Long) : Event()
        data class NoteOff(val note: Int, val velocity: Int, override val raw: ByteArray, override val tUsbNanos: Long) : Event()
        data class ControlChange(val controller: Int, val value: Int, override val raw: ByteArray, override val tUsbNanos: Long) : Event()
        data class Other(val cin: Int, val status: Int, val d1: Int, val d2: Int, override val raw: ByteArray, override val tUsbNanos: Long) : Event()
    }

    private var connection: UsbDeviceConnection? = null
    private var iface: UsbInterface? = null
    private var endpointIn: UsbEndpoint? = null
    private val running = AtomicBoolean(false)
    private var readThread: Thread? = null
    /** 是否为本项目实测的 HOLTEK 电钢琴(VID/PID);仅对它启用非标准 cin 兜底。 */
    private var isHoltek = false
    /** 非标准模式下当前按着的音(单音兜底;标准包/超时/切歌时释放)。 */
    private var quirkHeldNote: Int? = null
    private var quirkHeldAtMs: Long = 0L

    /** 查找目标设备:先按 VID/PID 精确匹配,再按 MIDI Streaming 接口兜底。找不到返回 null。 */
    fun findTargetDevice(): UsbDevice? {
        return usbManager.deviceList.values.firstOrNull { dev ->
            dev.vendorId == TARGET_VID && dev.productId == TARGET_PID
        } ?: usbManager.deviceList.values.firstOrNull { dev ->
            hasMidiStreamingInterface(dev)
        }
    }

    private fun hasMidiStreamingInterface(dev: UsbDevice): Boolean {
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            if (itf.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                itf.interfaceSubclass == 3 /* MIDI Streaming */
            ) return true
        }
        return false
    }

    /** 是否已拿到 USB 访问权限。 */
    fun hasPermission(dev: UsbDevice): Boolean = usbManager.hasPermission(dev)

    /**
     * 打开设备并启动读取循环。回调 [onEvent] 在专用读取线程触发;
     * [onError] 在启动失败时同步回调。
     */
    @Synchronized
    fun start(device: UsbDevice, onEvent: (Event) -> Unit, onError: (String) -> Unit): Boolean {
        if (running.get()) {
            onError("already running")
            return false
        }

        // 1. 找到 MIDI Streaming interface 上的 IN bulk endpoint
        var itf: UsbInterface? = null
        var epIn: UsbEndpoint? = null
        for (i in 0 until device.interfaceCount) {
            val cur = device.getInterface(i)
            val isMidi = cur.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                cur.interfaceSubclass == 3
            val isAudioAny = cur.interfaceClass == UsbConstants.USB_CLASS_AUDIO
            if (isMidi || (itf == null && isAudioAny)) {
                for (j in 0 until cur.endpointCount) {
                    val ep = cur.getEndpoint(j)
                    if (ep.direction == UsbConstants.USB_DIR_IN &&
                        ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK
                    ) {
                        itf = cur
                        epIn = ep
                        break
                    }
                }
                if (epIn != null && isMidi) break
            }
        }
        if (itf == null || epIn == null) {
            onError("no MIDI bulk IN endpoint found (iface=${itf != null}, ep=${epIn != null})")
            return false
        }
        this.iface = itf
        this.endpointIn = epIn
        isHoltek = device.vendorId == TARGET_VID && device.productId == TARGET_PID
        quirkHeldNote = null
        quirkHeldAtMs = 0L
        Log.i(TAG, "selected iface=${itf.id} ep=${epIn.address} maxPacket=${epIn.maxPacketSize} holtek=$isHoltek")

        // 2. 打开连接并 claim interface
        val conn = try {
            usbManager.openDevice(device)
        } catch (t: Throwable) {
            null
        }
        if (conn == null) {
            onError("openDevice returned null")
            return false
        }
        if (!conn.claimInterface(itf, true)) {
            onError("claimInterface failed")
            conn.close()
            return false
        }
        this.connection = conn

        // 2.5 显式 SET_INTERFACE(alt 0):设备 autosuspend 后主动唤醒
        try {
            val r = conn.controlTransfer(0x01, 0x0B, 0, itf.id, null, 0, 200)
            Log.i(TAG, "SET_INTERFACE -> $r")
        } catch (t: Throwable) {
            Log.w(TAG, "SET_INTERFACE threw: ${t.message}")
        }

        // 2.6 向 OUT endpoint 发 8 字节握手(HOLTEK 方案有的需要先握手才上报按键)
        var epOut: UsbEndpoint? = null
        for (j in 0 until itf.endpointCount) {
            val ep = itf.getEndpoint(j)
            if (ep.direction == UsbConstants.USB_DIR_OUT) { epOut = ep; break }
        }
        if (epOut != null) {
            val handshake = ByteArray(8)
            try {
                val r = conn.bulkTransfer(epOut, handshake, handshake.size, 200)
                Log.i(TAG, "OUT handshake (8 bytes) -> $r")
            } catch (t: Throwable) {
                Log.w(TAG, "OUT handshake threw: ${t.message}")
            }
        }

        // 3. 启动读取线程
        running.set(true)
        val targetEp = epIn
        readThread = Thread({ readLoop(conn, targetEp, onEvent) }, "usb-midi-reader").apply {
            isDaemon = true
            start()
        }
        return true
    }

    private fun readLoop(conn: UsbDeviceConnection, ep: UsbEndpoint, onEvent: (Event) -> Unit) {
        val buf = ByteArray(READ_BUFFER_SIZE)
        Log.i(TAG, "read loop started")
        while (running.get()) {
            // 非标准模式无 NoteOff 包:超时自动松开,避免高亮残留(标准包模式下 quirkHeldNote 恒为 null)
            val held = quirkHeldNote
            if (held != null && SystemClock.elapsedRealtime() - quirkHeldAtMs >= QUIRK_AUTO_RELEASE_MS) {
                quirkHeldNote = null
                onEvent(Event.NoteOff(held, 0, ZERO_RAW, SystemClock.elapsedRealtimeNanos()))
            }

            val n = try {
                conn.bulkTransfer(ep, buf, buf.size, BULK_TIMEOUT_MS)
            } catch (t: Throwable) {
                Log.e(TAG, "bulkTransfer threw", t)
                -1
            }
            if (n <= 0) continue

            val tUsb = SystemClock.elapsedRealtimeNanos()
            val packetCount = n / 4
            for (i in 0 until packetCount) {
                val off = i * 4
                val b0 = buf[off].toInt() and 0xFF
                val b1 = buf[off + 1].toInt() and 0xFF
                val b2 = buf[off + 2].toInt() and 0xFF
                val b3 = buf[off + 3].toInt() and 0xFF
                if (b0 == 0 && b1 == 0 && b2 == 0 && b3 == 0) continue
                val cin = b0 and 0x0F
                val raw = byteArrayOf(buf[off], buf[off + 1], buf[off + 2], buf[off + 3])
                val ev = parse(cin, b1, b2, b3, raw, tUsb) ?: continue

                val isStandard = cin == 0x8 || cin == 0x9 || cin in 0xA..0xE
                if (isStandard) {
                    // 切回标准模式:先清掉非标准模式可能残留的音
                    val q = quirkHeldNote
                    if (q != null) {
                        quirkHeldNote = null
                        onEvent(Event.NoteOff(q, 0, ZERO_RAW, tUsb))
                    }
                    onEvent(ev)
                } else if (isHoltek && cin in 3..6) {
                    // HOLTEK 非标准模式:设备只稳定上报"当前音"(byte1)+力度(byte2),无 NoteOff。
                    // 按单音处理:新音按下先松开上一个;结束后 600ms 自动松开;切标准包时清空。
                    when (ev) {
                        is Event.NoteOn -> {
                            val q = quirkHeldNote
                            if (q != null && q != ev.note) {
                                onEvent(Event.NoteOff(q, 0, ZERO_RAW, tUsb))
                            }
                            if (q != ev.note) onEvent(ev)
                            quirkHeldNote = ev.note
                            quirkHeldAtMs = SystemClock.elapsedRealtime()
                        }
                        is Event.NoteOff -> {
                            if (quirkHeldNote == ev.note) {
                                quirkHeldNote = null
                                onEvent(ev)
                            }
                        }
                        else -> onEvent(ev)
                    }
                } else {
                    onEvent(ev)
                }
            }
        }
        Log.i(TAG, "read loop exited")
    }

    /**
     * USB-MIDI cin → 事件解析。返回 null 表示忽略。
     * - 标准 cin(0x8/0x9/0xB...)直接解析
     * - HOLTEK 非标准模式偶发 cin=3..6:实测字段为 [cin, note, velocity, 旧音延迟字节],
     *   按 note=byte1, velocity=byte2 解析;byte2>127 视为力度 127
     * - cin=7 是冗余状态包(byte3 是旧音),一律忽略,避免误触发/误残留
     * - 其余 cin(0..2 等)非标准 MIDI 事件,忽略
     */
    private fun parse(cin: Int, status: Int, d1: Int, d2: Int, raw: ByteArray, tUsbNanos: Long): Event? =
        parseUsbMidiPacket(cin, status, d1, d2, raw, tUsbNanos, allowHoltekQuirk = isHoltek)

    @Synchronized
    fun stop() {
        running.set(false)
        readThread?.let { t ->
            try { t.join(1500) } catch (_: InterruptedException) {}
        }
        readThread = null
        try { iface?.let { connection?.releaseInterface(it) } } catch (_: Throwable) {}
        try { connection?.close() } catch (_: Throwable) {}
        iface = null
        endpointIn = null
        connection = null
        quirkHeldNote = null
        quirkHeldAtMs = 0L
    }
}

/**
 * 单个 USB-MIDI 4 字节包 → [UsbMidiReader.Event](纯函数,便于单测)。
 * - 标准 cin 0x8/0x9/0xA/0xB/0xC/0xD/0xE
 * - HOLTEK 非标准 cin 3..6(allowHoltekQuirk=true):note=byte1, velocity=byte2
 * - cin 7(冗余旧音包)及其它一律忽略
 */
internal fun parseUsbMidiPacket(
    cin: Int, status: Int, d1: Int, d2: Int, raw: ByteArray, tUsbNanos: Long,
    allowHoltekQuirk: Boolean,
): UsbMidiReader.Event? {
    when (cin) {
        0x8 -> return UsbMidiReader.Event.NoteOff(note = d1, velocity = d2, raw = raw, tUsbNanos = tUsbNanos)
        0x9 -> return if (d2 == 0) UsbMidiReader.Event.NoteOff(note = d1, velocity = 0, raw = raw, tUsbNanos = tUsbNanos)
                     else UsbMidiReader.Event.NoteOn(note = d1, velocity = d2, raw = raw, tUsbNanos = tUsbNanos)
        0xA -> return UsbMidiReader.Event.Other(cin, status, d1, d2, raw, tUsbNanos)
        0xB -> return UsbMidiReader.Event.ControlChange(controller = d1, value = d2, raw = raw, tUsbNanos = tUsbNanos)
        0xC, 0xD, 0xE -> return UsbMidiReader.Event.Other(cin, status, d1, d2, raw, tUsbNanos)
    }
    if (allowHoltekQuirk && cin in 3..6) {
        val note = status          // byte1 = 当前音高
        val velocity = d1          // byte2 = 力度(0 = 松开)
        if (note in 21..108) {
            return if (velocity == 0) {
                UsbMidiReader.Event.NoteOff(note = note, velocity = 0, raw = raw, tUsbNanos = tUsbNanos)
            } else {
                UsbMidiReader.Event.NoteOn(note = note, velocity = velocity.coerceAtMost(127), raw = raw, tUsbNanos = tUsbNanos)
            }
        }
    }
    return null
}
