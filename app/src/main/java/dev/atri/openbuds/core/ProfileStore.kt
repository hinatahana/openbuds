package dev.atri.openbuds.core

import android.content.Context
import org.json.JSONObject

/**
 * 机型档案库：从 `assets/profiles/` 下的 json 读，按规则给当前设备挑一份。
 *
 * 加新机型的完整流程（不改一行 Kotlin）：
 * 1. 抓一次 GATT 表 + 广播信息；
 * 2. 复制 `qcy-wuqi-generic.json` 改 `id/vendor/models/match/wire/quirks`；
 * 3. 丢进 `assets/profiles/`，重装即可。
 */
class ProfileStore private constructor(val all: List<DeviceProfile>) {

    fun byId(id: String): DeviceProfile? = all.firstOrNull { it.id == id }

    /** 认不出来时的兜底：优先档案库里的通用档案，再不行用内置的空档案 */
    val fallback: DeviceProfile
        get() = byId("qcy-wuqi-generic") ?: all.firstOrNull() ?: BUILTIN

    /**
     * 挑档案。优先级：GATT 指纹 > 服务 UUID > 名称前缀；同分时 `models` 更具体的赢。
     * 一个都不中返回 null —— 让上层显示"未识别"，而不是瞎猜一个去写配置。
     */
    fun choose(
        deviceName: String?,
        serviceUuids: List<String> = emptyList(),
        gattServices: List<String> = emptyList()
    ): DeviceProfile? {
        val name = deviceName.orEmpty()
        val uuids = serviceUuids.map { it.lowercase() }
        val gatt = gattServices.map { it.lowercase() }

        return all.maxByOrNull { p ->
            var score = 0
            if (p.match.gattFingerprint.isNotEmpty() &&
                p.match.gattFingerprint.all { fp -> gatt.any { it.startsWith(fp.lowercase()) } }
            ) score += 30

            if (p.match.serviceUuids.any { it.lowercase() in uuids }) score += 20

            if (p.match.namePrefix.any { prefix -> name.startsWith(prefix, ignoreCase = true) }) score += 15

            // 带具体型号名的档案优先于"通用"档案
            if (p.models.isNotEmpty()) score += 1
            score
        }?.takeIf { p ->
            // 0 分说明只是"档案库里排第一"，不是真的匹配上
            p.match.namePrefix.any { name.startsWith(it, ignoreCase = true) } ||
                p.match.serviceUuids.any { it.lowercase() in uuids } ||
                (p.match.gattFingerprint.isNotEmpty() &&
                    p.match.gattFingerprint.all { fp -> gatt.any { it.startsWith(fp.lowercase()) } })
        }
    }

    companion object {
        const val DIR = "profiles"

        /** assets 全空时也不能崩，用一份最保守的内置档案 */
        val BUILTIN = DeviceProfile(
            id = "builtin-default",
            vendor = "Unknown",
            models = emptyList(),
            transport = "ble-gatt",
            codec = "qcy-wuqi",
            match = DeviceProfile.MatchRule(),
            wire = DeviceProfile.Wire(),
            capabilities = DeviceProfile.Capabilities(),
            quirks = emptyMap()
        )

        fun load(ctx: Context): ProfileStore {
            val names = runCatching { ctx.assets.list(DIR)?.toList() ?: emptyList() }
                .getOrDefault(emptyList())
                .filter { it.endsWith(".json") }
                .sorted()

            val out = ArrayList<DeviceProfile>()
            for (n in names) {
                runCatching {
                    val text = ctx.assets.open("$DIR/$n").bufferedReader().use { it.readText() }
                    out.add(DeviceProfile.fromJson(JSONObject(text)))
                }.onFailure { android.util.Log.w("ProfileStore", "跳过 $n: ${it.message}") }
            }
            if (out.isEmpty()) android.util.Log.w("ProfileStore", "assets/$DIR 里没有可用档案")
            return ProfileStore(out)
        }
    }
}
