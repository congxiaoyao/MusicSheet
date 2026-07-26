package com.musicsheet.tv

import android.app.Application
import android.graphics.Typeface
import android.util.Log

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        instance = this
        // 预加载 Bravura 字体(Typeface),渲染层复用
        bravuraTypeface = try {
            val tf = androidx.core.content.res.ResourcesCompat.getFont(this, R.font.bravura)
                ?: Typeface.DEFAULT
            Log.i("MusicSheetTV", "Bravura typeface loaded: $tf")
            tf
        } catch (e: Exception) {
            Log.w("MusicSheetTV", "Bravura typeface load failed, fallback to default", e)
            Typeface.DEFAULT
        }
    }

    companion object {
        @Volatile lateinit var instance: App
            private set
        @Volatile var bravuraTypeface: Typeface = Typeface.DEFAULT
            private set
        /** 供渲染层(typeface 缓存)用的资源路径标记(实际用 R.font.bravura) */
        const val fontPathBravura: String = "res/font/bravura"
    }
}
