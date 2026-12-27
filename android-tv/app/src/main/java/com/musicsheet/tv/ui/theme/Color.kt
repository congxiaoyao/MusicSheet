package com.musicsheet.tv.ui.theme

import androidx.compose.ui.graphics.Color

// ===== 配色(对齐 Web 版 CSS 变量) =====
// 练琴页统一浅色基调(对齐 Web practice-app.css / practice-controls.css / keyboard.css)。
// 手色是练琴页核心语义:右手低饱和蓝、左手陶土橙,全页统一。

// 谱表纸感(对齐 score-sheet .score-sheet / keyboard 背景)
val ScorePaper = Color(0xFFF8FAFC)
val ScorePaperDim = Color(0xFFEEF1F5)
val StaffInk = Color(0xFF1E293B)        // 五线谱墨色

// 主色 accent —— 练琴页收口为 practice-brand(对齐 practice-app.css:14 --practice-brand)
// 弃用旧靛蓝 #4F46E5;练习页所有 accent 改用 #4f78c9 与手色统一。
val Accent = Color(0xFF4F78C9)
val AccentStrong = Color(0xFF315B9D)
val AccentSoft = Color(0xFFEEF3FB)
val AccentRing = Color(0x334F78C9)      // rgba(79,120,201,0.2)

// 手色(对齐 practice-app.css:14-25 .glow-R/.glow-L、.wf-note.R/.L 完整阶梯)
val HandRight = Color(0xFF4F78C9)       // R 蓝(右手/treble)
val HandRightLight = Color(0xFF8EACE1)
val HandRightStrong = Color(0xFF315B9D)
val HandRightSoft = Color(0x294F78C9)   // rgba(79,120,201,0.16)
val HandLeft = Color(0xFFD37A58)        // L 橙(左手/bass)陶土橙
val HandLeftLight = Color(0xFFE7A084)
val HandLeftStrong = Color(0xFFA95538)
val HandLeftSoft = Color(0x2BD37A58)    // rgba(211,122,88,0.17)

// ── 播放头(对齐 score-sheet.css:110-126 .ss-playhead)── 半透明圆角矩形带
val PlayheadFill = Color(0x214F78C9)    // rgba(79,120,201,0.13)
val PlayheadBorder = Color(0xFF4F78C9)  // 1.5px solid #4f78c9
val PlayheadWhiteRing = Color(0xB3FFFFFF) // box-shadow 0 0 0 1px rgba(255,255,255,.7)

// ── 琴键 glow 渐变色阶(对齐 keyboard.css:135-156 .kb-key.glow-R/.glow-L)──
// 白键 glow
val KeyWhiteGlowRTop = Color(0xFFEAF2FF)
val KeyWhiteGlowRBot = Color(0xFFCFE0F8)
val KeyWhiteGlowL0 = Color(0xFFFFFAFB)
val KeyWhiteGlowL1 = Color(0xFFF7EFED)  // @44%
val KeyWhiteGlowL2 = Color(0xFFEAD9D4)
val KeyBorderR = Color(0xFFA9BDDA)
val KeyBorderL = Color(0xFFD3A99B)
// 黑键 glow 四色阶(深顶→彩底)
val KeyBlackGlowR0 = Color(0xFF111720)
val KeyBlackGlowR1 = Color(0xFF182436)  // @32%
val KeyBlackGlowR2 = Color(0xFF274C74)  // @68%
val KeyBlackGlowR3 = Color(0xFF3F73A9)
val KeyBlackGlowL0 = Color(0xFF211816)
val KeyBlackGlowL1 = Color(0xFF31211D)  // @32%
val KeyBlackGlowL2 = Color(0xFF684236)  // @68%
val KeyBlackGlowL3 = Color(0xFF925A45)
val KeyBlackBorderR = Color(0xFF315B8B)
val KeyBlackBorderL = Color(0xFF714536)
// 基础键(非高亮)
val KeyWhiteBase0 = Color(0xFFFFFFFF)
val KeyWhiteBase1 = Color(0xFFF5F6F8)   // @72%→100%
val KeyBlackBase0 = Color(0xFF242A36)
val KeyBlackBase1 = Color(0xFF171C25)   // @82%
val KeyBlackBase2 = Color(0xFF0F131B)
val KeyWhiteBorder = Color(0xFFD9DEE7)
val KeyBlackBorder = Color(0xFF111722)

// ── MIDI 实时按键高亮(青绿,与播放提示的蓝/橙区分) ──
val MidiKeyWhiteTop = Color(0xFFF5FFFB)
val MidiKeyWhiteMid = Color(0xFFDFF5EB)
val MidiKeyWhiteBot = Color(0xFFC4EBDC)
val MidiKeyBorder = Color(0xFF7FC2A9)
val MidiKeyWhiteLabel = Color(0xFF173C30)
val MidiKeyBlack0 = Color(0xFF0F1F19)
val MidiKeyBlack1 = Color(0xFF14362B)
val MidiKeyBlack2 = Color(0xFF236A54)
val MidiKeyBlack3 = Color(0xFF36A483)
val MidiKeyBlackBorder = Color(0xFF2A7A61)
val MidiKeyBlackLabel = Color(0xFFEAFFF6)

// 深色主操作按钮(对齐 practice-app.css:26 --practice-action #252b36,播放按钮等用)
val ActionDark = Color(0xFF252B36)

// 浅色练琴页控件层(对齐 practice-controls.css / keyboard.css)
val BarBg = Color(0xEBFFFFFF)           // 顶栏半透明白 rgba(255,255,255,0.92)
val BarBorder = Color(0xFFD6D9DF)       // 顶栏底边线 rgba(214,219,229,0.82)
val ActionsBg = Color(0xD1F7F8FB)       // 右侧控件组容器 rgba(247,248,251,0.82)
val ActionsBorder = Color(0xFFE2E6ED)
val Ink = Color(0xFF16181D)             // 主墨色
val Ink2 = Color(0xFF344054)            // 次墨色
val Muted = Color(0xFF8B919C)           // muted 灰
val Muted2 = Color(0xFF7C8492)          // 控件次要灰
val Line = Color(0xFFE6E8EC)            // 标准边线
val Line2 = Color(0xFFEEF0F3)           // 更淡边线/分隔
val ChipBg = Color(0xFFF8F9FB)          // 徽章背景
val ChipBorder = Color(0xFFE7E9EE)
val Card = Color(0xFFFFFFFF)
val SegBg = Color(0xFFECEEF3)           // 分段容器背景 .pr-hand/.pr-seg
val ControlHover = Color(0xFFF0F2F6)

// 舞台渐变(对齐 practice-app.css:45-48 .pa-stage)
val StageBgTop = Color(0xFFF5F7FB)
val StageBgMid = Color(0xFFF8F9FC)
val StageBgBot = Color(0xFFEEF1F6)

// 谱面区(对齐 practice-app.css:62-74 .pa-score-area)
val ScoreAreaBg = Color(0xFFFBFCFE)
val ScoreAreaBorder = Color(0xB3DCD7E6) // rgba(220,225,234,0.7)

// 键床(对齐 keyboard.css:13-30 .kb-keyboard)
val KeyboardBg = Color(0xFFEEF1F5)
val KeyboardKeysBg = Color(0xFFF0F2F6)
val KeyboardShadow = Color(0x14A78B96)  // 顶部投影
val KeyRailTop = Color(0xFFF5F6F8)
val KeyRailMid = Color(0xFFE8ECF2)
val KeyRailBot = Color(0xFFD5DCE7)

// 瀑布区半透明浮层(对齐 practice-app.css:86-103 .pa-fall 渐变)
val FallGrad0 = Color(0x00F8FAFD)
val FallGrad1 = Color(0x14F8FAFD)
val FallGrad2 = Color(0x94F4F7FB)
val FallGrad3 = Color(0xEBEFF3F9)

// AB 选区外遮罩(对齐 score-sheet.ts .ss-ab-dim #f8fafc×0.65 严格等效 0.35)
val AbDim = Color(0xA6F8FAFC)           // #f8fafc alpha≈0.65

// 卡拉OK 渐隐层级(对齐 score-sheet.css / ScoreSheet.kt 已用)
val RowOpacityCurrent = 1.0f
val RowOpacityPast = 0.48f
val RowOpacityFuture = 0.28f

// ────────────────────────────────────────────────────────────
// 曲谱库仍用深色(本期不动库页,保留旧 token 供 LibraryScreen/ScoreCard)
val BgDark = Color(0xFF0F1115)
val BgDarkElevated = Color(0xFF1A1D24)
val BgDarkCard = Color(0xFF22262F)
val OnDark = Color(0xFFE5E7EB)
val OnDarkMuted = Color(0xFF9CA3AF)
val Divider = Color(0xFF2D3139)
val ChipBlueBg = Color(0xFF1E3A5F)
val ChipBlueText = Color(0xFF93C5FD)
