package dev.atri.openbuds

/**
 * LINKLIKE Halo 私有 BLE 协议（中科蓝讯 Bluetrum 方案）
 *
 * 帧格式: 5A 00 | LEN(2,LE) | ADDR(1) | CMD(1) | PAYLOAD(n) | CRC16(2,BE)
 *   LEN = 整帧字节数 - 5
 *   CRC-16/CCITT-FALSE: poly=0x1021 init=0x0000 refin=false refout=false xorout=0
 *   校验范围: 从 0x5A 起到 PAYLOAD 最后一字节
 */
object HaloProtocol {

    const val SVC_UUID = "0000fe2d-0000-1000-8000-00805f9b34fb"
    const val CHR_WRITE = "0000002c-0000-1000-8000-00805f9b34fb"
    const val CHR_NOTIFY = "0000002e-0000-1000-8000-00805f9b34fb"
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"

    fun crc16(data: ByteArray): Int {
        var crc = 0
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) ((crc shl 1) xor 0x1021) and 0xFFFF
                else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    fun build(cmd: Int, payload: ByteArray = ByteArray(0), addr: Int = 1): ByteArray {
        val body = byteArrayOf(addr.toByte(), cmd.toByte()) + payload
        val len = body.size + 1
        val head = byteArrayOf(0x5A, 0x00, (len and 0xFF).toByte(), ((len shr 8) and 0xFF).toByte())
        val pkt = head + body
        val c = crc16(pkt)
        return pkt + byteArrayOf(((c shr 8) and 0xFF).toByte(), (c and 0xFF).toByte())
    }

    data class Frame(val addr: Int, val cmd: Int, val payload: ByteArray, val crcOk: Boolean)

    fun parse(raw: ByteArray): Frame? {
        if (raw.size < 8 || (raw[0].toInt() and 0xFF) != 0x5A) return null
        val n = (raw[2].toInt() and 0xFF) or ((raw[3].toInt() and 0xFF) shl 8)
        if (n < 3 || raw.size < n + 5) return null
        val frame = raw.copyOfRange(0, n + 3)
        val stored = ((raw[n + 3].toInt() and 0xFF) shl 8) or (raw[n + 4].toInt() and 0xFF)
        return Frame(
            addr = raw[4].toInt() and 0xFF,
            cmd = raw[5].toInt() and 0xFF,
            payload = raw.copyOfRange(6, n + 3),
            crcOk = crc16(frame) == stored
        )
    }

    /** cmd=0x07 的载荷为 TLV(tag,len,value)；其它命令也尽量按 TLV 试解 */
    fun tlvs(payload: ByteArray): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 0
        while (i + 2 <= payload.size) {
            val k = payload[i].toInt() and 0xFF
            val n = payload[i + 1].toInt() and 0xFF
            if (i + 2 + n > payload.size) return out
            out.add(k to payload.copyOfRange(i + 2, i + 2 + n))
            i += 2 + n
        }
        return out
    }

    val CMD_NAME = mapOf(
        0x01 to "握手/信息", 0x02 to "状态查询", 0x03 to "设置",
        0x07 to "信息上报", 0x0F to "状态上报", 0x31 to "电量/连接"
    )

    val FIELD_NAME = mapOf(
        0x01 to "协议版本", 0x07 to "固件版本", 0x08 to "序列号", 0x09 to "SN",
        0x0A to "型号名", 0x11 to "型号", 0x15 to "厂商", 0x1B to "OTA包名",
        0x1E to "SN2", 0x24 to "OTA型号", 0x2D to "MAC"
    )

    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    /** 可打印就转字符，否则 hex */
    fun text(b: ByteArray): String {
        val printable = b.isNotEmpty() && b.all { it.toInt() in 32..126 }
        return if (printable) String(b, Charsets.US_ASCII) else hex(b)
    }
}
