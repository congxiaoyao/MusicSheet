package com.musicsheet.tv.ui.practice.widgets

import org.junit.Assert.assertEquals
import org.junit.Test

// SystemBitmapCache 的 LRU 顺序逻辑测试(阶段1)。
//
// bitmap 本身依赖 Android 框架(纯 JVM 单测无 Android 框架,返回默认值无法实例化),
// 故只测 [SystemBitmapCache.lruEvictIndex] 这一纯函数——它是 LRU 驱逐的核心:
// 容量超限时驱逐最久未用(列表头部)的 key。锁住它就锁住了"滚动时正确回收远离视口的 bitmap"这个不变量。
//
// bitmap 实际 recycle 正确性靠真机 dumpsys meminfo + 切曲日志验证:
// 切曲后 SystemBitmapCache.clear() 应使 app 图形内存回落到进练琴页前的水平。

class SystemBitmapCacheTest {

    // ── 不超容量:不驱逐 ───────────────────────────────────────────

    @Test fun lruEvictIndex_underCapacity_returnsNegativeOne() {
        assertEquals(-1, SystemBitmapCache.lruEvictIndex(emptyList(), 8))
        assertEquals(-1, SystemBitmapCache.lruEvictIndex(listOf(0, 1, 2), 8))
        assertEquals(-1, SystemBitmapCache.lruEvictIndex(listOf(0, 1, 2, 3, 4, 5, 6, 7), 8))
    }

    // ── 超容量:驱逐头部(最久未用)────────────────────────────────

    @Test fun lruEvictIndex_overCapacity_evictsHead() {
        // 9 项超容量 8 → 驱逐头部 0
        assertEquals(0, SystemBitmapCache.lruEvictIndex(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8), 8))
    }

    @Test fun lruEvictIndex_overCapacityByOne_evictsEldest() {
        assertEquals(3, SystemBitmapCache.lruEvictIndex(listOf(3, 4, 5), 2))
    }

    // ── 访问顺序语义:头部是最久未用(模拟 LinkedHashMap accessOrder)──

    @Test fun lruEvictIndex_headIsLeastRecentlyUsed() {
        // 模拟访问顺序:5 最久没用,7 最近用。accessOrder 列表是 [最旧 → 最新]。
        val accessOrder = listOf(5, 3, 1, 7)
        assertEquals(5, SystemBitmapCache.lruEvictIndex(accessOrder, 3))  // 超 1,驱逐最旧 5
    }

    @Test fun lruEvictIndex_getReordersToFront() {
        // 场景:容量 3,put 了 [0,1,2],然后 get(0) 把 0 挪到最新 → accessOrder=[1,2,0]。
        // 再 put(3) 超容量 → 驱逐 1(新的最旧),而不是 0。
        val accessOrderAfterGet = listOf(1, 2, 0)  // get(0) 后 0 挪到尾
        assertEquals(1, SystemBitmapCache.lruEvictIndex(accessOrderAfterGet + 3, 3))
    }

    // ── 边界 ──────────────────────────────────────────────────────

    @Test fun lruEvictIndex_zeroCapacity_evictsHead() {
        // 容量 0 时任何 put 都驱逐(边界,实际不会这样配)
        assertEquals(0, SystemBitmapCache.lruEvictIndex(listOf(0), 0))
    }

    @Test fun lruEvictIndex_largeCapacity_neverEvicts() {
        val keys = (0..100).toList()
        assertEquals(-1, SystemBitmapCache.lruEvictIndex(keys, 200))
    }
}
