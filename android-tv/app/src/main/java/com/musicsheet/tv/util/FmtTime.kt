package com.musicsheet.tv.util

// 时间格式化(对齐 Web library.ts fmtTime):刚刚/N分钟前/N小时前/N天前
fun fmtTime(ms: Long, now: Long = System.currentTimeMillis()): String {
    val diff = now - ms
    return when {
        diff < 60_000 -> "刚刚"
        diff < 3_600_000 -> "${diff / 60_000}分钟前"
        diff < 86_400_000 -> "${diff / 3_600_000}小时前"
        else -> "${diff / 86_400_000}天前"
    }
}
