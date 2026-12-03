# 通用化改造方案：从"一个型号的控制端"到"可加机型的框架"

> 2026-12-03 设计稿。只出方案，未改代码。
> 前置结论：全兼容做不到；能做的是**"加一个新机型 = 加一份 profile 文件，最多加一个小 codec"**。

---

## 一、先纠一个认知

"大部分厂商都能适配"这句话要拆成两种可能：

| 想法 | 现实 | 结论 |
|---|---|---|
| 一个 App 自动适配所有品牌 | 每个 SoC 家族（络达/恒玄/杰理/高通/瑞昱/WuQi）协议完全不同，同家族不同固件还会改字段 | ❌ 做不到 |
| 新机型不用改代码，只填配置 | 协议族写一次，型号差异全落在配置文件里 | ✅ 可行，这就是目标 |

所以目标定义成：**协议族是代码，型号差异是数据。**

收益很直接：别人买了个没 App 维护的贴牌耳机（QCY 公版、SoundPeats、各种白牌 WuQi），
只要有人抓一次包、写一份 profile，就能用 —— 这类"厂商不管了"的耳机正好是最多的。

---

## 二、现状盘点（为什么现在加不了机型）

| 位置 | 行数 | 问题 |
|---|---|---|
| `HaloBle.kt` | 870 | 蓝牙连接、GATT 探测、帧拼装、状态解析、UI 状态全挤在一个类里；UUID 和命令码写死在函数体里 |
| `HaloSpp.kt` | 361 | 一整条 SPP 通道（TLV 帧 + 自动探测），目前**零调用**。但通用化之后它是核心资产，不能删 |
| `HaloProtocol.kt` | 87 | 只有一个 `build()` + `crc16()`，等于没有协议层 |

结论：**代码不是烂，是"扁"** —— 一台耳机的所有知识硬编码在流程里。加第二个型号只能复制粘贴再改。

---

## 三、目标结构（三层）

```
        ┌──────────────────────────────────────────┐
   UI   │  能力驱动的界面（按 profile 声明渲染）      │
        └──────────────────┬───────────────────────┘
                           │  Command 抽象（不是裸字节）
        ┌──────────────────▼───────────────────────┐
 协议层  │  Codec：QcyWuqi / Airoha / Bes / Qcc ...  │
        └──────────────────┬───────────────────────┘
                           │  ByteArray
        ┌──────────────────▼───────────────────────┐
 传输层  │  BleGatt  /  Spp(RFCOMM)  /  Hybrid      │
        └──────────────────┬───────────────────────┘
                           │
        ┌──────────────────▼───────────────────────┐
 机型层  │  profiles/*.json（厂商 / 型号 / 匹配规则 / 能力 / quirks）│
        └──────────────────────────────────────────┘
```

### 3.1 传输层（怎么说话）

统一接口，三种实现：

```kotlin
interface Transport {
    val state: StateFlow<LinkState>
    suspend fun connect(deviceId: String): Result<Unit>
    suspend fun send(bytes: ByteArray): Result<Unit>
    val incoming: Flow<ByteArray>
    suspend fun close()
}
```

- `BleGattTransport`：扫描 → 连 GATT → 自动找 write/notify 特征（现在这段逻辑已经有了，抽出来即可）
- `SppTransport`：RFCOMM；**注意要先确认 A2DP 已连**，这是咱们踩到的坑，要写进注释
- `HybridTransport`：电量走 BLE、控制走 SPP（很多机型是这样）

### 3.2 协议层（说什么语言）

命令抽象成意图，而不是字节：

```kotlin
sealed interface Command {
    data class SetAnc(val mode: AncMode, val scene: Int? = null, val level: Int? = null) : Command
    data object GetBattery : Command
    data class SetEq(val bands: IntArray) : Command
    data class SetGameMode(val on: Boolean) : Command
    data class SetKeyMapping(val key: Int, val action: Int) : Command
    data object GetState : Command
}

interface Codec {
    fun encode(cmd: Command, profile: DeviceProfile): ByteArray
    fun decode(bytes: ByteArray): List<Event>
}
```

已实现 `QcyWuqiCodec`（`FF len cmd plen payload`，无 CRC）；
预留 `AirohaCodec`、`BesCodec`、`QccCodec`、`SoundPeatsCodec`。**一次只做一家，别摊大饼。**

### 3.3 机型层（这是什么耳机）

```json
{
  "id": "linklike-halo-gen1",
  "vendor": "LINKLIKE",
  "models": ["Halo"],
  "transport": "ble-gatt",
  "codec": "qcy-wuqi",
  "match": {
    "namePrefix": ["LINKLIKE", "Halo"],
    "serviceUuids": ["0000fe2d-0000-1000-8000-00805f9b34fb"],
    "gattFingerprint": ["00007033", "0000a001"]
  },
  "capabilities": {
    "battery": { "left": true, "right": true, "case": false },
    "anc": { "modes": ["off", "anc", "trans"], "depthLevels": 3, "scenePresets": false },
    "eq": { "type": "preset", "presets": 6, "peqBands": 0 },
    "gameMode": true,
    "keyMapping": false,
    "fitTest": false
  },
  "quirks": {
    "ancLegacy0x0C": true,
    "eqWriteLength": 11,
    "caseBatteryAlwaysZero": true
  }
}
```

`quirks` 是这套设计最值钱的地方：**咱们踩过的每个坑都能变成一行配置**，
而不是散落在代码注释里（比如 `0x0C` 的 A1~A6 兼容映射写残、充电仓电量恒 0、EQ 写 11 字节）。

### 3.4 自动识别顺序

1. 广播里的 manufacturer data / service UUID 命中 profile（最快）
2. 设备名前缀
3. 连上后看 GATT 服务表指纹（如 `00007033` + `0000a001` 同时存在 ⇒ WuQi）
4. 兜底探针：发 `GetState`，能收到结构合法的回帧就认

认不出来不猜 —— 显示"未识别的设备"，允许用户手动选 profile，并给一个"导出诊断包"按钮
（GATT 表 + 扫描日志 + 固件版本），方便别人提 PR。

### 3.5 UI 能力驱动

现在 UI 写死了"三档降噪 + 10 段 EQ + 两个卡"。改成：

```
capabilities.anc.modes.contains("trans")  → 才渲染通透
capabilities.eq.peqBands > 0              → 才渲染滑杆，否则只渲染预设 chip
capabilities.battery.case == false        → 不显示仓电量，而不是显示 "--"
```

这一步做完，同一套 UI 才能服务不同耳机，否则"通用"只是嘴上通用。

---

## 四、迁移路线（四步，每步都能发版）

| 阶段 | 做什么 | 交付物 | 风险 |
|---|---|---|---|
| **P1** | 抽 `Transport` 接口，`HaloBle` 拆成 `BleGattTransport` + `QcyWuqiCodec`；`HaloSpp` 复活成第二个 Transport | 行为零变化，但结构对了 | 中：BLE 那条链路要小心，别把探测逻辑搞丢 |
| **P2** | 引入 `DeviceProfile` JSON + 匹配器，把 Halo 自己写成第一份 profile | 加一个"假机型"（同 SoC 不同名）验证「不改代码能多认一个」 | 低 |
| **P3** | UI 改能力驱动；接入第二个协议族（建议 SoundPeats 私有帧，手里有资料） | 真·双品牌 | 中：UI 要重排 |
| **P4** | 社区化：`profiles/` 目录 + profile 模板 + 诊断包导出 + issue 模板要求抓包 | 别人能自己加机型 | 低，但需要长期答疑 |

**P1 是分水岭**：做完 P1，代码才有资格叫"框架"；没做 P1 就开源，别人打开一看是一个 870 行的巨型类，会直接关掉页面。

---

## 五、必须先想清楚的三个代价

1. **维护成本会爆炸**：PairFree 234 星、支持 20 个品牌，已经有 80 个 open issue，绝大部分是"我的型号不行"。
   对策：README 明确写「主型号由我维护，其他机型靠社区 PR」；issue 模板强制填抓包。
2. **命名不能再绑 Halo**：既然目标是通用，仓库名/App 名带 `LINKLIKE` 或 `Halo` 就自相矛盾。
   建议 App 名中性（如 `OpenBuds` / `BudsControl`），Halo 只作为内置的一个 profile。
   包名 `dev.atri.halo` 可以保留（改包名会丢用户数据），但要在 README 说明。
3. **GPL-3.0 与社区 profile**：GPL 要求分发时提供源码，profile 是数据文件，跟着仓库走没问题；
   但如果以后想让别人复用到别的项目里，GPL 会传染。这个取舍要接受。

---

## 六、建议

- **先做 P1 + P2 再公开**。现在的代码开源出去，别人接手的成本比自己写还高；
  做完 P1/P2，README 里那句"加机型只要一份 JSON"才站得住，才有人愿意 PR。
- P3 之后再谈 B 站视频 —— 那时候有"两个品牌都能用"的画面，比只讲一个型号有说服力。
- 现阶段先把 GPL-3.0 + CREDITS 落好，代码层面照旧，不急着重构。
