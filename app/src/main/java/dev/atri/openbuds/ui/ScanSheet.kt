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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.atri.openbuds.HaloBle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val EaseM3 = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

/**
 * 连接耳机弹窗。
 *
 * 与旧版的区别：扫描按钮不再直接调 ble.startScan()，而是先看权限状态。
 * 未授权时整个"开始扫描"按钮被替换成权限引导卡片 —— 这才是清除数据后不闪退的根因修复。
 */
@Composable
fun ScanSheet(ble: HaloBle, perm: BlePermController, onClose: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }

    // 先播离场动画再真正关闭
    val dismiss: () -> Unit = {
        scope.launch {
            shown = false
            delay(240)
            onClose()
        }
    }

    Dialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            AnimatedVisibility(
                visible = shown,
                enter = slideInVertically(tween(300, easing = EaseM3)) { it } + fadeIn(tween(180)),
                // 离场必须是往下滑出去。AnimatedVisibility 默认 exit 是 shrinkOut（往中间缩），
                // 只写 enter 就会出现「收缩到某一处」的怪现象。
                exit = slideOutVertically(tween(240, easing = EaseM3)) { it } + fadeOut(tween(140))
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .padding(bottom = 14.dp),
                    shape = RoundedCornerShape(28.dp),
                    color = cs.surface,
                    border = BorderStroke(1.dp, cs.outlineVariant),
                    shadowElevation = 6.dp
                ) {
                    Column(
                        Modifier
                            .padding(horizontal = 20.dp)
                            .padding(top = 18.dp, bottom = 12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "连接耳机", fontSize = 20.sp,
                                fontWeight = FontWeight.Medium, color = cs.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Box(
                                Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .clickable(
                                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                                        indication = null
                                    ) { dismiss() },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Filled.Close, "关闭",
                                    tint = cs.onSurfaceVariant, modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "让耳机进入配对状态（从仓里取出），再点开始扫描",
                            fontSize = 12.5.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant
                        )
                        Spacer(Modifier.height(16.dp))

                        if (perm.status == BlePermStatus.Granted) {
                            Button(
                                onClick = { ble.startScan() },
                                modifier = Modifier.fillMaxWidth().height(46.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Text(
                                    if (ble.phase == HaloBle.Phase.Scanning) "扫描中…" else "开始扫描",
                                    fontSize = 14.sp
                                )
                            }

                            if (ble.hits.isNotEmpty()) {
                                Spacer(Modifier.height(14.dp))
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 180.dp)
                                        .verticalScroll(rememberScrollState())
                                ) {
                                    ble.hits.forEach { h ->
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(bottom = 8.dp)
                                                .clip(RoundedCornerShape(14.dp))
                                                .clickable { ble.connect(h.dev) }
                                                .background(cs.secondaryContainer.copy(alpha = .45f))
                                                .padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(h.name, fontSize = 14.sp, color = cs.onSurface)
                                                Text(
                                                    h.addr, fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = cs.onSurfaceVariant
                                                )
                                            }
                                            Text(
                                                "${h.rssi} dBm", fontSize = 11.sp,
                                                color = cs.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            } else if (ble.phase == HaloBle.Phase.Scanning) {
                                Spacer(Modifier.height(16.dp))
                                Text(
                                    "正在搜索附近设备…", fontSize = 12.sp,
                                    color = cs.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            // 未授权：不提供任何蓝牙操作入口，只给引导
                            BlePermNotice(perm)
                        }

                        Spacer(Modifier.height(12.dp))
                        Text(
                            "取消", fontSize = 13.sp, color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .align(Alignment.End)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable { dismiss() }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }
    }
}
