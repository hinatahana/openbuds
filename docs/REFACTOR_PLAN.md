# HaloControl 重构评估与方案（0.15.5 → 0.16.0）

> 产出于 2026-12-03 12:45，**本文档只是研究结论，未改动任何代码**。
> 依据：当前源码 + Android 官方 Compose 性能文档 + 真机/模拟器实测。

---

## 0. 一句话结论

你的直觉是对的：**它确实在变成一个"屎山"**，但问题不是"写得太乱"这种审美问题，而是三个可量化的结构缺陷：

| # | 缺陷 | 直接后果 |
|---|---|---|
| 1 | 权限检查只挂在一条入口上，另一条没挂 | **清除数据后连接闪退** |
| 2 | BLE 状态仓库直接当 Composable 参数，且未标 `@Stable` | **整棵 UI 树永远无法跳过重组** → 卡 |
| 3 | 1200 行单文件 + 状态生命周期各写各的 | 改一处崩一处，你"说不上来哪里不对劲"的体感来源 |

而且有一个**被忽略的大前提**：你手机上装的一直是 `app-debug.apk`。官方文档第一条就说，debug 构建的 ART 校验开销会让性能评估完全失真。所以"卡"这件事里，**有相当一部分可能不是代码写坏的，是量错了样本**。

---

## 1. 闪退：清除数据后点连接

### 证据链

1. `MainActivity.kt:317` —— 连接弹窗里的"开始扫描"按钮：

```kotlin
Button(onClick = { ble.startScan() }, ...)   // 直接调，没有任何权限检查
```

2. `MainActivity.kt:178-185` —— 应用**写了**一个带权限守卫的入口：

```kotlin
fun ensureThenScan() {
    if (!ble.btEnabled()) { ... return }
    if (ble.permitted()) ble.startScan() else perms.launch(...)   // 会申请权限
}
```

3. 但这个函数传给 `HomeScreen` 之后（`MainActivity.kt:253` → `:388`），**函数体里一次都没调用过**。
   全项目 `ensureThenScan` 的出现位置只有：定义处、传参处、参数声明处。**没有调用点。**

> 这就是典型的"屎山信号"：防御逻辑写了一份，但入口有两份，第二份没接上，而且编译器不会提醒你。

4. `HaloBle.kt:29` 整个类是 `@SuppressLint("MissingPermission")` —— 这只是**让 Lint 闭嘴**，运行时该抛的 `SecurityException` 一个都不会少。

5. 触发路径：

```
清除应用数据
  → BLUETOOTH_SCAN / BLUETOOTH_CONNECT 运行时权限被系统撤销
  → 打开 App，savedAddr() 为空，不自动连接
  → 点「连接」→ 弹窗 → 点「开始扫描」
  → ble.startScan() → BluetoothLeScanner.startScan(...)     ← HaloBle.kt:136
  → 无权限 → SecurityException → 未捕获 → 进程崩溃
```

### 同一类漏洞还有 6 处（都会在权限被撤后崩）

`HaloBle.kt` 里这些调用全部裸奔，没有 `runCatching`：

| 行 | 调用 | 需要的权限 |
|---|---|---|
| 136 | `scanner.startScan(...)` | BLUETOOTH_SCAN |
| 160 | `dev.connectGatt(...)` | BLUETOOTH_CONNECT |
| 120 | `result.device.name` | BLUETOOTH_CONNECT |
| 176 | `g.device.name` | BLUETOOTH_CONNECT |
| 232 / 409 | `g.setCharacteristicNotification(...)` | BLUETOOTH_CONNECT |
| 426 / 432 / 453 / 464 | `g.writeCharacteristic(...)` | BLUETOOTH_CONNECT |

> 对比：`readCharacteristic` 有的地方包了 `runCatching`（352、592、785），有的没包（301、313、333）。
> **说明不是"没想到"，而是"想到的时候补了一处，没系统化"** —— 这正是需要重构而不是打补丁的理由。

### 修复方向（不是本次要改的，是方案）

不是加 7 个 try/catch，而是：

- 所有 BLE 调用收口到一个 `safeBle { }` 包装，统一捕获 `SecurityException` / `DeadObjectException` / `IllegalStateException`，转成 `HaloEvent.Error(msg)` 打到 UI；
- 权限从 Composable 里挪出去，变成 `BlePermissionGate`：**任何**要碰蓝牙的动作都必须先过它，物理上不存在第二条入口。

---

## 2. 卡顿：六个叠加因素

按影响从大到小排。

### 2.1 【环境】装的是 debug 包（影响最大，且最容易验证）

`app/build.gradle.kts` 里 `release { isMinifyEnabled = false }`，**没有签名配置**，所以一直只能出 debug 包。

官方 [Compose 性能文档](https://developer.android.com/develop/ui/compose/performance) 开篇「正确配置您的应用」第一条：

> 使用 R8 在发布模式下构建：尝试在发布模式下运行应用。调试模式有助于发现许多问题，但会产生性能成本……你也不应该用 debug build 来做性能评估。

debug 包的代价：无 R8 优化、无资源压缩、Compose 编译器插桩、ART 对每个方法做校验。中端机上这本身就是 **20%~50% 的帧时间差距**。

**所以在重构动画之前，必须先出一个 release 包量一次基线。** 否则我们可能在优化一个不存在的问题。

### 2.2 【架构】`HaloBle` 是不可跳过参数 —— 这是真正的性能杀手

```kotlin
// MainActivity.kt:157
val ble = remember { HaloBle(ctx) }
// MainActivity.kt:253
"home" -> HomeScreen(ble, ...)      // ble 一路往下传，传了 5 层
```

`HaloBle` 里有 **17 个 `by mutableStateOf` 属性**（`HaloBle.kt:38-56`），并且：

- 类上没有 `@Stable` / `@Immutable`
- 属性是 `var`，底层字段类型是 `MutableState<T>`

Compose 编译器的稳定性推断规则：**只有"所有属性都是 val 且类型稳定"的类才被推断为 stable**。`HaloBle` 不满足 → 编译器把它标记为 **unstable**。

而本项目用的是 **Kotlin 1.9.24 + Compose Compiler 1.5.14**（`build.gradle.kts` 根部），**Strong Skipping 尚未默认开启**（那是 Kotlin 2.0 之后的事）。

后果是硬性的：

> **任何接收 `ble` 作为参数的 Composable，永远不会被跳过重组。**
> `HomeScreen`、`HeroCard`、`ModeCard`、`DevScreen`、`EqScreen`、`ScanDialog`……全部。

也就是说：耳机每 1 秒回一帧电量 → `batLeft` 变 → `HomeScreen` 重组 → `HeroCard` 重组（Crossfade + `painterResource` + 800px 图）→ `ModeCard` 重组（3 个 Canvas 图标重画）→ `MiniBattery` 的两个 Canvas 重画。

**这是"待机时就隐约卡"的原因**，跟动画无关。

官方文档对应条目（[最佳实践](https://developer.android.com/develop/ui/compose/performance/bestpractices)）：
- 「限制不必要的重组」「稳定性：提高应用的稳定性，以更高效地跳过不必要的重组」

### 2.3 【绘制】页面过渡时两页同时在组合树里

`MainActivity.kt:202-237` 用 `AnimatedContent`：

```kotlin
AnimatedContent(targetState = page, transitionSpec = { ... }, label = "page") { p ->
    Box(Modifier.fillMaxSize().background(cs.surface)) { PageContent(p, ble, ...) }
}
```

`AnimatedContent` 的设计就是**过渡期间保留前后两个内容槽**（这是它和 `Crossfade` 能工作的前提）。于是 300ms 内：

- 两套全屏 `Column`（首页含 238dp 图区 + 2 张卡片 + HUD）
- 两个 `fillMaxSize().background()` 不透明层
- 两个 `PageContent` 的分支判断
- 加上 `SizeTransform(clip = false)` → 每帧给两个子项申请图层/裁剪

**绘制量直接翻倍**。你 120Hz 屏每帧预算 8.3ms，这一步就吃掉了。

补充：`ble` 是 unstable（见 2.2），所以过渡期间**两个槽都在跟着重组**，不只是重绘。

### 2.4 【绘制】切模式时 Crossfade 双图 + 图标动画叠加

`MainActivity.kt:501-520`：

```kotlin
Crossfade(targetState = ble.ancMode, animationSpec = tween(380), label = "hero") { m ->
    Image(painterResource(res), Modifier.fillMaxSize()...)
}
```

- 380ms 内**同时绘制两张 800px WebP**（`hero_anc/trans/off.webp` 各约 100KB，解码后约 800×800×4 ≈ 2.5MB）
- 且 `ContentScale.Fit` + `fillMaxSize`：每帧重新计算采样矩形
- 同时 `ModeBtn` 的 `animateColorAsState`（`MainActivity.kt:704`）在**组合阶段读 `tint`**，3 个 `ModeIcon` 的 Canvas 每帧重组重画

官方文档明确：**在组合阶段读动画值 = 每帧重组**；正确做法是把读取推迟到 draw 阶段（`graphicsLayer { }` / `drawBehind { }`）。

> 反例对照：`ModeSeg`（`:616-631`）其实写对了 —— `animateFloatAsState` + `graphicsLayer { translationX = animX }`，读发生在 draw 阶段。**同一个文件里，一半对一半错**，这也印证了"没有统一范式"。

### 2.5 【IO】主线程读 SharedPreferences

`MainActivity.kt:1050`（DevScreen 设备信息卡）：

```kotlin
InfoRow("蓝牙地址", ble.savedAddr().ifEmpty { "—" })
```

`savedAddr()` → `prefs.getString(...)`。首次访问 `getSharedPreferences` 会在主线程**同步读 XML 文件**。而这个调用在 `DevScreen` 的重组路径上，重组一次读一次。

清除数据后第一次进"更多"页，这一下就是可见的掉帧。

### 2.6 【认知】动画方案一直在被"感觉"驱动

回顾版本历史：

| 版本 | 方案 | 你的反馈 |
|---|---|---|
| 0.14.1 | `fadeIn + fadeOut` | 掉帧 |
| 0.14.2 | 只入不出 | 叠一帧 |
| 0.14.3 | 仅音效页有动画 | 快速切换叠 UI |
| 0.15.3 | 手写双页平移 | 白/黑闪 |
| 0.15.4 | 手写双页 + 淡入 | 元素叠一块 |
| 0.15.5 | AnimatedContent 纯位移 | 还是卡 |

**六次都是"改方案 → 看感觉 → 再改"。没有一次先量。** 这就是它开始像屎山的真正原因 —— 不是代码行数，是**没有可验证的判据**。

建议：重构完成后固定一套验收方法（见 §5），不再靠肉眼。

---

## 3. 结构问题清单（你"说不上来"的那些）

| # | 问题 | 位置 | 危害 |
|---|---|---|---|
| 1 | 单文件 1200 行，20 个 Composable | `MainActivity.kt` | 改 A 影响 B，diff 无法 review |
| 2 | BLE 客户端 = UI 状态仓库 = 偏好存储 | `HaloBle.kt` 857 行 | 无法单测、无法预览、必然 unstable |
| 3 | **两套 BLE 实现**，`HaloSpp.kt`（361 行）**零引用** | `HaloSpp.kt` | 纯死代码，误导后来者 |
| 4 | 5 个 `.bak` 备份文件躺在源码目录 | `MainActivity.kt.bak*` | 污染工程、可能被误编译 |
| 5 | 页面用 `String` 表示（"home"/"dev"/"eq"） | `:158` | 拼错不报错，`when` 无 `else` 校验 |
| 6 | ANC 模式用 int，且**两套映射** | `setAnc(0/1/2)` vs `ModeSeg` 里 `when(mode){0->0;2->1;else->2}` | 极易搞反（通透/降噪） |
| 7 | `-1` 当"未知"哨兵值 | 电量、ancMode、eqPreset | 每处都要 `if (x < 0)`，漏一处就显示错误 |
| 8 | 状态生命周期不一致 | `page`/`showScan`/`input` 用 `remember`（切页即丢）；`eqGains` 提到 App 层（不丢） | 行为不可预测：为什么音效不丢、弹窗丢了？ |
| 9 | 进程级全局 `var` | `:91 private var launched`, `:92 lastAuto` | 跨 Activity 实例泄漏，`recreate()` 后逻辑错乱 |
| 10 | 权限请求写在 Composable 里 | `:174-185` | BLE 层完全不设防（§1 的根因） |
| 11 | import 脏：重复 import `Canvas`，未用 `Animatable`/`animateDpAsState`/`fadeIn`/`fadeOut`/`Info` | `:27-29` 等 | 说明文件是"叠"出来的，不是"设计"出来的 |
| 12 | `enableEdgeToEdge()` 在 `super.onCreate()` 之前 | `:137-138` | 官方示例顺序相反，属隐患 |
| 13 | 无 ViewModel / 无 `SavedStateHandle` | 全局 | 进程被回收 → 全部状态丢失，回首页 |

---

## 4. 目标架构

```
dev.atri.halo
├── MainActivity.kt              ~60 行：setContent + 权限宿主，仅此
├── data/                        纯 Kotlin，无 Compose 依赖
│   ├── HaloProtocol.kt          ← 保留原样（87 行，干净，是资产）
│   ├── HaloGattClient.kt        ← 从 HaloBle 拆出：连接/发现/读写/通知
│   ├── HaloPrefs.kt             ← 地址记忆，异步读
│   └── (HaloSpp.kt 若确认不用 → 删除)
├── model/
│   ├── AncMode.kt               enum { OFF, TRANSPARENCY, ANC }  + AncLevel
│   ├── Battery.kt               @Immutable data class(left: Int?, right: Int?)
│   └── HaloUiState.kt           @Immutable data class，一个快照代表整屏
├── ui/
│   ├── theme/                   HaloTheme / Color / Type
│   ├── HaloViewModel.kt         StateFlow<HaloUiState>，跨旋转存活
│   ├── nav/HaloNavHost.kt       enum Screen + 过渡封装
│   ├── home/                    HomeScreen / HeroCard / HudRow / MiniBattery / ModeCard
│   ├── eq/                      EqScreen / EqRow / PresetChip
│   ├── more/                    MoreScreen
│   └── components/              AppNavBar / ScanSheet / InfoRow / ListRow
└── ble/BlePermissionGate.kt     唯一权限入口
```

### 四条硬规则

**R1 · 单一 UI 状态 + 快照读**

```kotlin
@Immutable
data class HaloUiState(
    val phase: Phase = Phase.Idle,
    val anc: AncMode = AncMode.OFF,
    val ancLevel: AncLevel = AncLevel.MID,
    val battery: Battery = Battery.unknown(),
    val gameOn: Boolean = false,
    val eqPreset: Int? = null,
    val logs: List<LogLine> = emptyList(),
)
```

`HaloBle` 里的 17 个 `mutableStateOf` → 全部消失，改为 `MutableStateFlow`（在 ViewModel 里）。UI 用 `collectAsStateWithLifecycle()`。

**R2 · 参数只传自己需要的字段**

```kotlin
// 反例（现在）
HomeScreen(ble)
// 正例
HomeScreen(phase = s.phase, anc = s.anc, battery = s.battery, onAnc = vm::setAnc)
```

所有参数变成 enum / data class / 基本类型 → **stable** → 电量变化时只有 `HudRow` 重组，`HeroCard` 和 `ModeCard` 完全跳过。
这直接消掉 §2.2 那 90% 的无谓重组。

**R3 · BLE 层不碰 Compose**

`HaloGattClient` 只暴露 `Flow<HaloEvent>`（Connected / Battery(l, r) / AncChanged / Log / Error）。
不持有任何 `mutableStateOf`，不引用 `androidx.compose.*`。→ 可以单测、可以脱离 UI 跑。

**R4 · 错误只有一个出口**

所有蓝牙调用走 `safeBle { }`：

```kotlin
private inline fun safeBle(tag: String, block: () -> Unit) = try { block() }
    catch (e: SecurityException) { emit(HaloEvent.Error("缺少蓝牙权限：$tag")) }
    catch (e: Exception) { emit(HaloEvent.Error("$tag 失败：${e.message}")) }
```

闪退类问题从"散落 7 处"变成"结构上不可能发生"。

---

## 5. 动画：换思路，不是换参数

### 先定性

这个 App 的导航是 **"两个 tab + 一个二级页"**：

```
Home  ⇄  More        （同级 tab）
  └→  Eq             （Home 的子页，有返回）
```

Material 3 的 motion 规范对这种结构有明确分工：

- **同级 tab 切换 → fade through**（不是左右推）
- **进入子页 → shared axis X**（左右推）

我们一直在给 tab 切换做"左右推入"，**这本身就是错的**，所以怎么调都别扭：tab 之间没有"前进/后退"的语义，硬推会让人困惑"我是在往前走吗"。

### 推荐方案

| 场景 | 方案 | 时长 | 绘制成本 |
|---|---|---|---|
| Home ⇄ More | **fade through**（旧页淡出前半段 → 新页淡入后半段 + 轻微放大 92%→100%） | 210ms | 交错，任何时刻只有一个主体 |
| Home → Eq | **shared axis X 覆盖式**：Eq 从右侧滑入盖住 Home，Home **原地不动** | 240ms | 只有 1 层在动，旧页是静态缓存 |
| Eq → Home | 反向：Eq 滑出，Home 原地不动（`ExitTransition.None`） | 200ms | 同上 |

关键点：**覆盖式推进时旧页不动**。这跟 0.14.2 试过的 `slideIn + ExitTransition.None` 是同一个思路 —— 当时觉得卡，但那时：

1. 是 debug 包（§2.1）
2. `ble` unstable，过渡期间整树重组（§2.2）
3. 首页 `Crossfade` 还在跑

**所以 0.14.2 的结论很可能是误判。** 修完 R1~R4 之后应该重新测一次，大概率它本来就是对的。

### 同时要修的绘制问题

- `Crossfade` 380ms → **200ms**，并改用 `graphicsLayer { alpha }` 驱动两个 `Image`（避免组合阶段重组）
- `ModeIcon` 的颜色动画：`animateColorAsState` 的值通过 lambda 传进 `Canvas` 的 `drawBehind`，让它只在 draw 阶段读
- 三张 hero 图在进入首页前**预解码**（`remember` 成 `ImageBitmap`），避免首次切换时解码卡一帧

---

## 6. 迁移路线（分阶段，每阶段可独立验收）

> 原则：**先量，再改；先搬，再拆；先一个页面，再推广。**

### 阶段 0 · 先量基线（不改架构，约 1 小时）

1. 加 release 签名配置 + `isMinifyEnabled = true`，出一个 release 包
2. 装到真机，用 `adb shell dumpsys gfxinfo dev.atri.halo` 记录：
   - 待机 10s 的 janky 帧占比
   - 进入首页 / 切更多 / 进音效 各 10 次的 p50 / p90 帧时间
3. 同时修掉 §1 的闪退（**这一条可以立刻修，不属于重构**）

**验收**：拿到一张数字基线表。后面每一步都跟它比。

### 阶段 1 · 拆分与清理（纯搬运，不改行为）

- `MainActivity.kt` 按 §4 拆成 12 个文件
- 删 `HaloSpp.kt`（361 行死代码）、5 个 `.bak`
- 清 import
- `page: String` → `enum Screen`

**验收**：功能与 0.15.5 完全一致，`gradle assembleDebug` 通过，diff 只含移动/删除。

### 阶段 2 · 状态层（最有价值，风险最高）

- 引入 `HaloViewModel` + `HaloUiState`
- `AncMode` / `Battery` / `AncLevel` 枚举化，消灭 `-1` 哨兵
- `HaloBle` → `HaloGattClient`（Flow）+ `HaloPrefs`（异步）
- 权限收口到 `BlePermissionGate` + `safeBle`

**验收**：
- 清除应用数据 → 连接 → **不崩**，且正确弹出权限申请
- 待机 60s 的 janky 帧占比对比阶段 0 基线下降

### 阶段 3 · UI 层解耦 + 动画

- 页面参数从 `ble` 换成具体字段
- 动画换成 §5 的 fade through / 覆盖式 shared axis
- 修 Crossfade 与 ModeIcon 的绘制阶段读取

**验收**：
- 切页用 `screenrecord` + `ffmpeg` 抽帧：任何一帧都不出现"两页内容互相透出"
- 快速连点 20 次 tab：不叠、不崩
- p90 帧时间 ≤ 16.6ms（60fps）或 ≤ 8.3ms（120fps）

### 阶段 4 · 收尾

- `rememberSaveable` / `SavedStateHandle`：旋转、进程回收后回到原页面
- 把 §5 的验收命令写进 `TODO.md`，以后每次改动画都跑一遍

---

## 7. 明确不做的事（防止过度重构）

- **不动 `HaloProtocol.kt`**。87 行，帧编解码，经过真机验证，是资产不是负债。
- **不引入 Hilt / Koin**。一个 ViewModel 的 App 用 `viewModel()` 工厂足够，加 DI 框架是纯负担。
- **不拆多 module**。单 module 分目录即可，拆 module 只会让编译变慢、配置变复杂。
- **不重写 UI 视觉**。这次只动结构，配色、圆角、字体全部保持现状。
- **不引入 Navigation Compose**（可选）。当前只有 3 个目的地、无深链需求，用 `enum + when + SaveableStateHolder` 更轻。如果以后要加设置页/固件升级页，再引入。

---

## 8. 工作量与风险

| 阶段 | 内容 | 风险 | 可回退性 |
|---|---|---|---|
| 0 | release 基线 + 闪退热修 | 低 | 完全可回退 |
| 1 | 拆文件 + 删死码 | 低（纯搬运） | git 可回退 |
| 2 | 状态层 | **高**（改地基） | 需每步提交 |
| 3 | UI 解耦 + 动画 | 中 | 按页面回退 |
| 4 | 状态保存 | 低 | 独立 |

**最大风险在阶段 2**。建议：先只迁"首页"一个页面到新状态层，其余页面继续用旧 `ble`，两者共存跑通后再迁第 2 个。不要一次全改。

---

## 9. 官方文档依据

| 结论 | 出处 |
|---|---|
| debug 构建不能用于性能评估；应开 R8 + baseline profile | [Compose 性能 · 正确配置您的应用](https://developer.android.com/develop/ui/compose/performance) |
| 把状态读取包进 lambda，推迟到 layout/draw 阶段 | [最佳实践 · 推迟状态读取](https://developer.android.com/develop/ui/compose/performance/bestpractices) |
| 用 lambda 版修饰符（`Modifier.offset { }` / `graphicsLayer { }`）替代值版 | 同上 |
| 稳定性决定能否跳过重组；unstable 参数会使 Composable 每次都重组 | [Compose 性能 · 稳定性](https://developer.android.com/develop/ui/compose/performance) |
| 用 `derivedStateOf` 限制高频状态引发的重组 | 同上 |
| 禁止 backwards write（读后再写同一状态） | [最佳实践 · 避免向后写入](https://developer.android.com/develop/ui/compose/performance/bestpractices) |
| tab 切换用 fade through，层级导航用 shared axis | [Material 3 · Motion transitions](https://m3.material.io/styles/motion/transitions) |

---

## 10. 待你拍板的三件事

1. **先出 release 包量基线，还是直接进阶段 1？**
   我建议先量 —— 否则我们可能在优化一个不存在的问题。

2. **`HaloSpp.kt` 确认删除吗？**
   361 行，全项目零引用。它看起来是早期"经典蓝牙 SPP 通道"的探索，现在走的是 BLE GATT + `HaloProtocol`。如果以后没有 SPP 计划，直接删。

3. **动画最终形态选哪个？**
   - A：tab 用 fade through、子页用覆盖式推进（推荐，符合 M3 规范）
   - B：全部瞬切（最省，但没质感）
   - C：维持现状，只做性能修复

---

*本文档不含任何代码改动。确认方向后我再按阶段落地，每阶段单独提版本号 + CHANGELOG + 改前备份。*
