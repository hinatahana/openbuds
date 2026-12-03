package dev.atri.openbuds

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import dev.atri.openbuds.ui.EqOverlay
import dev.atri.openbuds.ui.ScanSheet
import dev.atri.openbuds.ui.BlePermController
import dev.atri.openbuds.ui.rememberBlePermission
import dev.atri.openbuds.ui.blePermissionsGranted
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt

private var launched = false
private var lastAuto = 0L
private val OkGreen = Color(0xFF3DDC84)

/** 是否运行在模拟器（无真实 BLE）：在模拟器上注入示例数据，方便调 UI */
private val DEMO_UNLINKED: Boolean by lazy {
    val f = Build.FINGERPRINT
    f.startsWith("generic") || f.contains("emulator") ||
        Build.MODEL.contains("sdk_gphone") || Build.PRODUCT.contains("sdk")
}

/** M3 · Blue seed (#0061A4) tonal palette，与 design/index.html 一一对应 */
@Composable
private fun HaloTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val cs = if (dark) darkColorScheme(
        primary = Color(0xFF9FCAFF), onPrimary = Color(0xFF003258),
        primaryContainer = Color(0xFF1D2B3D), onPrimaryContainer = Color(0xFFD6E3F4),
        secondaryContainer = Color(0xFF3B4858), onSecondaryContainer = Color(0xFFD7E3F7),
        tertiaryContainer = Color(0xFF33425A), onTertiaryContainer = Color(0xFFD7E3F7),
        surface = Color(0xFF101418), onSurface = Color(0xFFE1E2E8),
        surfaceVariant = Color(0xFF1D2024), onSurfaceVariant = Color(0xFFC2C7CF),
        outline = Color(0xFF8C9199), outlineVariant = Color(0xFF42474E),
        error = Color(0xFFFFB4AB),
    ) else lightColorScheme(
        primary = Color(0xFF0061A4), onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD1E4FF), onPrimaryContainer = Color(0xFF001D36),
        secondaryContainer = Color(0xFFD7E3F7), onSecondaryContainer = Color(0xFF101C2B),
        tertiaryContainer = Color(0xFFFFFFFF), onTertiaryContainer = Color(0xFF001D36),
        surface = Color(0xFFF8F9FF), onSurface = Color(0xFF191C20),
        surfaceVariant = Color(0xFFECEEF4), onSurfaceVariant = Color(0xFF42474E),
        outline = Color(0xFF72777F), outlineVariant = Color(0xFFC2C7CF),
        error = Color(0xFFBA1A1A),
    )
    val view = LocalView.current
    SideEffect {
        val act = view.context as? android.app.Activity ?: return@SideEffect
        WindowCompat.getInsetsController(act.window, view).isAppearanceLightStatusBars = !dark
    }
    MaterialTheme(colorScheme = cs, content = content)
}

class MainActivity : ComponentActivity() {
    private var autoAddr: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // enableEdgeToEdge 必须在 super.onCreate 之后：它要读已 attached 的 window
        enableEdgeToEdge()
        autoAddr = intent?.getStringExtra("addr")
        setContent { HaloTheme { App(autoAddr) } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val a = intent.getStringExtra("addr")
        if (!a.isNullOrBlank()) {
            autoAddr = a
            recreate()
        }
    }
}

private enum class Screen { Home, More }

@Composable
private fun App(autoAddr: String?) {
    val ctx = LocalContext.current
    val ble = remember { HaloBle(ctx) }
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    var showEq by rememberSaveable { mutableStateOf(false) }
    val eqGains = remember { mutableStateListOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0) }
    val perm = rememberBlePermission()

    LaunchedEffect(Unit) {
        var a0 = autoAddr
        if (a0.isNullOrBlank()) a0 = ble.savedAddr()
        val a = a0
        if (a.isNullOrBlank()) return@LaunchedEffect
        val now = System.currentTimeMillis()
        if (now - lastAuto < 15000L) return@LaunchedEffect
        // 没授权就绝不碰蓝牙 —— 清数据后必然走到这里，这是闪退的第二道闸
        if (!blePermissionsGranted(ctx)) return@LaunchedEffect
        lastAuto = now
        kotlinx.coroutines.delay(400)
        if (a == "auto") ble.autoScanAndConnect() else ble.connectAddress(a)
    }

    // 浮层打开时，返回键先关浮层（优先级高于页面）
    BackHandler(enabled = showEq) { showEq = false }

    val cs = MaterialTheme.colorScheme

    Box(Modifier.fillMaxSize().background(cs.surface)) {
        Scaffold(
            containerColor = cs.surface,
            bottomBar = {
                AppNavBar(screen) { screen = it }
            }
        ) { pad ->
            // 两个 tab 之间是左右平移：新页从侧边整屏推进，旧页同步整屏退出。
            // 只做位移、不做 alpha —— 淡出会露底色（闪白/黑），alpha<1 会让两页透在一起。
            // 方向按 tab 序号算，往「更多」去是从右进，回「主页」是从左进。
            AnimatedContent(
                targetState = screen,
                transitionSpec = {
                    val dir = if (targetState.ordinal > initialState.ordinal) 1 else -1
                    val spec = tween<IntOffset>(320, easing = EaseM3)
                    (
                        slideInHorizontally(spec) { w -> dir * w }
                            togetherWith
                            slideOutHorizontally(spec) { w -> -dir * w }
                        ).using(SizeTransform(clip = false))
                },
                label = "screen"
            ) { s ->
                Box(Modifier.fillMaxSize().background(cs.surface)) {
                    when (s) {
                        Screen.Home -> HomeScreen(
                            ble, perm, pad,
                            onOpenEq = { showEq = true }
                        )
                        Screen.More -> DevScreen(ble, pad)
                    }
                }
            }
        }

        // 音效浮层盖在 Scaffold 之上（连底部导航一起盖住）
        EqOverlay(
            visible = showEq,
            ble = ble,
            gains = eqGains,
            onDismiss = { showEq = false }
        )
    }
}

// ============================== 底部导航 ==============================

@Composable
private fun AppNavBar(screen: Screen, onSelect: (Screen) -> Unit) {
    val cs = MaterialTheme.colorScheme
    NavigationBar(containerColor = cs.surfaceVariant) {
        NavigationBarItem(
            selected = screen == Screen.Home,
            onClick = { onSelect(Screen.Home) },
            icon = { Icon(Icons.Filled.Headphones, null) },
            label = { Text("首页") },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = cs.primary, selectedTextColor = cs.primary,
                indicatorColor = cs.secondaryContainer,
                unselectedIconColor = cs.onSurfaceVariant, unselectedTextColor = cs.onSurfaceVariant,
            )
        )
        NavigationBarItem(
            selected = screen == Screen.More,
            onClick = { onSelect(Screen.More) },
            icon = { Icon(Icons.Filled.Apps, null) },
            label = { Text("更多") },
            colors = NavigationBarItemDefaults.colors(
                selectedIconColor = cs.primary, selectedTextColor = cs.primary,
                indicatorColor = cs.secondaryContainer,
                unselectedIconColor = cs.onSurfaceVariant, unselectedTextColor = cs.onSurfaceVariant,
            )
        )
    }
}

// ============================== 首页 ==============================

@Composable
private fun HomeScreen(
    ble: HaloBle, perm: BlePermController, pad: PaddingValues, onOpenEq: () -> Unit
) {
    var showScan by remember { mutableStateOf(false) }
    // 连上就自动收起弹窗
    LaunchedEffect(ble.phase) {
        if (ble.phase == HaloBle.Phase.Ready) showScan = false
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(pad)
            .padding(horizontal = 16.dp)
    ) {
        // ---- 标题区（钉死，整页不滚动） ----
        Spacer(Modifier.height(10.dp))
        Text(
            // 产品名优先：档案 displayName > 蓝牙广播名 > 自报型号（可能是 SoC 代号）
            ble.title,
            fontSize = 24.sp, lineHeight = 32.sp,
            fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(top = 6.dp)
        ) {
            Box(
                Modifier.size(8.dp).clip(CircleShape).background(
                    when (ble.phase) {
                        HaloBle.Phase.Ready -> MaterialTheme.colorScheme.primary
                        HaloBle.Phase.Connecting, HaloBle.Phase.Scanning -> OkGreen
                        else -> MaterialTheme.colorScheme.outlineVariant
                    }
                )
            )
            Spacer(Modifier.width(8.dp))
            Text(
                when (ble.phase) {
                    HaloBle.Phase.Ready -> "已连接 · MTU ${ble.mtu}"
                    HaloBle.Phase.Connecting -> "连接中"
                    HaloBle.Phase.Scanning -> "扫描中"
                    else -> "未连接"
                },
                fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            if (ble.phase == HaloBle.Phase.Ready) {
                Text(
                    "断开",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.clickable { ble.disconnect() }.padding(4.dp)
                )
            } else {
                Text(
                    "连接",
                    fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = .12f))
                        .clickable { showScan = true }
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }

        // 连接 UI 收进弹窗，首页不再为"未连接"占位
        if (showScan) ScanSheet(ble, perm, onClose = { showScan = false })

        // ---- 角色图 + HUD ----
        Spacer(Modifier.height(10.dp))
        HeroCard(ble)

        // ---- 模式卡 ----
        Spacer(Modifier.height(14.dp))
        ModeCard(ble)

        // ---- 功能列表 ----
        Spacer(Modifier.height(16.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column {
                ListRow(
                    icon = { Icon(Icons.Filled.Tune, null, modifier = Modifier.size(21.dp)) },
                    title = "音效", sub = "10 段均衡器 · 重低音",
                    onClick = onOpenEq
                )
                Divider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
                ListRow(
                    icon = { Icon(Icons.Filled.SportsEsports, null, modifier = Modifier.size(21.dp)) },
                    title = "游戏模式", sub = "低延迟模式",
                    trailing = {
                        Switch(checked = ble.gameOn, onCheckedChange = { ble.setGame(it) })
                    }
                )
            }
        }

        Spacer(Modifier.weight(1f))
        Text(
            "通透仅中档可用 · 充电仓电量固件不支持",
            fontSize = 12.sp, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .85f),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun HeroCard(ble: HaloBle) {
    val cs = MaterialTheme.colorScheme
    // 模拟器没有真耳机，未连接时注入示例电量，便于调试 HUD 排版（真机不受影响）
    val demoL = if (DEMO_UNLINKED && ble.batLeft < 0) 76 else ble.batLeft
    val demoR = if (DEMO_UNLINKED && ble.batRight < 0) 58 else ble.batRight
    Box(Modifier.fillMaxWidth().height(238.dp)) {
        Crossfade(
            targetState = ble.ancMode,
            animationSpec = tween(380),
            label = "hero"
        ) { m ->
            val res = when (m) {
                1 -> R.drawable.hero_anc
                2 -> R.drawable.hero_trans
                else -> R.drawable.hero_off
            }
            Image(
                painter = painterResource(res),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                alignment = Alignment.BottomCenter,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 10.dp)
            )
        }

        // HUD：左上角 L/R 电量（纯文字 + 迷你电池图标）
        Column(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = 10.dp, top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            HudRow("L", demoL, cs)
            HudRow("R", demoR, cs)
        }
    }
}

@Composable
private fun HudRow(k: String, pct: Int, cs: ColorScheme) {
    val glow = cs.surface
    val base = TextStyle(
        fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.2.sp,
        color = cs.onSurface,
        shadow = Shadow(color = glow.copy(alpha = .92f), offset = Offset.Zero, blurRadius = 5f)
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        // 1) 电池图标（纯图形）
        MiniBattery(pct, fg = cs.onSurface, fill = if (pct in 1..19) cs.error else cs.primary)
        Spacer(Modifier.width(5.dp))
        // 2) 左右标识
        Text(k, style = base.copy(color = cs.onSurface.copy(alpha = .78f), letterSpacing = 0.6.sp))
        Spacer(Modifier.width(3.dp))
        // 3) 百分比
        Text(if (pct < 0) "--" else "$pct", style = base)
        Text("%", style = base.copy(fontSize = 8.5.sp, color = cs.onSurface.copy(alpha = .7f)))
    }
}

/** 迷你电池：外壳描边 + 内腔 + 电量填充 + 极点。字母与百分比由 HudRow 排版 */
@Composable
private fun MiniBattery(pct: Int, fg: Color, fill: Color) {
    val line = fg.copy(alpha = .78f)
    Canvas(Modifier.size(width = 24.dp, height = 12.dp)) {
        val b = 1.2.dp.toPx()
        val bodyW = 20.dp.toPx()
        val rOuter = androidx.compose.ui.geometry.CornerRadius(3.2.dp.toPx(), 3.2.dp.toPx())
        val rInner = androidx.compose.ui.geometry.CornerRadius(2.dp.toPx(), 2.dp.toPx())
        // 内腔（轨道）
        drawRoundRect(
            color = fg.copy(alpha = .18f), topLeft = Offset(b, b),
            size = Size(bodyW - 2 * b, size.height - 2 * b), cornerRadius = rInner
        )
        // 电量填充（由左向右）
        val pctSafe = pct.coerceIn(0, 100)
        if (pctSafe > 0) {
            val innerW = bodyW - 2 * b
            drawRoundRect(
                color = fill, topLeft = Offset(b, b),
                size = Size(innerW * pctSafe / 100f, size.height - 2 * b), cornerRadius = rInner
            )
        }
        // 外壳描边
        drawRoundRect(
            color = line, topLeft = Offset.Zero, size = Size(bodyW, size.height),
            cornerRadius = rOuter, style = Stroke(b)
        )
        // 极点
        drawRoundRect(
            color = line, topLeft = Offset(bodyW + 0.8.dp.toPx(), size.height * .28f),
            size = Size(2.dp.toPx(), size.height * .44f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(1.dp.toPx(), 1.dp.toPx())
        )
    }
}

// ============================== 模式卡 ==============================

private val EaseM3 = CubicBezierEasing(0.4f, 0f, 0.2f, 1f)

/**
 * 模式分段控件。
 * 关键点：
 *  1. 指示块位移走 graphicsLayer.translationX（draw 阶段），动画期间不触发 remeasure/relayout；
 *  2. 用 animateFloatAsState 而非手动 Animatable —— 它的初值就是首次组合时的目标值，
 *     从别的页面切回来（内容重建）会直接落在当前模式位置，不会先闪一帧「关闭」再滑过去。
 */
@Composable
private fun ModeSeg(ancMode: Int, onSet: (Int) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val idx = when (ancMode) { 0 -> 0; 2 -> 1; else -> 2 }
    val dark = isSystemInDarkTheme()
    val thumb = if (dark) Color(0xFFCFE4FF).copy(alpha = .15f) else cs.surface
    val elev = if (dark) 0.dp else 3.dp
    val density = LocalDensity.current

    BoxWithConstraints(Modifier.padding(horizontal = 12.dp)) {
        // 三段等分，宽度直接用 maxWidth/3 —— 与 weight(1f) 完全等价，且不用猜测量时序
        val segW = maxWidth / 3
        val animX by animateFloatAsState(
            targetValue = with(density) { (segW * idx).toPx() },
            animationSpec = tween(300, easing = EaseM3),
            label = "modeX"
        )

        // 滑动指示块（底层）：位移走 graphicsLayer，只重绘不重排
        Box(
            Modifier
                .graphicsLayer { translationX = animX }
                .width(segW)
                .height(56.dp)
                .shadow(elev, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(thumb)
        )

        Row(Modifier.height(56.dp)) {
            listOf("关闭" to 0, "通透" to 2, "降噪" to 1).forEach { (label, mode) ->
                val i = when (mode) { 0 -> 0; 2 -> 1; else -> 2 }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    ModeBtn(
                        label = label, mode = mode, selected = idx == i,
                        modifier = Modifier.fillMaxSize()
                    ) { onSet(mode) }
                }
            }
        }
    }
}

@Composable
private fun ModeCard(ble: HaloBle) {
    val cs = MaterialTheme.colorScheme
    // 模拟器没有真耳机：未连接时按"降噪"展示，好看到强度行
    val ancMode = if (DEMO_UNLINKED && ble.ancMode < 0) 1 else ble.ancMode
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = cs.primaryContainer,
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(vertical = 6.dp)) {
            ModeSeg(ancMode) { ble.setAnc(it) }

            if (ancMode == 1) {
                val dark = isSystemInDarkTheme()
                // 选中胶囊与大滑块同一套材质：浅色纯白、深色浅蓝叠加，保证浅色下也能看清
                val selBg = if (dark) Color(0xFFCFE4FF).copy(alpha = .2f) else cs.surface
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    Text(
                        "强度", fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        color = cs.onPrimaryContainer.copy(alpha = .9f)
                    )
                    Spacer(Modifier.width(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("弱" to 1, "中" to 2, "强" to 3).forEach { (n, lv) ->
                            val sel = ble.ancLevel == lv
                            Text(
                                n, fontSize = 13.sp,
                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                                color = if (sel) cs.primary else cs.onPrimaryContainer.copy(alpha = .82f),
                                modifier = Modifier
                                    // clip 必须在 clickable 之前：否则点击波纹按矩形绘制、压出方块
                                    .clip(RoundedCornerShape(999.dp))
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null
                                    ) { ble.setAnc(1, lv) }
                                    .background(if (sel) selBg else Color.Transparent)
                                    .heightIn(min = 30.dp)
                                    .padding(horizontal = 16.dp, vertical = 7.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeBtn(label: String, mode: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tint by animateColorAsState(
        targetValue = if (selected) cs.primary else cs.onPrimaryContainer.copy(alpha = .62f),
        animationSpec = tween(300, easing = EaseM3), label = "modeTint"
    )
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onClick() }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically)
    ) {
        ModeIcon(mode, tint)
        Text(
            label, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = tint
        )
    }
}

/** iOS 聆听模式风：耳机柄三态 —— 关闭=空心 · 通透=空心+声波弧 · 降噪=实心 */
@Composable
private fun ModeIcon(mode: Int, color: Color) {
    Canvas(Modifier.size(24.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val t = 2.dp.toPx()
        val headY = cy - 3.dp.toPx()
        // 声波弧（通透）：头右侧两条同心弧
        if (mode == 2) {
            val r1 = 10.dp.toPx(); val r2 = 13.5f.dp.toPx()
            drawArc(
                color, startAngle = -48f, sweepAngle = 96f, useCenter = false,
                topLeft = Offset(cx - r1, headY - r1), size = Size(r1 * 2, r1 * 2),
                style = Stroke(t, cap = StrokeCap.Round)
            )
            drawArc(
                color, startAngle = -48f, sweepAngle = 96f, useCenter = false,
                topLeft = Offset(cx - r2, headY - r2), size = Size(r2 * 2, r2 * 2),
                style = Stroke(t, cap = StrokeCap.Round)
            )
        }
        // 耳机柄：斜 35° 圆角条
        rotate(-32f, pivot = Offset(cx, cy)) {
            val w = 4.6.dp.toPx(); val len = 11.dp.toPx()
            val topLeft = Offset(cx - w / 2f, cy - 1.dp.toPx())
            if (mode == 1) {
                drawRoundRect(
                    color, topLeft = topLeft, size = Size(w, len),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w / 2f, w / 2f)
                )
            } else {
                drawRoundRect(
                    color, topLeft = topLeft, size = Size(w, len),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w / 2f, w / 2f),
                    style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        // 圆头：降噪实心（堵住），其余空心
        if (mode == 1) {
            drawCircle(color, radius = 6.4.dp.toPx(), center = Offset(cx, headY))
        } else {
            drawCircle(color, radius = 5.6.dp.toPx(), center = Offset(cx, headY),
                style = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}

// ============================== 列表卡 ==============================

@Composable
private fun InfoRow(label: String, value: String, mono: Boolean = true, last: Boolean = false) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontSize = 13.5.sp, color = cs.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(
            value, fontSize = 12.5.sp, maxLines = 1,
            fontFamily = if (mono) FontFamily.Monospace else null,
            color = cs.onSurface
        )
    }
    if (!last) Divider(color = cs.outlineVariant.copy(alpha = .6f), thickness = 1.dp)
}

@Composable
private fun ListRow(
    icon: @Composable () -> Unit,
    title: String,
    sub: String,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .clickable(enabled = onClick != null) { onClick?.invoke() }
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(cs.secondaryContainer),
            contentAlignment = Alignment.Center
        ) { icon() }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, lineHeight = 24.sp, color = cs.onSurface)
            Text(sub, fontSize = 13.sp, lineHeight = 19.sp, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 1.dp))
        }
        trailing?.invoke()
    }
}

// ============================== 开发者页 ==============================

@Composable
private fun DevScreen(ble: HaloBle, pad: PaddingValues) {
    val cs = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    var input by remember { mutableStateOf("FF 03 0C 01 62") }
    var showGatt by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(pad)
    ) {
        // ---- 标题：固定不动（连接状态由下方设备信息卡承担，顶部不再重复一行） ----
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(10.dp))
            Text("更多", fontSize = 24.sp, lineHeight = 32.sp,
                fontWeight = FontWeight.Bold, color = cs.onSurface)
            Spacer(Modifier.height(16.dp))
        }
        // ---- 以下内容可滚动 ----
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {

        // 设备信息（从首页迁过来）
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceVariant,
            border = BorderStroke(1.dp, cs.outlineVariant)
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
                Text(
                    "设备信息", fontSize = 12.sp, fontWeight = FontWeight.Medium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
                InfoRow("固件版本", ble.fwVer.ifEmpty { "—" })
                InfoRow("蓝牙地址", ble.savedAddr().ifEmpty { "—" })
                InfoRow("连接参数", if (ble.phase == HaloBle.Phase.Ready) "MTU ${ble.mtu}" else "未连接")
                InfoRow("GATT", "${ble.gattRows.size} 个特征")
                InfoRow("协议", "QCY / WuQi", last = true)
            }
        }

        // 适配新机型：一键导出诊断信息，给别人提 Issue 用
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceVariant,
            border = BorderStroke(1.dp, cs.outlineVariant)
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text("耳机型号不在支持列表？", fontSize = 15.sp, fontWeight = FontWeight.Medium,
                    color = cs.onSurface)
                Spacer(Modifier.height(6.dp))
                Text(
                    "连上耳机后复制下面这份诊断信息，连同品牌和具体型号发到 GitHub Issue，" +
                        "就能加一份档案适配。导出的内容不含蓝牙 MAC 地址。",
                    fontSize = 12.sp, color = cs.onSurfaceVariant
                )
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = {
                        clipboard.setText(AnnotatedString(ble.exportDiagnostic()))
                        copied = true
                    },
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Text(if (copied) "已复制到剪贴板 ✓" else "复制诊断信息")
                }
            }
        }

        // GATT
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceVariant,
            border = BorderStroke(1.dp, cs.outlineVariant)
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().clickable { showGatt = !showGatt }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("GATT 特征 · ${ble.gattRows.size} 行", fontSize = 15.sp, color = cs.onSurface,
                        modifier = Modifier.weight(1f))
                    Text(if (showGatt) "收起" else "展开", fontSize = 12.sp, color = cs.primary)
                }
                if (showGatt) {
                    ble.gattRows.forEach { r ->
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp)) {
                            Text(shortUuid(r.char), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace, color = cs.onSurface)
                            Text("svc ${shortUuid(r.service)}  ${r.props}", fontSize = 10.5.sp,
                                fontFamily = FontFamily.Monospace, color = cs.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        // 命令台
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceVariant,
            border = BorderStroke(1.dp, cs.outlineVariant)
        ) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        singleLine = true,
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.5.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = cs.primary,
                            unfocusedBorderColor = cs.outlineVariant,
                            unfocusedContainerColor = cs.surface, focusedContainerColor = cs.surface,
                        ),
                        modifier = Modifier.weight(1f).height(52.dp)
                    )
                    Button(
                        onClick = { ble.sendRaw(input) },
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier.height(52.dp)
                    ) { Text("发送") }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("握手" to 0x01, "读状态" to 0x02, "信息" to 0x07, "电量" to 0x31).forEach { (nm, c) ->
                        QuickChip(nm) { ble.sendCmd(c) }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    QuickChip("刷新全部") { ble.refreshAll() }
                    QuickChip("读特征") { ble.dumpChars() }
                    QuickChip("清日志", danger = true) { ble.logs.clear() }
                }
            }
        }

        // 日志
        Spacer(Modifier.height(14.dp))
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = cs.surfaceVariant,
            border = BorderStroke(1.dp, cs.outlineVariant)
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 320.dp)
                    .padding(14.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                ble.logs.forEach { l ->
                    Text(
                        "${l.time}  ${l.text}",
                        color = when (l.kind) {
                            0 -> MaterialTheme.colorScheme.primary
                            1 -> OkGreen
                            3 -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontSize = 10.5.sp, fontFamily = FontFamily.Monospace
                    )
                }
                if (ble.logs.isEmpty()) {
                    Text("暂无日志", fontSize = 11.sp, color = cs.onSurfaceVariant.copy(alpha = .6f))
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun QuickChip(label: String, danger: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Text(
        label,
        fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp,
        color = if (danger) cs.error else cs.onSecondaryContainer,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable { onClick() }
            .background(
                if (danger) cs.error.copy(alpha = .16f) else cs.secondaryContainer.copy(alpha = .85f)
            )
            .padding(horizontal = 13.dp, vertical = 7.dp)
    )
}

private fun shortUuid(u: String): String =
    if (u.length > 8) u.substring(4, 8).lowercase() else u
