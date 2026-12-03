package dev.atri.openbuds.core

/**
 * 命令的"意图层"。
 *
 * 上层 UI 只说"我要把降噪切成通透"，不关心是 FF 帧、5A 帧还是 0x17 三字节结构。
 * 帧怎么拼由 [Codec] 决定，拼完写到哪个特征由 [DeviceProfile] 决定。
 *
 * 这是 P1 重构的核心：把「一台耳机的知识」从代码流程里挪出来。
 */
sealed interface Command {

    /** 设置降噪模式：0=关 1=降噪 2=通透；level 仅降噪有意义（1..3，-1=沿用当前） */
    data class SetAnc(val mode: Int, val level: Int = -1) : Command

    /** 0x17 三字节：mode(1降噪/2关/3通透) + subScene + level */
    data class SetAncV2(val mode: Int, val sub: Int, val level: Int) : Command

    data class SetGame(val on: Boolean) : Command

    /** EQ 预设：只改 type 字节，增益归零（长度由 profile.quirks 决定） */
    data class SetEqPreset(val type: Int) : Command

    /** EQ 预设 + 10 段增益 */
    data class SetEqGain(val type: Int, val gains: IntArray) : Command

    data class SetKeyMap(val keyId: Int, val funcId: Int) : Command

    /** 改设备名（≤20 字节 UTF-8） */
    data class Rename(val name: String) : Command

    /** 请求全量状态（读命令，不改配置） */
    data object GetAllState : Command

    /** 查电量 */
    data object GetBattery : Command

    /** 原始 FF 帧（调试 / 未抽象的新命令） */
    data class Raw(val bytes: ByteArray) : Command
}

/** 一帧要写去哪：目标服务前缀 + 特征短 UUID（去掉 -0000-1000-8000-00805f9b34fb 后缀） */
data class Frame(val servicePrefixes: List<String>, val charShort: String, val bytes: ByteArray)

/** 帧算好之后才知道自己是谁 —— 给日志用 */
fun Frame.hex(): String = bytes.joinToString("") { "%02x".format(it) }
