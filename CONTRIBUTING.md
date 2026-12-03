# 怎么一起适配新耳机

不需要会写 Kotlin。这个项目把「协议族」写在代码里，把「某台耳机的差异」写在 JSON 里，
所以大部分机型只需要有人提供一份真实数据，就能加进去。

## 你手上的耳机连不上 / 功能不对？

**第一步：先确认它属于哪一类**

| 情况 | 你要做什么 |
|---|---|
| 能连上，电量能读，但降噪档位不对 / EQ 不对 | 同协议族，只差一份档案 —— 按下面「贡献一份档案」提交 |
| 完全搜不到 / 连不上 | 可能是新协议族 —— 按下面「提交诊断信息」，我来写解码器 |
| 能连上但所有控制都无效 | 同上，诊断信息里附上「期望的行为」 |

**第二步：导出诊断信息**

在 App 里打开「更多」页 → 找到「耳机型号不在支持列表？」卡片 → 连上耳机 → 点「复制诊断信息」。

这份 JSON 里有：蓝牙广播名、耳机自报型号、固件版本、GATT 服务和特征表、已匹配到的档案，
以及能读到的状态值。**不含蓝牙 MAC 地址**，可以放心公开。

**第三步：发 Issue**

用 [新机型适配](../../issues/new/choose) 模板，把诊断 JSON 原样粘进去，再补两件事：

1. 耳机的**品牌 + 具体型号**（比如「QCY T13」），以及是哪里买的 / 大概哪一年的固件；
2. 哪些功能能用、哪些不能用（降噪几档、EQ 几段、有没有游戏模式）。

有实物照片或官方 App 截图更好，但非必需。

## 贡献一份档案（会改 JSON 的话）

复制 `app/src/main/assets/profiles/qcy-wuqi-generic.json`，改成新机型的：

- `id`：小写英文 + 连字符，例如 `qcy-t13`
- `vendor` / `models` / **`displayName`**：`displayName` 是界面标题显示的产品名
- `match.namePrefix`：蓝牙广播名的前缀（诊断 JSON 里的 `bluetoothName`）
- `match.gattFingerprint` / `serviceUuids`：诊断 JSON 里的 GATT 表
- `capabilities`：按实测填，不确定的一律填 `false` / `0`
- `quirks`：实测踩的坑写这里的字符串字段，例如 `transLevelFixed`

放进 `app/src/main/assets/profiles/`，提交 PR。

**判定标准**：至少在真机上验证过「能连上 + 电量读数正确 + 不会闪退」，其余功能可以不完整。
不确定的能力宁可写保守值 —— 显示错比不显示更糟。

## 加新协议族：Codec 骨架

如果诊断信息里的 GATT 表跟 `7033`/`a001` 完全不沾边，那就是新协议族，需要写一个 Codec。
接口只有两个方法，**不用碰 UI、不用碰蓝牙 API**。把下面这段发给任意 AI 编程助手即可照着做：

> 请在 `app/src/main/java/dev/atri/openbuds/core/` 下新增 `XxxCodec.kt`，实现 `Codec` 接口。
> 参考同目录的 `QcyWuqiCodec.kt` 和 `Codec.kt`。
> 我提供的抓包数据是：[粘贴 Issue 里的诊断 JSON 和抓包字节]。
> 要求：把命令编成帧、把收到的字节解成状态事件，只用接口里的 API，不改 UI 代码。
> 写完后跑 `gradle :app:compileDebugKotlin` 确认编译通过。

接口签名（`core/Codec.kt`）：

```kotlin
interface Codec {
    /** 一条命令可能对应多帧，顺序即发送顺序 */
    fun encode(cmd: Command, profile: DeviceProfile): List<Frame>

    /** 解一帧；认不出来返回 false，让上层记日志，不要瞎猜 */
    fun decode(charShort: String, value: ByteArray, profile: DeviceProfile, sink: CodecSink): Boolean
}

interface CodecSink {
    fun battery(left: Int, right: Int, case: Int, caseRawPercent: Int)
    fun model(name: String)
    fun firmware(hex: String)
    fun eqPreset(type: Int)
    fun anc(mode: Int, level: Int, transLevel: Int)
    fun game(on: Boolean)
    fun log(kind: Int, msg: String)   // 0=tx 1=rx 2=sys 3=err
}
```

最小骨架：

```kotlin
package dev.atri.openbuds.core

class XxxCodec : Codec {
    override fun encode(cmd: Command, profile: DeviceProfile): List<Frame> = when (cmd) {
        is Command.SetGame -> listOf(
            Frame(profile.wire.writeServices, profile.wire.writeChar,
                  byteArrayOf(0x5A, 0x03, 0x09, if (cmd.on) 1 else 0))
        )
        // 其它命令按抓包结果补；没搞定的返回 emptyList()，不要硬猜
        else -> emptyList()
    }

    override fun decode(charShort: String, value: ByteArray,
                        profile: DeviceProfile, sink: CodecSink): Boolean {
        if (charShort != profile.wire.statusChar) return false
        // 按抓包结果解析 value，然后往 sink 灌：
        // sink.battery(left, right, case, caseRawPercent)
        // sink.anc(mode, level, transLevel)
        sink.log(1, "解码: " + value.joinToString(" ") { "%02x".format(it) })
        return true
    }
}
```

**接线三处**（都在 `HaloBle.kt`）：

1. 加实例：`private val xxxCodec = XxxCodec()`
2. `codec` getter 的 `when` 里加分支：`"xxx" -> xxxCodec`
3. profile JSON 的 `"codec"` 字段改成 `"xxx"`

**两个必须注意的坑**：

- `Frame(servicePrefixes, charShort, bytes)` 里 `servicePrefixes` 是**服务 UUID 前缀列表**，
  不是完整 UUID；写入目标由 `profile.wire` 决定，Codec 不自己写死特征。
- 如果你要改 `HaloBle` 里的 `sink` 实现，转发日志必须写 `this@HaloBle.log(...)`。
  匿名对象里裸写 `log(...)` 会解析到 override 自己 → 无限递归 → 一收状态帧就闪退。
  0.17.0/0.18.0 就是这么崩的。

**完成标准**：compileDebugKotlin 通过 + **release 包在真机上跑过一遍**（连接、读电量、不闪退）。
0.17.0 就是没在真机跑把自递归崩上了线，这条是硬要求。

## 授权

代码 GPL-3.0；角色素材 CC BY-NC-SA 4.0（见 `CREDITS.md`）。提交即表示你同意代码以 GPL-3.0 发布。
