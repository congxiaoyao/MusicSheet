package com.musicsheet.tv.ui.practice

import com.musicsheet.tv.core.model.snapBeat

// AB 循环状态模型 + beat 换算 —— 移植自 Web ab-panel.ts / practice-app.ts
//
// AB 循环:选一段 [A, B] 反复播放。到 B 点时,若有 intervalBeats 则停顿 N 拍再跳回 A,
// 否则立即跳。interval 按实际播放速度(baseBpm × speed)计时。

/** AB 选区(小节级,0-based,含两端) */
data class AbSelection(
    val startMeasure: Int,
    val endMeasure: Int,   // 含端点;等于 startMeasure = 单小节循环
)

/** AB 范围(beat 域) */
data class AbRange(val a: Double, val b: Double)  // 半开 [a, b)

/** AB 完整状态(可持久化) */
data class AbState(
    val on: Boolean = false,
    val selection: AbSelection? = null,
    val intervalBeats: Double = 0.0,  // 0-8,步进 0.5
)

/**
 * 把小节选区转成 beat 范围。
 * a = startMeasure × bpb;b = (endMeasure+1) × bpb(B 含末小节末拍,半开 [a,b))。
 * 移植自 practice-app.ts selectionToRange。
 */
fun selectionToRange(sel: AbSelection, bpb: Double): AbRange {
    val a = sel.startMeasure * bpb
    val b = (sel.endMeasure + 1) * bpb
    return AbRange(snapBeat(a, bpb), snapBeat(b, bpb))
}

/**
 * 判断当前 beat 是否到达 B 点(触发循环跳转)。
 * 移植自 practice-app.ts onTick 的 AB 检查:beat >= abRange.b - BEAT_EPS。
 */
fun shouldTriggerAbLoop(beat: Double, range: AbRange): Boolean {
    return beat >= range.b - com.musicsheet.tv.core.model.BEAT_EPS
}

/**
 * 计算间隔停顿的毫秒数。bpm 传实际播放速度(baseBpm × speed),停顿拍数与正常播放同速。
 * intervalBeats × 60 / bpm × 1000。
 * 移植自 practice-app.ts triggerAbLoop:intervalBeats <= 0 时返回 0(立即跳)。
 */
fun intervalDelayMs(intervalBeats: Double, bpm: Double): Long {
    if (intervalBeats <= 0.0) return 0L
    return (intervalBeats * 60.0 / bpm * 1000.0).toLong()
}

/** 交换选区保证 startMeasure <= endMeasure(穿越自动交换,对齐 Web updateDraggingAnchor) */
fun normalizeSelection(sel: AbSelection): AbSelection {
    return if (sel.startMeasure <= sel.endMeasure) sel
    else sel.copy(startMeasure = sel.endMeasure, endMeasure = sel.startMeasure)
}

/** 整曲循环选区(0 到末小节) */
fun fullPieceSelection(totalMeasures: Int): AbSelection {
    return AbSelection(0, (totalMeasures - 1).coerceAtLeast(0))
}
