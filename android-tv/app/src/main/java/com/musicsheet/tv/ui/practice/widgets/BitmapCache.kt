package com.musicsheet.tv.ui.practice.widgets

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap

/**
 * 按 system(谱面行)索引缓存栅格化后的 [ImageBitmap],带 LRU 回收。
 *
 * ## 背景
 * 练琴页谱面静态内容(五线谱/音符/brace/系统线/数字带)栅格化后,每个 system 一张 bitmap,
 * 每帧只做 1 次 [androidx.compose.ui.graphics.drawscope.DrawScope.drawImage] 纹理 blit,
 * 替代几百个 drawText/drawRect/drawRoundRect。卡拉OK渐隐(当前1.0/过去0.48/未来0.28)在
 * blit 时按 system 独立设 alpha。
 *
 * ## 回收策略
 * - **LRU 数量上限**:[maxEntries](默认 8)。视口可见行 + 上下各 ±1 buffer,典型 3-5 张常驻。
 *   用数量上限而非字节上限:同一曲谱各 system 尺寸基本一致,数量上限 ≈ 内存上限。
 *   芒种级别单张 ~1.5-2MB,8 张约 12-16MB < 20MB 上限。
 * - **滚动时**:滚出 buffer 的 system bitmap 被 LRU 自然淘汰,[put] 超容量时 recycle 最旧项。
 * - **切曲/换 mode/换 lineWidth**:[clear] 全量 recycle 重建(由 [ScoreSheet] 的 DisposableEffect 触发)。
 *
 * ## 测试
 * bitmap 本身依赖 Android 框架(纯 JVM 单测不可实例化),故 [lruEvictIndex] 抽成纯函数测 LRU 顺序;
 * recycle 正确性靠真机 dumpsys meminfo + 切曲日志验证。
 */
internal class SystemBitmapCache(private val maxEntries: Int = 8) {
    /** accessOrder=true:每次 [get] 命中后重排,最近访问的挪到尾,头部即最久未用(LRU 驱逐候选)。 */
    private val map = LinkedHashMap<Int, ImageBitmap>(16, 0.75f, true)

    /** 命中返回 bitmap 并标记为最近访问;未命中返回 null。 */
    fun get(sysIdx: Int): ImageBitmap? = map[sysIdx]

    /**
     * 存入 bitmap。若超过 [maxEntries],驱逐(并 recycle)最久未用的项。
     * @return 被驱逐的 system 索引,-1 表示未驱逐。
     */
    fun put(sysIdx: Int, bmp: ImageBitmap): Int {
        map[sysIdx] = bmp
        if (map.size > maxEntries) {
            val eldest = map.entries.iterator().next()  // accessOrder 模式下头部=最久未用
            val eldestKey = eldest.key
            map.remove(eldestKey)
            eldest.value.asAndroidBitmap().safeRecycle()
            return eldestKey
        }
        return -1
    }

    /** 全量清空并 recycle 所有 bitmap。切曲/换 mode/退出练琴页时调用。 */
    fun clear() {
        for (bmp in map.values) bmp.asAndroidBitmap().safeRecycle()
        map.clear()
    }

    /** 当前缓存的 bitmap 数量。 */
    fun size(): Int = map.size

    /** 估算总字节(ARGB_8888 = 4 bytes/px)。用于 debug 日志,非主控逻辑。 */
    fun sizeBytes(): Long = map.values.sumOf {
        it.asAndroidBitmap().let { b -> b.width.toLong() * b.height * 4L }
    }

    companion object {
        /**
         * 纯函数:给定当前访问顺序的索引列表和容量,返回应被 LRU 驱逐的索引。
         * 抽出来便于纯 JVM 单测(不依赖 Android Bitmap)。
         *
         * @param accessOrderKeys 按"最久未用 → 最近使用"顺序排列的 key 列表(LinkedHashMap accessOrder 头→尾)。
         * @param capacity 容量上限。
         * @return 若超出容量,返回最久未用(列表头部)的 key;否则 -1。
         */
        fun lruEvictIndex(accessOrderKeys: List<Int>, capacity: Int): Int {
            if (accessOrderKeys.size <= capacity) return -1
            return accessOrderKeys.first()
        }
    }
}

/** 安全 recycle:仅当未回收时执行,避免重复 recycle 崩溃。 */
private fun Bitmap.safeRecycle() {
    if (!isRecycled) recycle()
}
