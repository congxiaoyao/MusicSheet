# 练琴页 ImageBitmap 栅格化 — 性能基线与对照

> 测试设备：MiTV-MFTR0 (192.168.31.27:5555)，Android TV 1920×1080
> 曲谱：芒种 32 小节（16 systems），BOTH 模式
> 录制：perfetto 5s (sched gpu gfx view)，trace_processor_shell 分析

## ★ 纯净逐帧基线（commit 03af0c7 HEAD，release 包 22:26 重建）

工作区还原到纯净 HEAD（ScoreSheet.kt 452 行，Canvas lambda 调 drawStaticScore 逐帧绘制，
无任何 ImageBitmap/Picture 调研死代码）。这是真正的优化前基线。

| 指标 | 纯净逐帧基线 | 需求文档基线 | 对照实验目标 |
|---|---|---|---|
| **Drawing avg** | **23.0ms** (max 32.9) | 19.4ms | ~7ms（谱面→ImageBitmap） |
| **flush avg** | **10.6ms** (max 16.7) | 9.5ms | ~5ms |
| **waitForever avg** | **15.9ms** (max 18.9) | 15.1ms | ~15ms（全屏合成底噪，不可消除） |

trace: /tmp/baseline_clean.trace (2026-07-27 22:27 录制)

**优化空间**：Drawing 23.0ms → ~7ms（3.3 倍），是本次优化的核心收益区。

## 之前测的错误"基线"（已废弃）

| 指标 | 错误基线(含死代码包) | 说明 |
|---|---|---|
| Drawing avg | 7.0ms | 该包是性能调研时打的,含 231 行未提交的调研死代码 |
| flush avg | 3.3ms | 运行时主路径虽仍走 drawStaticScore,但包体/环境不同导致数值偏低 |
| waitForever avg | 15.4ms | |

trace: /tmp/baseline.trace (已废弃,不作为对照)

教训：测基线前必须确认工作区干净(git stash -u),apk 必须基于目标 commit 重打。

## 优化后（待填）

| 指标 | 纯净基线 | 谱面 ImageBitmap | +键盘 | +瀑布(最终) |
|---|---|---|---|---|
| Drawing avg | 23.0ms | 12.6ms (-45%) | 7.7ms (-67%) | **9.0ms (-61%)** |
| flush avg | 10.6ms | 5.0ms (-53%) | 3.9ms (-63%) | **4.0ms (-62%)** |
| waitForever avg | 15.9ms | 16.7ms | 15.4ms | 16.4ms |

### 谱面 + 键盘 + 瀑布 全优化后（2026-07-27 23:31，stage4 完成实测）

| 指标 | 纯净基线 | 全优化后 | 总降幅 | 对照实验目标 |
|---|---|---|---|---|
| Drawing avg | 23.0ms | **9.0ms** | **-61%** ✅ | ~7ms（谱面+去键盘） |
| flush avg | 10.6ms | **4.0ms** | **-62%** ✅ | ~5ms |
| waitForever avg | 15.9ms | 16.4ms | — | ~15ms（全屏合成底噪，不可消除） |

trace: /tmp/after_all2.trace

**最终成绩**：Drawing 23.0ms → 9.0ms（-61%），达对照实验目标区间。
注：+键盘那次测得 7.7ms（播放初期瀑布方块少），+瀑布后 9.0ms（瀑布方块较多时），
两者都在 7-9ms 正常波动范围，取决于播放进度下瀑布方块的动态绘制量。

### 内存

- SystemBitmapCache：4 张 system bitmap 常驻（视口可见 2-3 行 + buffer），**~12MB** < 20MB 上限 ✅
- 键盘静态 bitmap：1 张 1920×280，~2MB
- bitmap 总计 ~14MB，符合预算
- 切曲/退出练琴页：DisposableEffect.onDispose → bitmapCache.clear() 全量 recycle

### Bug 修复（首次实测后发现，2026-07-28）

实测中发现两个严重回归，均已修复：

**Bug 1：谱面从第二行开始错位/消失（播放头悬空、第五行无谱子）**
- 根因：`blitSystemBitmaps` 的 `drawBitmap` 用了 `sysTopOnScreen`（含 `-scrollOffsetPx`）作为 dstOffset.y，
  但 PracticeScreen 的 `verticalScroll` 已处理滚动（Canvas 整体跟随），Canvas 内部用全页坐标。
  双重偏移导致 bitmap 画错位置。
- 修复：dstOffset.y 改用全页坐标 `(sys.yTop * scale)`（不减 scrollOffsetPx）；
  sysTopOnScreen 仅用于视口裁剪判断。
- 验证：像素对比证实谱面随播放滚动（开头 vs 中期谱面差异 33 万像素）。

**Bug 2：键盘黑键除第一个外都不黑 + 高亮错位**
- 根因：原生 Canvas 录制键盘静态层时，复用同一 `Paint` 实例在循环内反复 `shader = LinearGradient(...)`，
  Android Canvas 从第 2 次起 shader 不生效（黑键变浅灰）。
- 修复：每类渐变用独立 Paint（`gradientPaint`/`alphaGradientPaint` 工厂函数），且循环外只设一次 shader
  （垂直渐变与 x 无关，一个 paint 服务所有同 y 范围的 rect）。
- 验证：bitmap 诊断显示 20 个黑键全部深色；屏幕扫描 28 个黑键段全在。

**Bug 3：键盘 active 键看不出高亮（按下状态无 glow）**
- 根因：静态 bitmap 录的是基础态(白/黑),动态层只调 `drawWhiteKeyGlow/drawBlackKeyGlow`(细装饰:
  10px 顶渐变 + 底边 + 外框),**漏掉了基线的"整键 glow 渐变填充"**——基线 drawKeyboard 的 active 分支
  是整个键用 KeyWhiteGlowR/L 渐变重新填充。优化版只叠细边,视觉上几乎看不出。
- 修复:动态层对 active 键先 `drawRect(glowFill)` 整键重填 glow 渐变(覆盖静态基础色) + glow border,
  再画 drawWhiteKeyGlow 装饰。对齐基线 drawKeyboard 的 active fill 逻辑。
- 验证:像素统计——优化前 glow 像素 ≈ 0,修复后 ≈ 2086(>基线 1018,整键填充更明显);
  视觉确认:2 个白键整键变色(蓝 R + 橙 L),效果明显。

### 修复后性能（2026-07-28）

| 指标 | 纯净基线 | 修复后 | 降幅 |
|---|---|---|---|
| Drawing avg | 23.0ms | **8.6ms** | **-63%** ✅ |
| flush avg | 10.6ms | **3.9ms** | **-63%** ✅ |
| waitForever avg | 15.9ms | 16.2ms | — |

trace: /tmp/fixed.trace。性能优化在 bug 修复后完整保留。



### 谱面 ImageBitmap 后（2026-07-27 22:32，stage2 完成实测）

| 指标 | 纯净基线 | 谱面优化后 | 降幅 | 对照实验目标 |
|---|---|---|---|---|
| Drawing avg | 23.0ms | **12.6ms** | **-45%** ✅ | ~12ms（谱面→ImageBitmap） |
| flush avg | 10.6ms | **5.0ms** | **-53%** ✅ | ~5ms |
| waitForever avg | 15.9ms | 16.7ms | — | ~15ms（全屏合成底噪，不可消除） |

trace: /tmp/after_score2.trace

**关键 bug 修复**：Compose `drawImage` 在 MiTV 弱 GPU 上对软件位图的硬件加速 blit 不生效（屏幕空白）。
改用 `nativeCanvas.drawBitmap`（原生路径）后正常。

### 谱面 + 键盘 ImageBitmap 后（2026-07-27 23:20，stage3 完成实测）

| 指标 | 纯净基线 | +键盘后 | 总降幅 | 对照实验目标 |
|---|---|---|---|---|
| Drawing avg | 23.0ms | **7.7ms** | **-67%** ✅ | ~7ms（谱面+去键盘） |
| flush avg | 10.6ms | **3.9ms** | **-63%** ✅ | ~5ms |
| waitForever avg | 15.9ms | 15.4ms | — | ~15ms（底噪） |

trace: /tmp/after_kb.trace

**已达对照实验目标**：Drawing 7.7ms ≈ "谱面+去键盘"=7.0ms，fps 从 39 提升到约 57。

**关键 bug 修复**：键盘静态层录制时 `drawDropShadowNative` 共享 `keyboardFillPaint` 导致 shader
状态污染（黑键变浅灰）。改用独立 `dropShadowPaint` 后正常。


