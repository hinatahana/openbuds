package dev.atri.openbuds.core

/**
 * 协议族的统一入口。
 *
 * 一个 Codec = 一种"语言"（WuQi 公版 / 络达 / 恒玄 …）。
 * 它只负责两件事：把 [Command] 编成帧、把收到的字节解成状态事件。
 * 不碰蓝牙 API，也不碰 UI，方便单测和以后换协议。
 */
interface Codec {
    /** 一条命令可能对应多帧（比如 EQ 要写两个特征），顺序即发送顺序 */
    fun encode(cmd: Command, profile: DeviceProfile): List<Frame>

    /**
     * 解一帧。返回 true 表示这帧被本 codec 认领了。
     * 认不出来就返回 false，让上层打日志，不要瞎猜。
     */
    fun decode(charShort: String, value: ByteArray, profile: DeviceProfile, sink: CodecSink): Boolean
}

/** 解码出来的状态往哪送 —— 实现方决定是灌进 Compose 状态还是打日志 */
interface CodecSink {
    fun battery(left: Int, right: Int, case: Int, caseRawPercent: Int)
    fun model(name: String)
    fun firmware(hex: String)
    fun eqPreset(type: Int)
    fun anc(mode: Int, level: Int, transLevel: Int)
    fun game(on: Boolean)
    fun log(kind: Int, msg: String)   // 0=tx 1=rx 2=sys 3=err
}
