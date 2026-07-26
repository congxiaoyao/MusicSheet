package com.musicsheet.tv.ui.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.musicsheet.tv.core.model.Score
import com.musicsheet.tv.core.model.ScoreMeta
import com.musicsheet.tv.core.model.KeyName
import com.musicsheet.tv.render.staff.ScoreThumbnail
import com.musicsheet.tv.ui.theme.Accent
import com.musicsheet.tv.ui.theme.AccentSoft
import com.musicsheet.tv.ui.theme.ScorePaper
import com.musicsheet.tv.util.fmtTime

// 曲谱卡片 —— 移植自 Web library.ts buildCard
// 用 Box + clickable + focusable(避 tv-material alpha Surface API,更稳)

@Composable
fun ScoreCard(
    meta: ScoreMeta,
    score: Score?,
    isFocused: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scale by animateFloatAsState(if (isFocused) 1.04f else 1.0f, tween(200), label = "cardScale")
    val cardBg = if (isFocused) Color(0xFF2A2F3A) else Color(0xFF22262F)

    Box(
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(16.dp))
            .background(cardBg)
            .then(
                if (isFocused) Modifier.border(3.dp, Accent, RoundedCornerShape(16.dp))
                else Modifier.border(1.dp, Color(0xFF2D3139), RoundedCornerShape(16.dp))
            )
            .clickable(onClick = onClick)
            .focusable(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // 缩略图区
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ScorePaper),
                contentAlignment = Alignment.Center,
            ) {
                if (score != null) {
                    ScoreThumbnail(score = score, modifier = Modifier.fillMaxSize())
                } else {
                    Text("加载中…", color = Color.Gray, fontSize = 14.sp)
                }
                // 小节数徽章
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("${meta.totalMeasures} 小节", color = Color.White, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
            // 标题
            Text(
                meta.title.ifBlank { "未命名" },
                color = Color(0xFFE5E7EB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            // 徽章:调号 + 拍号
            Row(verticalAlignment = Alignment.CenterVertically) {
                Badge("${meta.key.name.wireDisplay()} 大调", AccentSoft, Color(0xFF1E293B))
                Spacer(Modifier.width(6.dp))
                Badge("${meta.time.num}/${meta.time.den}", Color(0xFF334155), Color.White)
            }
            Spacer(Modifier.height(6.dp))
            // 进度点 + 时间
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProgressDots(score = score, total = meta.totalMeasures)
                Text(fmtTime(meta.updatedAt), color = Color.Gray, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun Badge(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(text, color = fg, fontSize = 13.sp)
    }
}

@Composable
private fun ProgressDots(score: Score?, total: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        val maxDots = minOf(total, 16)
        for (i in 0 until maxDots) {
            val filled = score?.let {
                val m = it.measures.getOrNull(i)
                m != null && (m.treble.isNotEmpty() || m.bass.isNotEmpty())
            } ?: false
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (filled) Accent else Color(0xFF475569))
            )
        }
    }
}

private fun KeyName.wireDisplay(): String = when (this) {
    KeyName.C -> "C"; KeyName.G -> "G"; KeyName.D -> "D"; KeyName.A -> "A"
    KeyName.E -> "E"; KeyName.B -> "B"; KeyName.F_SHARP -> "F#"; KeyName.F -> "F"
    KeyName.B_FLAT -> "Bb"; KeyName.E_FLAT -> "Eb"; KeyName.A_FLAT -> "Ab"
    KeyName.D_FLAT -> "Db"; KeyName.G_FLAT -> "Gb"
}
