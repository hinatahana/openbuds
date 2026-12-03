package dev.atri.openbuds.core

import org.json.JSONObject

/**
 * 机型档案。**协议族是代码，型号差异是数据** —— 加一个新耳机原则上只加一份 JSON。
 *
 * 字段全部有默认值：写漏了也能跑，只是能力显示会更保守。
 */
data class DeviceProfile(
    val id: String,
    val vendor: String,
    val models: List<String>,
    /**
     * 界面标题要显示的产品名（如 "LINKLIKE Halo"）。
     * 留空则回落到蓝牙广播名 —— 因为耳机自报的型号往往只是 SoC 代号（WQ00），不能当产品名用。
     */
    val displayName: String = "",
    val transport: String,          // ble-gatt / spp / hybrid
    val codec: String,              // qcy-wuqi / ...
    val match: MatchRule,
    val wire: Wire,                 // 写哪个特征、读哪些特征
    val capabilities: Capabilities,
    val quirks: Map<String, String> = emptyMap()
) {
    /** 广播/名称/服务表三条匹配规则 */
    data class MatchRule(
        val namePrefix: List<String> = emptyList(),
        val serviceUuids: List<String> = emptyList(),
        val gattFingerprint: List<String> = emptyList()
    )

    /**
     * 电气层：这家的数据从哪个特征进出。
     * charShort 都是 8 位短 UUID（省略 -0000-1000-8000-00805f9b34fb）。
     */
    data class Wire(
        val writeServices: List<String> = listOf("00007033", "0000a001"),
        val writeChar: String = "00001001",
        val statusChar: String = "00001002",
        val statusService: String = "0000a001",
        val eqChar: String = "0000000b",
        val eqLength: Int = 11,
        val keyMapChar: String = "0000000d",
        /** 连上后一次性拉取的状态特征，顺序即读取顺序 */
        val readOrder: List<String> = listOf("00000008", "00000009", "00000007", "0000000b", "00001002")
    )

    /** 能力表：UI 应该按这个渲染，而不是写死"三档降噪 + 10 段 EQ" */
    data class Capabilities(
        val batteryLeft: Boolean = true,
        val batteryRight: Boolean = true,
        val batteryCase: Boolean = false,
        val ancModes: List<String> = listOf("off", "anc", "trans"),
        val ancDepthLevels: Int = 3,
        val ancScenePresets: Boolean = false,
        val transLevels: Int = 1,
        val eqPresets: Int = 6,
        val eqBands: Int = 0,
        val gameMode: Boolean = false,
        val keyMapping: Boolean = false
    )

    fun quirkInt(key: String, fallback: Int): Int = quirks[key]?.toIntOrNull() ?: fallback
    fun quirkBool(key: String, fallback: Boolean = false): Boolean =
        quirks[key]?.let { it == "true" || it == "1" } ?: fallback

    companion object {
        fun fromJson(o: JSONObject): DeviceProfile {
            val m = o.optJSONObject("match") ?: JSONObject()
            val w = o.optJSONObject("wire") ?: JSONObject()
            val c = o.optJSONObject("capabilities") ?: JSONObject()
            val q = o.optJSONObject("quirks") ?: JSONObject()

            return DeviceProfile(
                id = o.optString("id", "unknown"),
                vendor = o.optString("vendor", "Unknown"),
                models = o.optJSONArray("models").toStringList(),
                displayName = o.optString("displayName", ""),
                transport = o.optString("transport", "ble-gatt"),
                codec = o.optString("codec", "qcy-wuqi"),
                match = MatchRule(
                    namePrefix = m.optJSONArray("namePrefix").toStringList(),
                    serviceUuids = m.optJSONArray("serviceUuids").toStringList(),
                    gattFingerprint = m.optJSONArray("gattFingerprint").toStringList()
                ),
                wire = Wire(
                    writeServices = w.optJSONArray("writeServices").toStringList()
                        .ifEmpty { listOf("00007033", "0000a001") },
                    writeChar = w.optString("writeChar", "00001001"),
                    statusChar = w.optString("statusChar", "00001002"),
                    statusService = w.optString("statusService", "0000a001"),
                    eqChar = w.optString("eqChar", "0000000b"),
                    eqLength = w.optInt("eqLength", 11),
                    keyMapChar = w.optString("keyMapChar", "0000000d"),
                    readOrder = w.optJSONArray("readOrder").toStringList()
                        .ifEmpty { listOf("00000008", "00000009", "00000007", "0000000b", "00001002") }
                ),
                capabilities = Capabilities(
                    batteryLeft = c.optBoolean("batteryLeft", true),
                    batteryRight = c.optBoolean("batteryRight", true),
                    batteryCase = c.optBoolean("batteryCase", false),
                    ancModes = c.optJSONArray("ancModes").toStringList()
                        .ifEmpty { listOf("off", "anc", "trans") },
                    ancDepthLevels = c.optInt("ancDepthLevels", 3),
                    ancScenePresets = c.optBoolean("ancScenePresets", false),
                    transLevels = c.optInt("transLevels", 1),
                    eqPresets = c.optInt("eqPresets", 6),
                    eqBands = c.optInt("eqBands", 0),
                    gameMode = c.optBoolean("gameMode", false),
                    keyMapping = c.optBoolean("keyMapping", false)
                ),
                quirks = q.keys().asSequence().associateWith { q.optString(it, "") }
            )
        }

        private fun org.json.JSONArray?.toStringList(): List<String> {
            if (this == null) return emptyList()
            val out = ArrayList<String>(length())
            for (i in 0 until length()) out.add(optString(i, ""))
            return out.filter { it.isNotBlank() }
        }
    }
}
