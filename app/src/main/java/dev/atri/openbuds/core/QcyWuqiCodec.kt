package dev.atri.openbuds.core

/**
 * WuQi（物奇 WQ7033/7034）公版协议 —— 也就是 QCY 那套 `FF <bodyLen> <cmdId> <paramLen> <params>`。
 *
 * 这是本项目唯一**实测可用**的协议族。命令码与取值来源：
 *  * QCYbutMOD（github.com/MrSpy00/QCYbutMOD，MIT）反编译官方 `com.qcymall.qcylibrary`
 *  * 我们自己在 LINKLIKE Halo 一代上的全集实测（见 docs/CAPABILITIES.md）
 *
 * 注意 [quirks] 里那些坑，都是实测踩出来的，换机型时要先看这份档案怎么填。
 */
class QcyWuqiCodec : Codec {

    /** 拼一帧 FF：bodyLen = 2 + paramLen */
    fun frame(cmd: Int, vararg params: Int): ByteArray {
        val n = params.size
        val out = ByteArray(4 + n)
        out[0] = 0xFF.toByte()
        out[1] = (2 + n).toByte()
        out[2] = cmd.toByte()
        out[3] = n.toByte()
        for (i in 0 until n) out[4 + i] = params[i].toByte()
        return out
    }

    override fun encode(cmd: Command, profile: DeviceProfile): List<Frame> {
        val w = profile.wire
        fun ff(bytes: ByteArray) = listOf(Frame(w.writeServices, w.writeChar, bytes))

        return when (cmd) {
            is Command.SetAnc -> {
                val v = when (cmd.mode) {
                    1 -> {
                        val lv = (if (cmd.level in 1..3) cmd.level else 2).coerceIn(1, 3)
                        0x60 + lv
                    }
                    // 通透固定档：实测 1/2/3 无效、5/6 必啸叫，只有 4 正常
                    2 -> 0xA0 + profile.quirkInt("transLevelFixed", 4)
                    else -> 0x02
                }
                ff(frame(0x0C, v))
            }

            is Command.SetAncV2 -> ff(frame(0x17, cmd.mode, cmd.sub, cmd.level))

            is Command.SetGame -> ff(frame(0x09, if (cmd.on) 1 else 2))

            is Command.GetAllState -> ff(frame(0xFE, 0x00))

            is Command.GetBattery -> ff(frame(0x2F, 0x00))

            is Command.Rename -> {
                val bytes = cmd.name.toByteArray(Charsets.UTF_8).take(20)
                ff(frame(0x18, *IntArray(bytes.size) { bytes[it].toInt() and 0xFF }))
            }

            // EQ 不走 FF 帧，直接写 a001/000B：11 字节 [type, g0..g9]
            is Command.SetEqPreset -> {
                val payload = ByteArray(w.eqLength)
                payload[0] = cmd.type.toByte()
                listOf(Frame(listOf("0000a001"), w.eqChar, payload))
            }

            is Command.SetEqGain -> {
                val payload = ByteArray(w.eqLength)
                payload[0] = cmd.type.toByte()
                for (i in 0 until (w.eqLength - 1)) {
                    payload[1 + i] = (if (i < cmd.gains.size) cmd.gains[i] else 0)
                        .coerceIn(-24, 24).toByte()
                }
                listOf(Frame(listOf("0000a001"), w.eqChar, payload))
            }

            is Command.SetKeyMap -> listOf(
                Frame(listOf("0000a001"), w.keyMapChar, byteArrayOf(cmd.keyId.toByte(), cmd.funcId.toByte()))
            )

            is Command.Raw -> ff(cmd.bytes)
        }
    }

    override fun decode(charShort: String, value: ByteArray, profile: DeviceProfile, sink: CodecSink): Boolean {
        when (charShort.take(8).lowercase()) {
            "00000008" -> {
                fun lv(x: Int): Int { val b = x and 0x7F; return if (b in 1..100) b else -1 }
                sink.battery(
                    left = if (value.isNotEmpty()) lv(value[0].toInt()) else -1,
                    right = if (value.size > 1) lv(value[1].toInt()) else -1,
                    case = if (value.size > 2) lv(value[2].toInt()) else -1,
                    caseRawPercent = -1
                )
                return true
            }
            "00000009" -> { sink.model(String(value, Charsets.US_ASCII).trim()); return true }
            "00000007" -> { sink.firmware(value.joinToString("") { "%02x".format(it) }); return true }
            "0000000b" -> { if (value.isNotEmpty()) sink.eqPreset(value[0].toInt() and 0xFF); return true }
            "00001002" -> { parseStatus(value, sink); return true }
        }
        return false
    }

    /** 状态帧（a001/1002）：FF <len> 之后是若干 [cmd len payload] */
    fun parseStatus(v: ByteArray, sink: CodecSink) {
        var i = 0
        if (v.size > 2 && (v[0].toInt() and 0xFF) == 0xFF) i = 2
        while (i + 1 < v.size) {
            val cmd = v[i].toInt() and 0xFF
            val len = v[i + 1].toInt() and 0xFF
            if (i + 2 + len > v.size) break
            val p = v.copyOfRange(i + 2, i + 2 + len)
            when (cmd) {
                0x0C -> if (p.isNotEmpty()) {
                    val x = p[0].toInt() and 0xFF
                    val hi = x and 0xF0
                    val lo = x and 0x0F
                    val mode = when {
                        x == 0x02 -> 0
                        hi >= 0xA0 -> 2
                        hi == 0x40 || hi == 0x50 || hi == 0x60 -> 1
                        else -> -1
                    }
                    val level = if (hi == 0x40 || hi == 0x50 || hi == 0x60) {
                        if (lo in 1..3) lo else 2
                    } else 2
                    val trans = if (hi >= 0xA0) (if (x == 0xA0) 0 else lo) else 4
                    sink.anc(mode, level, trans)
                }
                0x08 -> if (p.size >= 3) {
                    // 仓电量原始值 0..127 → 0..100%（固件常在仓外时恒 0）
                    val c = p[2].toInt() and 0xFF
                    sink.battery(-1, -1, -1, if (c in 1..127) c * 100 / 127 else -1)
                }
                0x09 -> if (p.isNotEmpty()) sink.game(p[0].toInt() == 1)
                0x1E -> if (p.isNotEmpty()) sink.eqPreset(p[0].toInt() and 0xFF)
                else -> sink.log(1, "  状态帧未识别 cmd=0x%02X len=%d".format(cmd, len))
            }
            i += 2 + len
        }
    }
}
