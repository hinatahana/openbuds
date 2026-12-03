# OpenBuds

一个**免账号、免联网、无广告**的蓝牙耳机控制端，专注那些"官方 App 早就没人维护"的型号。

> 非官方项目，与任何厂商无关。目前**只在一台 LINKLIKE Halo 一代上完整实测**，
> 同 SoC（物奇 WQ7033/7034，即 QCY/公版那套 `FF` 帧）的机型通过 profile 兜底可用，功能可能不全。
>
> 包名 `dev.atri.openbuds`。v0.18.0 之前的版本叫 HaloControl（包名 `dev.atri.halo`），
> 两者在 Android 里是两个独立应用，装新版前请先卸载旧版。

## 能干什么

| 功能 | 状态 |
|---|---|
| 左右耳电量（含充电状态） | ✅ 实测可用 |
| 降噪 / 通透 / 关 | ✅（通透固定 4 档，1–3 无效、5–6 啸叫 —— 固件问题，写在 `quirks` 里） |
| 降噪深度 1–3 档 | ✅ |
| 游戏（低延迟）模式 | ✅ |
| EQ 预设切换 + 10 段增益 | ⚠️ 可写，听感差异未做盲测 |
| 按键映射 | ✅ 直写 `a001/000D` |
| 恢复出厂 / 改名 | ⚠️ 危险操作，UI 有二次确认 |
| 充电仓电量 | ❌ 固件不提供（两家独立项目复现同样现象） |

## 设计要点（为什么不是又一个"单型号 App"）

**协议族是代码，型号差异是数据。**

```
UI  ──Command──▶  Codec（qcy-wuqi / …）  ──Frame──▶  Transport（BLE GATT / SPP）
                        ▲
                  DeviceProfile（assets/profiles/*.json）
```

加一个新机型，原则上只加一份 JSON：

```json
{
  "id": "your-buds",
  "vendor": "YourBrand",
  "transport": "ble-gatt",
  "codec": "qcy-wuqi",
  "match": { "namePrefix": ["YOURBUDS"], "gattFingerprint": ["00007033", "0000a001"] },
  "wire":  { "writeServices": ["00007033", "0000a001"], "writeChar": "00001001" },
  "capabilities": { "ancModes": ["off", "anc", "trans"], "eqBands": 0 },
  "quirks": { "transLevelFixed": "4" }
}
```

`quirks` 是实测踩坑的沉淀：`transLevelFixed`、`eqWriteLength`、`caseBatteryAlwaysZero` …

### 你的耳机不在列表里？

打开 App「更多」页 →「耳机型号不在支持列表？」→ 连上耳机 →「复制诊断信息」，
然后把 JSON 贴到 [新机型适配 Issue](../../issues/new/choose)，补上品牌和具体型号就行。
导出的内容**不含蓝牙 MAC 地址**。同协议族的机型通常只要加一份 JSON；
完全不同的协议族需要写解码器，也欢迎提 PR。详见 [`CONTRIBUTING.md`](CONTRIBUTING.md)。

## 已知的重要坑（写给后来的人）

1. **BLE 广播会被 A2DP 掐掉**：耳机一旦连上手机听歌，BLE 广播就停，`connectGatt` 直接超时。
   这就是很多同类项目"连不上耳机"的根因。SPP（RFCOMM）通道不受影响 —— 本项目后期会两条通道都支持。
2. **`0x0C` 的 `A1`~`A6` 兼容映射在这台固件上写残了**：1/2/3 无效果、4 正常、5/6 啸叫。
   官方正规路径是 `0x17 [mode, scene, level]`，见 `docs/CAPABILITIES.md`。
3. **EQ 写 `a001/000B` 必须满 11 字节**，短包会出刺耳噪音。

## 构建

```bash
# 需要 JDK 17 + Android SDK 34
./gradlew :app:assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

> 仓库暂未附 `gradlew` 包装器时，用本机 `gradle` 8.x 亦可。

## 下载

到 [Releases](../../releases) 拿 APK（已签名，非商店分发）。

## 文档

- [`PROTOCOL.md`](PROTOCOL.md) —— 协议逆向笔记（实测，含失败记录）
- [`CAPABILITIES.md`](CAPABILITIES.md) —— 能力盘点：哪些命令能用、哪些固件不支持
- [`CONTRIBUTING.md`](CONTRIBUTING.md) —— 怎么一起适配新耳机
- [`docs/ARCH_GENERIC.md`](docs/ARCH_GENERIC.md) —— 通用化架构与迁移路线
- [`CHANGELOG.md`](CHANGELOG.md) —— 版本记录

## 授权

- **代码**：GPL-3.0，见 [`LICENSE`](LICENSE)
- **角色素材**（界面里的 Q 版鲸鱼娘）：CC BY-NC-SA 4.0，**不适用 GPL**，详见 [`CREDITS.md`](CREDITS.md)
  → 因此本项目不收费、不挂广告，也不要拿素材去商用

## 免责

改耳机设置属于"写固件配置"，理论上存在异常风险（尤其是恢复出厂、改名）。风险自担。
如果刷坏了，官方 App 或重新配对通常能救回来。
