package com.musicsheet.tv.midi

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * 练琴页 USB-MIDI 输入控制器。
 *
 * 职责:
 *  - 自动识别 USB-MIDI 电钢琴(VID/PID 或 MIDI Streaming 接口)
 *  - 自动申请 USB 权限(首次插上时电视会弹系统授权框,点允许即可)
 *  - 热插拔:练琴页打开期间插入自动连接,拔出自动清理
 *  - 按键 Note On/Off 回调统一切到主线程(Compose 状态更新需要)
 *
 * 生命周期由练琴页的 DisposableEffect 驱动:进入 start(),离开 stop()。
 */
class UsbMidiInput(
    context: Context,
    private val onNoteOn: (Int) -> Unit,
    private val onNoteOff: (Int) -> Unit,
    private val onConnected: () -> Unit = {},
    private val onCleared: () -> Unit = {},
) {
    companion object {
        private const val TAG = "UsbMidiInput"
        private const val ACTION_USB_PERMISSION = "com.musicsheet.tv.USB_PERMISSION"
    }

    private val appContext = context.applicationContext
    private val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var reader: UsbMidiReader? = null
    private var device: UsbDevice? = null
    @Volatile private var started = false

    /** 当前按下的音(去重;拔出/stop 时用于通知 UI 清空高亮)。 */
    private val pressed = HashSet<Int>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_USB_PERMISSION -> {
                    val extraGranted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val dev = intent.usbDeviceExtra() ?: UsbMidiReader(usbManager).findTargetDevice()
                    // 不只看 broadcast extra:小米电视上实测 extras 可能为空(granted=false/dev=null),
                    // 但系统其实已授予权限。以 UsbManager.hasPermission 为准。
                    if (dev != null) {
                        val granted = usbManager.hasPermission(dev)
                        Log.i(TAG, "permission result extraGranted=$extraGranted hasPermission=$granted dev=${dev.deviceName}")
                        if (granted) connect(dev)
                    } else {
                        Log.i(TAG, "permission result extraGranted=$extraGranted but no target device")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val attached = intent.usbDeviceExtra()
                    Log.i(TAG, "USB attached: ${attached?.deviceName}")
                    val target = UsbMidiReader(usbManager).findTargetDevice()
                    if (target != null) {
                        if (usbManager.hasPermission(target)) connect(target)
                        else requestPermission(target)
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val detached = intent.usbDeviceExtra()
                    Log.i(TAG, "USB detached: ${detached?.deviceName}")
                    val cur = device
                    val stillPresent = cur != null && usbManager.deviceList.values.any {
                        it.deviceName == cur.deviceName
                    }
                    if (!stillPresent) disconnect(notify = true)
                }
            }
        }
    }

    /** 开始监听并连接当前已插的 MIDI 设备。 */
    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                appContext.registerReceiver(receiver, filter)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "registerReceiver failed", t)
        }
        val target = UsbMidiReader(usbManager).findTargetDevice()
        if (target == null) {
            Log.i(TAG, "no USB-MIDI device found")
            return
        }
        if (usbManager.hasPermission(target)) connect(target) else requestPermission(target)
    }

    /** 停止监听并释放 USB 资源(不回调 UI,调用方正在销毁页面)。 */
    fun stop() {
        if (!started) return
        started = false
        try { appContext.unregisterReceiver(receiver) } catch (_: Throwable) {}
        stopReader()
        synchronized(pressed) { pressed.clear() }
        Log.i(TAG, "stopped")
    }

    private fun requestPermission(dev: UsbDevice) {
        Log.i(TAG, "request USB permission: ${dev.deviceName} (${dev.vendorId}:${dev.productId})")
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getBroadcast(
            appContext, 0,
            Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName),
            flags,
        )
        usbManager.requestPermission(dev, pi)
    }

    private fun connect(dev: UsbDevice) {
        if (!started) return
        if (device?.deviceName == dev.deviceName && reader != null) return
        disconnect(notify = false)
        val r = UsbMidiReader(usbManager)
        val ok = r.start(
            device = dev,
            onEvent = { ev -> handleEvent(ev) },
            onError = { msg -> Log.w(TAG, "reader error: $msg") },
        )
        if (ok) {
            reader = r
            device = dev
            Log.i(TAG, "connected ${dev.deviceName} (${dev.vendorId}:${dev.productId})")
            // 直接同步回调(connect 在主线程):确保连接时刻早于设备可能刚发出的假按键事件
            onConnected()
        } else {
            Log.w(TAG, "failed to start reader for ${dev.deviceName}")
        }
    }

    private fun stopReader() {
        val r = reader
        reader = null
        device = null
        if (r != null) {
            try { r.stop() } catch (t: Throwable) { Log.w(TAG, "reader stop failed", t) }
        }
    }

    private fun disconnect(notify: Boolean) {
        stopReader()
        val hadPressed = synchronized(pressed) {
            val had = pressed.isNotEmpty()
            pressed.clear()
            had
        }
        if (notify && started) {
            mainHandler.post {
                if (started) {
                    Log.i(TAG, "device disconnected, clear pressed highlights")
                    onCleared()
                }
            }
        }
        if (notify) Log.i(TAG, "disconnected (hadPressed=$hadPressed)")
    }

    /** 读取线程回调:维护去重按下状态,再切主线程通知 UI。 */
    private fun handleEvent(ev: UsbMidiReader.Event) {
        if (!started) return
        when (ev) {
            is UsbMidiReader.Event.NoteOn -> {
                if (ev.velocity <= 0) release(ev.note)
                else {
                    val added = synchronized(pressed) { pressed.add(ev.note) }
                    if (added) mainHandler.post { if (started) onNoteOn(ev.note) }
                }
            }
            is UsbMidiReader.Event.NoteOff -> release(ev.note)
            else -> {}
        }
    }

    private fun release(note: Int) {
        val removed = synchronized(pressed) { pressed.remove(note) }
        if (removed) mainHandler.post { if (started) onNoteOff(note) }
    }

    private fun Intent.usbDeviceExtra(): UsbDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
}
