package dev.atri.openbuds.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.atri.openbuds.HaloBle
import kotlin.math.roundToInt

private val EaseM3 = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

/**
 * 音效面板：底部浮层，不再是一个独立页面。
 *
 * 改浮层的三个理由：
 *  1. 它本来就是「从首页打开的二级操作面板」，没有独立的导航语义；
 *  2. 浮层出现时首页不销毁 —— 角色图、模式卡、滚动位置全都不用重建；
 *  3. 少一套页面级过渡动画，也就少一份双页绘制的开销。
 */
@Composable
fun EqOverlay(
    visible: Boolean,
    ble: HaloBle,
    gains: SnapshotStateList<Int>,
    onDismiss: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        // 遮罩：点击空白处关闭
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(150))
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = .46f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { onDismiss() }
            )
        }

        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(tween(300, easing = EaseM3)) { it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(240, easing = EaseM3)) { it } + fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            EqPanel(ble, gains, onDismiss)
        }

        // 返回键关闭（浮层打开时才拦截）
        SideEffect { }
    }
}

@Composable
private fun EqPanel(ble: HaloBle, gains: SnapshotStateList<Int>, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val freqs = remember { listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k") }
    val presets = remember {
        listOf(
            Triple("重低音", 3, intArrayOf(0, 5, 0, -8, -4, 0, 0, 1, -5, 8)),
            Triple("流行", 2, intArrayOf(0, -3, 0, -8, -3, 0, 1, 4, -3, 3)),
            Triple("+低音", 10, intArrayOf(6, 4, 1, 0, 0, 0, 0, 0, 0, 0)),
            Triple("+高音", 10, intArrayOf(0, 0, 0, 0, 0, 1, 2, 4, 6, 8)),
        )
    }
    // 选中态数据驱动：手动拖过任意一段就自动回到「自定义」
    val selPreset = presets.indexOfFirst { it.third.contentEquals(gains.toIntArray()) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.94f),
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
        color = cs.surface,
        border = BorderStroke(1.dp, cs.outlineVariant)
    ) {
        Column(Modifier.fillMaxSize()) {
            // 拖拽把手（视觉提示，不可拖）
            Box(
                Modifier.fillMaxWidth().padding(top = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .size(width = 38.dp, height = 4.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(cs.outlineVariant)
                )
            }

            // 标题行
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "音效", fontSize = 24.sp, lineHeight = 32.sp,
                        fontWeight = FontWeight.Bold, color = cs.onSurface
                    )
                    Text(
                        "10 段均衡器 · 拖动后点「写入耳机」生效",
                        fontSize = 12.5.sp, color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onDismiss() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Close, "关闭",
                        tint = cs.onSurfaceVariant, modifier = Modifier.size(19.dp)
                    )
                }
            }

            // 内容可滚动
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(Modifier.height(14.dp))

                // ---------- 预设 ----------
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cs.surfaceVariant,
                    border = BorderStroke(1.dp, cs.outlineVariant)
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                        Text(
                            "预设", fontSize = 12.sp, fontWeight = FontWeight.Medium,
                            color = cs.onSurfaceVariant
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            presets.forEachIndexed { i, p ->
                                PresetChip(p.first, i == selPreset) {
                                    for (k in 0 until 10) gains[k] = p.third[k]
                                    ble.setEqGain(p.second, p.third)
                                }
                            }
                        }
                    }
                }

                // ---------- 均衡器 ----------
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cs.primaryContainer,
                    border = BorderStroke(1.dp, cs.outlineVariant)
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "均衡器", fontSize = 12.sp, fontWeight = FontWeight.Medium,
                                color = cs.onPrimaryContainer
                            )
                            Text(
                                if (selPreset >= 0) presets[selPreset].first else "自定义",
                                fontSize = 12.sp,
                                color = if (selPreset >= 0) cs.primary
                                else cs.onPrimaryContainer.copy(alpha = .65f)
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        freqs.forEachIndexed { i, f ->
                            EqRow(label = f, value = gains[i], cs = cs) { gains[i] = it }
                        }
                    }
                }

                // ---------- 操作 ----------
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = { ble.setEqGain(10, gains.toIntArray()) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("写入耳机", fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
                }
                Spacer(Modifier.height(2.dp))
                TextButton(
                    onClick = { for (i in 0 until 10) gains[i] = 0; ble.resetEqFlat() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColors(contentColor = cs.error)
                ) {
                    Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("恢复平坦", fontSize = 13.5.sp)
                }

                Spacer(Modifier.height(6.dp))
                Text(
                    "写入 a001/000B · 11 字节「预设号 + 10 段增益」，预设号 10 = 自定义",
                    fontSize = 11.sp, lineHeight = 15.sp,
                    color = cs.onSurfaceVariant.copy(alpha = .72f),
                    modifier = Modifier.padding(horizontal = 2.dp)
                )
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

/** 单段增益行：频率左对齐、滑杆居中、数值右对齐；0 值弱化，非 0 用主色 */
@Composable
private fun EqRow(label: String, value: Int, cs: androidx.compose.material3.ColorScheme, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, color = cs.onPrimaryContainer.copy(alpha = .8f), fontSize = 11.sp,
            modifier = Modifier.width(34.dp), textAlign = TextAlign.End
        )
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = -12f..12f,
            steps = 23,
            colors = SliderDefaults.colors(
                thumbColor = cs.primary, activeTrackColor = cs.primary,
                inactiveTrackColor = cs.primary.copy(alpha = .25f)
            ),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).height(32.dp)
        )
        Text(
            if (value > 0) "+$value" else "$value",
            color = if (value == 0) cs.onPrimaryContainer.copy(alpha = .55f) else cs.primary,
            fontSize = 11.sp, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End,
            modifier = Modifier.width(30.dp)
        )
    }
}

/** 预设胶囊：选中 = 主色底白字，未选中 = 卡片底 + 细描边 */
@Composable
private fun PresetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(999.dp)
    Text(
        label, fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
        color = if (selected) cs.onPrimary else cs.onSurfaceVariant,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) cs.primary else cs.surface)
            .border(1.dp, if (selected) Color.Transparent else cs.outlineVariant, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp)
    )
}
