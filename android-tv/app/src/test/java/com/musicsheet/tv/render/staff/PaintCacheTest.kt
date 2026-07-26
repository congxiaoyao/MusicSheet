package com.musicsheet.tv.render.staff

import org.junit.Assert.assertEquals
import org.junit.Test

// Paint 缓存 key 的 alpha 量化测试(阶段1 性能优化)。
//
// geomPaint/textPaint 内部 new android.graphics.Paint,纯 JVM 单测无 Android 框架无法实例化,
// 故只测 [alphaBucket] 这一纯函数——它是缓存 key 的核心:把浮点 alpha 量化成有限整数桶,
// 消除浮点 key 爆炸,让 Paint 缓存能命中。锁住它就锁住了"量化正确、缓存不失效"这个不变量。
//
// 缓存命中(同 key 返回同实例)的验证依赖 Android 框架,改由真机/模拟器 GC 日志验证:
// 改前播放一次 GC 释放 ~17 万对象,改后应大幅下降。

class PaintCacheTest {

    // ── 三档离散值(卡拉OK current/past/future)── ────────────────

    @Test fun alphaBucket_threeDiscreteLevels() {
        assertEquals(100, alphaBucket(1.0f))   // current
        assertEquals(48, alphaBucket(0.48f))   // past
        assertEquals(28, alphaBucket(0.28f))   // future
    }

    // ── 边界 clamp ────────────────────────────────────────────────

    @Test fun alphaBucket_clampsOutOfRange() {
        assertEquals(0, alphaBucket(-0.5f))
        assertEquals(0, alphaBucket(0f))
        assertEquals(100, alphaBucket(1f))
        assertEquals(100, alphaBucket(1.5f))
    }

    // ── 量化合并(缓存命中的核心):附近浮点塌缩到同桶 ──────────────

    @Test fun alphaBucket_nearbyFloatsCollapseToSameBucket() {
        // 0.479 / 0.48 / 0.481 都量化到 48 → 同 key → Paint 复用
        assertEquals(alphaBucket(0.48f), alphaBucket(0.479f))
        assertEquals(alphaBucket(0.48f), alphaBucket(0.481f))
    }

    @Test fun alphaBucket_distinctLevelsStayDistinct() {
        // 三档互不混淆
        assert(alphaBucket(1.0f) != alphaBucket(0.48f))
        assert(alphaBucket(0.48f) != alphaBucket(0.28f))
        assert(alphaBucket(1.0f) != alphaBucket(0.28f))
    }

    // ── 量化粒度(×100 取整)── ───────────────────────────────────

    @Test fun alphaBucket_roundsToNearestPercent() {
        assertEquals(50, alphaBucket(0.5f))
        assertEquals(25, alphaBucket(0.245f))   // 24.5 → 25(四舍五入)
        assertEquals(24, alphaBucket(0.244f))   // 24.4 → 24
    }
}
