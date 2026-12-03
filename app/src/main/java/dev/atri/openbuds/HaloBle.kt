package dev.atri.openbuds

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Stable
import androidx.core.content.ContextCompat
import dev.atri.openbuds.core.Codec
import dev.atri.openbuds.core.CodecSink
import dev.atri.openbuds.core.Command
import dev.atri.openbuds.core.DeviceProfile
import dev.atri.openbuds.core.Frame
import dev.atri.openbuds.core.ProfileStore
import dev.atri.openbuds.core.QcyWuqiCodec
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 蓝牙状态持有者。
 *
 * [Stable] 不是装饰：Compose 编译器对「含 var / MutableState 字段的普通类」一律判定为
 * unstable，而本项目用的是 Kotlin 1.9 + Compose Compiler 1.5.14（Strong Skipping 未开启），
 * unstable 参数会让接收它的 Composable **永远无法跳过重组** —— 耳机每秒回一帧电量，
 * 整页（含 800px 角色图、三颗 Canvas 图标）就全量重组一次。
 *
 * 这里的公开属性全部是 mutableStateOf / mutableStateListOf，状态变化本来就会通知 Compose，
 * 所以标注 [Stable] 在语义上是成立的：实例相等性稳定 + 变化可观测。
 */
@Stable
@SuppressLint("MissingPermission")
class HaloBle(private val ctx: Context) {

    enum class Phase { Idle, Scanning, Connecting, Ready }

    data class Hit(val name: String, val addr: String, val rssi: Int, val dev: BluetoothDevice)
    data class LogLine(val time: String, val kind: Int, val text: String) // 0=tx 1=rx 2=sys 3=err
    data class GattRow(val service: String, val char: String, val props: String)

    var phase by mutableStateOf(Phase.Idle); private set

    // ---- QCY / WuQi 公版协议状态 ----
    var batLeft by mutableStateOf(-1); private set
    var batRight by mutableStateOf(-1); private set
    var batCase by mutableStateOf(-1); private set
    var batCaseRaw by mutableStateOf(-1); private set   // 状态帧 cmd 0x08 第3字节（0..127 原始值）
    var ancMode by mutableStateOf(-1); private set   // 0=关 1=降噪 2=通透
    var ancLevel by mutableStateOf(2); private set   // 降噪：1=弱 2=中 3=强
    // 通透等级实测（2026-11-30）：1/2/3 无效果，4 正常，5/6 必啸叫 → 固定 4
    var transLevel by mutableStateOf(4); private set
    var gameOn by mutableStateOf(false); private set
    var eqPreset by mutableStateOf(-1); private set
    var modelName by mutableStateOf(""); private set
    var fwVer by mutableStateOf(""); private set
    var synced by mutableStateOf(false); private set
    var connectedName by mutableStateOf(""); private set
    var mtu by mutableStateOf(23); private set
    var hasHaloService by mutableStateOf(false); private set

    val hits = mutableStateListOf<Hit>()
    val logs = mutableStateListOf<LogLine>()
    val gattRows = mutableStateListOf<GattRow>()
    val info = mutableStateMapOf<String, String>()

    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? =
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    // ---- 机型档案（P2）：协议族是代码，型号差异是数据 ----
    private val store = ProfileStore.load(ctx)
    private val qcyCodec = QcyWuqiCodec()

    /** 当前匹配到的机型档案；null = 没认出来，走保守默认 */
    var profile by mutableStateOf<DeviceProfile?>(null); private set

    /**
     * 界面标题。优先级：档案的产品名 > 蓝牙广播名 > 耳机自报型号 > App 名。
     *
     * 耳机自报的 `modelName` 常常只是 SoC 代号（例如物奇的 WQ00），不是给用户看的产品名，
     * 所以排最后，并且明显是代号时直接跳过。
     */
    val title: String
        get() {
            profile?.displayName?.takeIf { it.isNotBlank() }?.let { return it }
            connectedName.takeIf { it.isNotBlank() }?.let { return it }
            modelName.takeIf { it.isNotBlank() && !isSocCodename(it) }?.let { return it }
            return "OpenBuds"
        }

    private fun isSocCodename(s: String): Boolean {
        val v = s.trim()
        // WQ00 / WQ7033 / QCC3084 / BES2600 这类「字母前缀 + 纯数字」的芯片代号
        return Regex("^[A-Z]{2,4}[0-9]{2,5}[A-Z]?$", RegexOption.IGNORE_CASE).matches(v)
    }

    private val codec: Codec
        get() = when (profile?.codec) {
            "qcy-wuqi", null -> qcyCodec
            else -> qcyCodec   // 其它协议族以后在这里加分支
        }

    /** 解码结果回灌到 Compose 状态 */
    private val sink = object : CodecSink {
        override fun battery(left: Int, right: Int, case: Int, caseRawPercent: Int) {
            ui {
                if (left >= 0) batLeft = left
                if (right >= 0) batRight = right
                if (case >= 0) batCase = case
                if (caseRawPercent >= 0) batCaseRaw = caseRawPercent
            }
        }

        override fun model(name: String) { ui { modelName = name } }

        override fun firmware(hex: String) { ui { fwVer = hex } }

        override fun eqPreset(type: Int) { ui { eqPreset = type } }

        override fun anc(mode: Int, level: Int, transLevel: Int) {
            ui {
                if (mode >= 0) ancMode = mode
                if (level in 1..3) ancLevel = level
                if (transLevel > 0) this@HaloBle.transLevel = transLevel
            }
        }

        override fun game(on: Boolean) { ui { gameOn = on } }

        // ⚠️ 必须显式写 this@HaloBle：匿名对象内部裸写 log() 会解析到本 override 自身，
        // 变成无限递归 → StackOverflowError → 一收状态帧就闪退（0.17.0/0.18.0 的崩溃根因）。
        override fun log(kind: Int, msg: String) { this@HaloBle.log(kind, msg) }
    }

    private var gatt: BluetoothGatt? = null
    private var writeChr: BluetoothGattCharacteristic? = null
    private var notifyChr: BluetoothGattCharacteristic? = null
    private var scanCb: ScanCallback? = null

    private fun ui(block: () -> Unit) = main.post(block)

    // ---- 地址记忆（BLE 地址是固定 public MAC，可复用）----
    private val prefs = ctx.getSharedPreferences("halo", Context.MODE_PRIVATE)
    fun savedAddr(): String = prefs.getString("addr", "") ?: ""

    /**
     * 导出一份「机型档案草稿」JSON，供别人在 GitHub 上提 Issue / PR 适配新机型。
     *
     * 刻意不写 MAC：OUI 之外的地址属于个人设备标识，公开仓库不该带出去。
     * 广播名、GATT 表、自报型号这些才是判断协议族真正需要的信息。
     */
    fun exportDiagnostic(): String {
        val o = JSONObject()
        o.put("app", "OpenBuds")
        o.put("bluetoothName", connectedName)
        o.put("reportedModel", modelName)
        o.put("firmware", fwVer)
        o.put("matchedProfile", profile?.id.orEmpty())
        o.put("profileVendor", profile?.vendor.orEmpty())
        o.put("mtu", mtu)

        val gatt = JSONArray()
        gattRows.forEach { r ->
            val e = JSONObject()
            e.put("service", r.service)
            e.put("char", r.char)
            e.put("props", r.props)
            gatt.put(e)
        }
        o.put("gatt", gatt)

        val readings = JSONObject()
        readings.put("batteryLeft", batLeft)
        readings.put("batteryRight", batRight)
        readings.put("batteryCaseRaw", batCaseRaw)
        readings.put("ancMode", ancMode)
        readings.put("ancLevel", ancLevel)
        readings.put("transLevel", transLevel)
        readings.put("eqPreset", eqPreset)
        o.put("readings", readings)

        o.put("note", "请补上耳机的品牌和具体型号；能连上但功能不对时，附上期望的行为")
        return o.toString(2)
    }
    private fun saveAddr(a: String) {
        if (a.isNotBlank()) prefs.edit().putString("addr", a).apply()
    }

    fun log(kind: Int, msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        android.util.Log.d("HaloBle", msg)
        ui { logs.add(LogLine(t, kind, msg)); if (logs.size > 400) logs.removeRange(0, logs.size - 400) }
    }

    fun permitted(): Boolean {
        val need = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        return need.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }
    }

    fun btEnabled(): Boolean = adapter?.isEnabled == true

    // ---------------- 扫描 ----------------
    var autoConnect = false
    private var best: Hit? = null

    fun autoScanAndConnect() {
        autoConnect = true
        best = null
        startScan()
        main.postDelayed({
            val b = best
            autoConnect = false
            stopScan()
            if (b != null) { log(2, "自动连接最强设备 ${b.addr} rssi=${b.rssi}"); connect(b.dev) }
            else log(3, "没扫到可用设备")
        }, 9000)
    }

    fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: run { log(3, "蓝牙不可用"); return }
        if (phase == Phase.Scanning) return
        hits.clear()
        ui { phase = Phase.Scanning }
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                val name = (result.scanRecord?.deviceName ?: result.device.name ?: "").ifEmpty { "(无名)" }
                val uuids = result.scanRecord?.serviceUuids?.map { it.uuid.toString() }.orEmpty()
                val hasFe2d = uuids.any { it == HaloProtocol.SVC_UUID }
                if (hits.any { it.addr == result.device.address }) return
                ui { hits.add(Hit(name, result.device.address, result.rssi, result.device)) }
                if (autoConnect && (best == null || result.rssi > best!!.rssi)) {
                    best = Hit(name, result.device.address, result.rssi, result.device)
                }
                log(2, "HIT $name ${result.device.address} rssi=${result.rssi}${if (hasFe2d) " [FE2D]" else ""}")
            }
            override fun onScanFailed(errorCode: Int) {
                log(3, "扫描失败 code=$errorCode")
                ui { phase = Phase.Idle }
            }
        }
        scanCb = cb
        scanner.startScan(
            null,
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            cb
        )
        log(2, "开始扫描 LINKLIKE / FE2D …")
        main.postDelayed({ if (phase == Phase.Scanning) stopScan() }, 12_000)
    }

    fun stopScan() {
        scanCb?.let { cb -> runCatching { adapter?.bluetoothLeScanner?.stopScan(cb) } }
        scanCb = null
        if (phase == Phase.Scanning) {
            ui { phase = Phase.Idle }
            log(2, "扫描结束，共 ${hits.size} 个")
        }
    }

    // ---------------- 连接 ----------------
    fun connect(dev: BluetoothDevice) {
        stopScan()
        gattRows.clear(); info.clear(); hasHaloService = false
        ui { phase = Phase.Connecting }
        log(2, "连接 ${dev.address} …")
        gatt = dev.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE)
    }

    fun connectAddress(addr: String) {
        val dev = runCatching { adapter?.getRemoteDevice(addr) }.getOrNull()
        if (dev == null) { log(3, "地址无效: $addr"); return }
        log(2, "按地址直连 $addr")
        connect(dev)
    }

    private val callback = object : BluetoothGattCallback() {

        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    log(2, "已连接 status=$status，发现服务")
                    // 只要广播名；拿不到就留空（别用 MAC 顶替，那不是给人看的）
                    ui { connectedName = runCatching { g.device.name }.getOrNull().orEmpty() }
                    g.discoverServices()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    log(3, "连接断开 status=$status | 断连前状态: 降噪=" + ancMode + "/lv" + ancLevel +
                            " 通透lv=" + transLevel + " 游戏=" + gameOn + " EQ=" + eqPreset +
                            " 电量=" + batLeft + "/" + batRight + "/" + batCase)
                    ui { phase = Phase.Idle; hasHaloService = false }
                    runCatching { g.close() }
                    gatt = null
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { log(3, "服务发现失败 $status"); return }
            val rows = ArrayList<GattRow>()
            for (s in g.services) {
                if (s.characteristics.isEmpty()) rows.add(GattRow(s.uuid.toString(), "(无特征)", ""))
                for (c in s.characteristics) {
                    val p = ArrayList<String>()
                    val pr = c.properties
                    if (pr and BluetoothGattCharacteristic.PROPERTY_READ != 0) p.add("read")
                    if (pr and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) p.add("write")
                    if (pr and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) p.add("writeNR")
                    if (pr and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) p.add("notify")
                    if (pr and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) p.add("indicate")
                    rows.add(GattRow(s.uuid.toString(), c.uuid.toString(), p.joinToString(",")))
                }
            }
            ui { gattRows.clear(); gattRows.addAll(rows) }
            log(2, "共 ${g.services.size} 个服务 / ${rows.size} 行")
            rows.forEach { r -> log(2, "GATT ${r.service} | ${r.char} | ${r.props}") }

            // ---- 认机型：名称/广播 UUID/GATT 指纹 三选一命中 ----
            val picked = store.choose(
                deviceName = connectedName.ifBlank { runCatching { g.device.name }.getOrNull() },
                serviceUuids = emptyList(),
                gattServices = g.services.map { it.uuid.toString() }
            )
            profile = picked
            if (picked != null) {
                log(2, "机型档案 = ${picked.id}（${picked.vendor}，协议 ${picked.codec}）")
                val cap = picked.capabilities
                log(2, "能力: 降噪=" + cap.ancModes + " 深度=" + cap.ancDepthLevels +
                        " EQ=" + cap.eqPresets + " 仓电量=" + cap.batteryCase)
            } else {
                log(3, "未识别的机型（档案库 ${store.all.size} 份），按保守默认走；" +
                        "把上面的 GATT 表发我可加一份 profile")
            }

            val svc = g.getService(UUID.fromString(HaloProtocol.SVC_UUID))
            writeChr = svc?.getCharacteristic(UUID.fromString(HaloProtocol.CHR_WRITE))
            notifyChr = svc?.getCharacteristic(UUID.fromString(HaloProtocol.CHR_NOTIFY))
            ui { hasHaloService = svc != null }

            if (svc == null) {
                log(3, "没找到 FE2D 服务；若是别的固件，把上面 GATT 列表发我")
                // 退一步：猜一个可写 + 一个通知特征
                writeChr = g.services.flatMap { it.characteristics }.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                }
                notifyChr = g.services.flatMap { it.characteristics }.firstOrNull {
                    it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                            BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                }
                log(2, "改用猜的特征 写=${writeChr?.uuid} 通知=${notifyChr?.uuid}")
            }

            g.requestMtu(247)

            notifyChr?.let { ch ->
                g.setCharacteristicNotification(ch, true)
                ch.getDescriptor(UUID.fromString(HaloProtocol.CCCD))?.let { d ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    } else {
                        @Suppress("DEPRECATION")
                        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        g.writeDescriptor(d)
                    }
                }
            }
            runCatching { g.device.address }.getOrNull()?.let { saveAddr(it) }
            ui { phase = Phase.Ready }
            runCatching { charOf("0000a001", "00001002")?.let { subscribe(g, it) } }
            runCatching { charOf("00007033", "00001002")?.let { subscribe(g, it) } }
            runCatching { charOf("0000a001", "00000008")?.let { subscribe(g, it) } }
            log(2, "就绪，读取全部状态")
            refreshAll()

            // 调试模式：给每个可写特征都发一次 AB Mate 电量请求，看哪个有回音
            val probe = (ctx as? android.app.Activity)?.intent?.getStringExtra("bleprobe")
            if (probe != null) {
                Thread {
                    if (probe == "qcy") { qcyProbe(g); return@Thread }
                    Thread.sleep(600)
                    val base = byteArrayOf(0x00, 0x27, 0x01, 0x00, 0x02, 0x01, 0x00)
                    val crcC = HaloProtocol.crc16(base)
                    val variants = listOf(
                        base,
                        base + byteArrayOf(((crcC shr 8) and 0xFF).toByte(), (crcC and 0xFF).toByte()),
                        byteArrayOf(0x00, 0x1e, 0x01, 0x00, 0x02, 0x01, 0x00),
                        byteArrayOf(0x00, 0x27, 0x01, 0x00, 0x02, 0x01, 0x00, 0x00)
                    )
                    for (s in g.services) for (c in s.characteristics) {
                        val nt = c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                                BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                        if (nt) { subscribe(g, c); Thread.sleep(120) }
                    }
                    for (s in g.services) for (c in s.characteristics) {
                        val wr = c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                        if (!wr) continue
                        for ((i, v) in variants.withIndex()) {
                            log(2, "PROBE v$i -> ${c.uuid}")
                            writeChar(g, c, v)
                            Thread.sleep(450)
                        }
                    }
                    // 专门打 0x7033（最像 "写命令/收通知" 的数据通道）
                    val s7033 = g.services.firstOrNull {
                        it.uuid.toString().startsWith("00007033")
                    }
                    log(2, "0x7033 服务 = ${s7033?.uuid}")
                    if (s7033 != null) {
                        for (c in s7033.characteristics) {
                            log(2, "  7033 特征 ${c.uuid} props=${c.properties}")
                            val nt = c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                                    BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
                            if (nt) { subscribe(g, c); Thread.sleep(150) }
                        }
                        val mtuF = HaloProtocol.build(0x01)
                        for (c in s7033.characteristics) {
                            val wr = c.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or
                                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
                            if (!wr) continue
                            log(2, "  写 7033/${c.uuid} 5A00 帧 = " + HaloProtocol.hex(mtuF))
                            writeChar(g, c, mtuF)
                            Thread.sleep(900)
                            runCatching { g.readCharacteristic(c) }
                            Thread.sleep(400)
                        }
                    }
                    runCatching {
                        val a001s = g.services.firstOrNull { it.uuid.toString().startsWith("0000a001") }
                        val w = a001s?.getCharacteristic(UUID.fromString("0000000b-0000-1000-8000-00805f9b34fb"))
                        if (w != null) {
                            log(2, "  写 a001/000B 5A00 帧")
                            writeChar(g, w, HaloProtocol.build(0x01))
                            Thread.sleep(900)
                            val r8 = a001s.getCharacteristic(UUID.fromString("00000008-0000-1000-8000-00805f9b34fb"))
                            if (r8 != null) runCatching { g.readCharacteristic(r8) }
                            Thread.sleep(600)
                        }
                    }
                    log(2, "PROBE 结束")
                    Thread.sleep(400)
                    // 写命令寄存器 → 读回
                    val a001 = g.getService(UUID.fromString("0000a001-0000-1000-8000-00805f9b34fb"))
                    val f0b = a001?.getCharacteristic(UUID.fromString("0000000b-0000-1000-8000-00805f9b34fb"))
                    val f09 = a001?.getCharacteristic(UUID.fromString("00000009-0000-1000-8000-00805f9b34fb"))
                    val f08 = a001?.getCharacteristic(UUID.fromString("00000008-0000-1000-8000-00805f9b34fb"))
                    val f1001 = a001?.getCharacteristic(UUID.fromString("00001001-0000-1000-8000-00805f9b34fb"))
                    val f1003 = a001?.getCharacteristic(UUID.fromString("00001003-0000-1000-8000-00805f9b34fb"))
                    if (f0b != null && f08 != null) {
                        log(2, "--- 写 0x000B / 读 0x000B ---")
                        for (tag in intArrayOf(1, 2, 4, 6, 8)) {
                            val f = byteArrayOf(0x00, 0x27, 0x01, 0x00, 0x02, tag.toByte(), 0x00)
                            log(2, "W0B tag=$tag")
                            writeChar(g, f0b, f)
                            Thread.sleep(600)
                            g.readCharacteristic(f0b); Thread.sleep(450)
                            g.readCharacteristic(f08); Thread.sleep(450)
                        }
                        log(2, "--- 再试 0x1001 ---")
                        for (tag in intArrayOf(1, 8)) {
                            val f = byteArrayOf(0x00, 0x27, 0x01, 0x00, 0x02, tag.toByte(), 0x00)
                            log(2, "W1001 tag=$tag")
                            if (f1001 != null) writeChar(g, f1001, f)
                            Thread.sleep(600)
                            g.readCharacteristic(f0b); Thread.sleep(450)
                            f1003?.let { g.readCharacteristic(it); Thread.sleep(450) }
                        }
                        log(2, "--- 对照结束 ---")
                    }
                    log(2, "开始读取所有可读特征")
                    for (s2 in g.services) for (c in s2.characteristics) {
                        val rd = c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
                        if (!rd) continue
                        log(2, "READ 请求 ${c.uuid}")
                        try { g.readCharacteristic(c) } catch (e: Exception) { log(3, "读失败 ${e.message}") }
                        Thread.sleep(400)
                    }
                }.also { it.isDaemon = true }.start()
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtuSize: Int, status: Int) {
            ui { mtu = mtuSize }
            log(2, "MTU=$mtuSize")
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            handle(value, ch.uuid.toString())
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION")
            ch.value?.let { handle(it, ch.uuid.toString()) }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            log(1, "READ ${ch.uuid.toString().take(8)} = ${HaloProtocol.hex(value)}")
            if (status == 0) parseByUuid(ch.uuid.toString(), value)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) log(3, "写失败 status=$status")
        }
    }

    private fun handle(raw: ByteArray, from: String = "") {
        if (from.isNotEmpty()) parseByUuid(from, raw)
        val f = HaloProtocol.parse(raw)
        ui { logs.add(LogLine(now(), 1, "RX[$from] " + HaloProtocol.hex(raw))) }
        if (f == null) { log(3, "  帧不合法"); return }
        log(2, "  cmd=0x%02X crc=%s".format(f.cmd, if (f.crcOk) "OK" else "BAD"))
        if (f.payload.isEmpty()) return
        val fields = HaloProtocol.tlvs(f.payload)
        if (fields.isEmpty()) {
            log(2, "  " + HaloProtocol.hex(f.payload))
            return
        }
        for ((k, v) in fields) {
            val name = HaloProtocol.FIELD_NAME[k]
            val s = HaloProtocol.text(v)
            if (name != null) {
                ui { info[name] = s }
                log(2, "  $name = $s")
            } else {
                log(2, "  0x%02X = %s".format(k, s))
            }
        }
    }

    private fun subscribe(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        g.setCharacteristicNotification(ch, true)
        ch.getDescriptor(UUID.fromString(HaloProtocol.CCCD))?.let { d ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION")
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(d)
            }
            log(2, "订阅 ${ch.uuid}")
        }
    }

    private fun writeChar(g: BluetoothGatt, ch: BluetoothGattCharacteristic, data: ByteArray) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(ch, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
            } else {
                @Suppress("DEPRECATION")
                run {
                    ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    ch.value = data
                    g.writeCharacteristic(ch)
                }
            }
        } catch (e: Exception) { log(3, "写 ${ch.uuid} 失败: ${e.message}") }
    }

    private fun now() = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())

    // ---------------- 发送 ----------------
    fun send(pkt: ByteArray) {
        val g = gatt ?: run { log(3, "未连接"); return }
        val ch = writeChr ?: run { log(3, "无可写特征"); return }
        log(0, "TX " + HaloProtocol.hex(pkt))
        val noRsp = ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val chunk = (mtu - 3).coerceAtLeast(20)
        var off = 0
        while (off < pkt.size) {
            val end = minOf(off + chunk, pkt.size)
            val part = pkt.copyOfRange(off, end)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    g.writeCharacteristic(
                        ch, part,
                        if (noRsp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    )
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        ch.writeType = if (noRsp) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        ch.value = part
                        g.writeCharacteristic(ch)
                    }
                }
            } catch (e: SecurityException) {
                log(3, "无权限: ${e.message}")
                return
            }
            off = end
        }
    }

    fun sendCmd(cmd: Int) = send(HaloProtocol.build(cmd))

    /** 支持 "07" 或完整帧 "5A00..." */
    fun sendRaw(input: String) {
        val v = input.replace(" ", "").replace("\n", "").trim()
        if (v.isEmpty() || v.length % 2 != 0) { log(3, "hex 长度不对"); return }
        val bytes = runCatching {
            v.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        }.getOrNull() ?: run { log(3, "hex 解析失败"); return }
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) == 0xFF) { sendCmdFrame(bytes); return }
        if (bytes.isNotEmpty() && (bytes[0].toInt() and 0xFF) == 0x5A) send(bytes)
        else send(HaloProtocol.build(bytes[0].toInt() and 0xFF, bytes.copyOfRange(1, bytes.size)))
    }

    fun disconnect() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        ui { phase = Phase.Idle; hasHaloService = false }
    }

    // ================= QCY / WuQi 公版协议探针 =================
    // 帧格式: FF <bodyLen> <cmdId> <paramLen> <params...>   bodyLen = 2 + paramLen
    // 命令码来自官方 QCY DataBean（QCYbutMOD 项目反编译所得）
    private fun qcyProbe(g: BluetoothGatt) {
        fun f(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
        fun hex(b: ByteArray) = HaloProtocol.hex(b)

        val s7033 = g.services.firstOrNull { it.uuid.toString().startsWith("00007033") }
        log(2, "=== QCY 探针开始, 7033 服务=${s7033?.uuid} ===")
        if (s7033 == null) { log(3, "没有 7033 服务，退出"); return }

        // 1) 订阅所有通知特征
        for (c in s7033.characteristics) {
            val nt = c.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or
                    BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            log(2, "  7033/${c.uuid.toString().take(8)} props=0x${Integer.toHexString(c.properties)} 可通知=$nt")
            if (nt) { subscribe(g, c); Thread.sleep(250) }
        }

        val w1001 = s7033.getCharacteristic(UUID.fromString("00001001-0000-1000-8000-00805f9b34fb"))
        val w2001 = s7033.getCharacteristic(UUID.fromString("00002001-0000-1000-8000-00805f9b34fb"))
        log(2, "  1001=${w1001 != null} 2001=${w2001 != null}")

        // 2) 请求全部数据 (cmdId 0xFE)  —— 纯读，不改配置
        val all = f(0xFF, 0x03, 0xFE, 0x01, 0x00)

        // 重点：a001 服务下也有一组 1001/1002，且 1002 可读出的正是状态帧
        val a001s0 = g.services.firstOrNull { it.uuid.toString().startsWith("0000a001") }
        val a1001 = a001s0?.getCharacteristic(UUID.fromString("00001001-0000-1000-8000-00805f9b34fb"))
        val a1002 = a001s0?.getCharacteristic(UUID.fromString("00001002-0000-1000-8000-00805f9b34fb"))
        val a1003 = a001s0?.getCharacteristic(UUID.fromString("00001003-0000-1000-8000-00805f9b34fb"))
        log(2, "  a001: 1001=${a1001 != null} 1002=${a1002 != null} 1003=${a1003 != null}")
        if (a1002 != null) { subscribe(g, a1002); Thread.sleep(300) } else { log(3, "  a001/1002 为 null！getCharacteristic 命中了 7033 的") }
        if (a1003 != null) { subscribe(g, a1003); Thread.sleep(200) }

        log(2, "TX(a001/1001) 请求全部数据 = ${hex(all)}")
        if (a1001 != null) writeChar(g, a1001, all) else log(3, "  a001/1001 为 null")
        Thread.sleep(1800)

        log(2, "TX(7033/1001) 请求全部数据 = ${hex(all)}")
        if (w1001 != null) writeChar(g, w1001, all)
        Thread.sleep(1200)

        // 3) 查电量 (cmdId 0x2F)
        val bat = f(0xFF, 0x03, 0x2F, 0x01, 0x00)
        log(2, "TX(1001) 查电量 = ${hex(bat)}")
        if (w1001 != null) writeChar(g, w1001, bat)
        Thread.sleep(1500)

        // 4) 若 1001 无回音，换 2001 再试一次
        log(2, "TX(2001) 请求全部数据（备用通道）")
        if (w2001 != null) writeChar(g, w2001, all)
        Thread.sleep(1500)

        // 5) 直接读状态特征（不看通知也能拿数据）
        val a001 = g.services.firstOrNull { it.uuid.toString().startsWith("0000a001") }
        if (a001 != null) {
            for (u in listOf("00000008", "00000007", "0000000b", "0000000d", "00000009", "00001002")) {
                val c = a001.getCharacteristic(UUID.fromString("$u-0000-1000-8000-00805f9b34fb"))
                if (c == null) { log(2, "  $u 不存在"); continue }
                val rd = c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
                if (!rd) { log(2, "  $u 不可读"); continue }
                log(2, "READ 请求 $u")
                runCatching { g.readCharacteristic(c) }
                Thread.sleep(500)
            }
        }
        log(2, "=== QCY 探针结束 ===")
    }


    // ================= QCY / WuQi 公版协议 =================
    // 帧: FF <bodyLen> <cmdId> <paramLen> <params...>   bodyLen = 2 + paramLen
    // 命令码与取值来源: 官方 QCY DataBean（QCYbutMOD 项目反编译所得）

    private fun charOf(svcPrefix: String, charShort: String): BluetoothGattCharacteristic? {
        val g = gatt ?: return null
        val svc = g.services.firstOrNull { it.uuid.toString().startsWith(svcPrefix) } ?: return null
        return svc.getCharacteristic(UUID.fromString("$charShort-0000-1000-8000-00805f9b34fb"))
    }

    /** 当前生效的档案（认不出来就用兜底） */
    private val activeProfile: DeviceProfile get() = profile ?: store.fallback

    /**
     * 命令 → 帧 → 写入。控制类操作全部走这里，不再直接拼字节。
     * 换机型时改的是 profile（写哪个特征），换协议时改的是 codec（怎么拼帧）。
     */
    private fun exec(cmd: Command) {
        val frames = codec.encode(cmd, activeProfile)
        if (frames.isEmpty()) { log(3, "命令无对应帧: $cmd"); return }
        sendFrames(frames)
    }

    private fun readOne(charShort: String) {
        val g = gatt ?: return
        val c = charOf(activeProfile.wire.statusService, charShort)
        if (c == null) { log(3, "读 $charShort：特征不存在"); return }
        runCatching { g.readCharacteristic(c) }.onFailure { log(3, "读 $charShort 失败: " + it.message) }
    }

    /** 一次性把电量/型号/固件/EQ/状态帧全部读回来；读取顺序由 profile 决定 */
    fun refreshAll() {
        val order = activeProfile.wire.readOrder
        Thread {
            log(2, "-- 读取状态 --")
            for (u in order) {
                readOne(u)
                Thread.sleep(420)
            }
            ui { synced = true }
            log(2, "-- 状态读取完成 --")
        }.also { it.isDaemon = true }.start()
    }

    /**
     * 把编好的帧写到 profile 指定的特征。
     * FF 命令默认同时发 7033/1001 与 a001/1001（这台耳机两处都收，发一处偶尔丢）。
     */
    private fun sendFrames(frames: List<Frame>) {
        val g = gatt ?: return
        Thread {
            var n = 0
            for (fr in frames) {
                var sent = 0
                for (svc in fr.servicePrefixes) {
                    val c = charOf(svc, fr.charShort) ?: continue
                    writeChar(g, c, fr.bytes)
                    sent++
                    n++
                    Thread.sleep(120)
                }
                if (sent == 0) log(3, "没有可写特征 ${fr.servicePrefixes}/${fr.charShort}")
            }
            frames.firstOrNull()?.let { log(0, "TX(${n}路) " + HaloProtocol.hex(it.bytes)) }
        }.also { it.isDaemon = true }.start()
    }

    /** 已是完整 FF 帧（用户手输 hex / 探针），直接按当前档案的目标写出去 */
    private fun sendCmdFrame(f: ByteArray) {
        sendFrames(listOf(Frame(activeProfile.wire.writeServices, activeProfile.wire.writeChar, f)))
    }

    /**
     * 降噪设置。
     * 头字节含义（物奇/QCY 公版）：
     *   0x4x = 安静档位 lv1..3；0x5x = 日常工作 lv1..3；0x6x = 嘈杂环境 lv1..3
     *   0xAx = 通透；0x02 = 关闭
     */
    fun setAnc(mode: Int, level: Int = -1) {
        val lv = (if (level in 1..3) level else ancLevel).coerceIn(1, 3)
        val label = when (mode) {
            1 -> "降噪·" + when (lv) { 1 -> "弱"; 2 -> "中"; else -> "强" }
            2 -> "通透"
            else -> "关闭"
        }
        log(2, "设置降噪 -> " + label)
        // 乐观更新：立即反映到 UI（滑块/角色图马上切换），回读稍后校正
        ui { ancMode = mode; if (mode == 1 && level in 1..3) ancLevel = level }
        exec(Command.SetAnc(mode, lv))
        refreshLater()
    }

    fun setGame(on: Boolean) {
        log(2, "游戏模式 -> " + (if (on) "开" else "关"))
        ui { gameOn = on }
        exec(Command.SetGame(on))
        refreshLater()
    }

    /** EQ 预设：直接写 profile 指定的 EQ 特征（这台是 a001/000B） */
    fun setEq(type: Int) {
        log(2, "EQ 预设 -> " + type)
        exec(Command.SetEqPreset(type))
        refreshLater()
    }

    // ============================================================
    // 0.9.0 新增：0x17 新协议 + 实验命令（2026-12-01）
    // 依据 QCYbutMOD / QCY 官方 ANCSettingDataBean，见 CAPABILITIES.md
    // ============================================================

    /** 实验状态：最近一次试验的结果描述，显示在 UI 上 */
    var lastProbe by mutableStateOf(""); private set

    /**
     * 0x17 ANC_SETTING —— 三字节 [mode, subScene, level]
     *   mode: 2=关 / 1=降噪 / 3=通透
     *   降噪 subScene: 1室内 2通勤 3嘈杂 4抗风 5自适应；level 0..2
     *   通透 subScene: 1标准 2人声增强；标准 level 1..6
     */
    fun setAncV2(mode: Int, sub: Int, level: Int) {
        val label = when (mode) {
            2 -> "关"
            1 -> "降噪·" + when (sub) {
                1 -> "室内"; 2 -> "通勤"; 3 -> "嘈杂"; 4 -> "抗风"; 5 -> "自适应"; else -> "场景$sub"
            } + "·深度" + (level + 1)
            else -> "通透·" + if (sub == 2) "人声增强" else "标准·" + level + "档"
        }
        ui { lastProbe = "0x17 -> $label" }
        log(2, "[0x17] -> $label")
        exec(Command.SetAncV2(mode, sub, level))
        refreshLater()
    }

    /** 通透 6 档（0x17 正规路径，替代 0x0C 的 A1~A6） */
    fun setTransV2(n: Int) = setAncV2(3, 1, n.coerceIn(1, 6))

    /** 降噪场景 + 深度（depth 1..3 → 硬件 0..2） */
    fun setAncSceneV2(scene: Int, depth: Int) = setAncV2(1, scene, (depth - 1).coerceIn(0, 2))

    /** 通用实验命令：发一条 FF 帧并记录 */
    fun probe(label: String, cmd: Int, vararg params: Int) {
        ui { lastProbe = label }
        log(2, "[试验] $label")
        exec(Command.Raw(qcyCodec.frame(cmd, *params)))
    }

    /** 按键映射：直写 profile 指定的按键特征（这台是 a001/000D），2 字节 [keyId, funcId] */
    fun writeKeyMap(keyId: Int, funcId: Int) {
        ui { lastProbe = "按键映射 key=$keyId func=$funcId" }
        log(2, "[试验] 按键映射 $keyId -> $funcId")
        exec(Command.SetKeyMap(keyId, funcId))
        refreshLater()
    }

    /** 设备改名（≤20 字节 UTF-8）。⚠️ 改完可能连不上，需重新配对 */
    fun renameDevice(name: String) {
        ui { lastProbe = "改名 -> $name" }
        log(2, "[试验] 改名 -> $name（建议之后重新配对）")
        exec(Command.Rename(name))
    }

    /**
     * EQ 带真实增益：11 字节 [type, g0..g9]
     * ⚠️ 2026-11-30 曾因短包误写 000B 产生刺耳噪音，长度由 profile.eqLength 强制保证
     */
    fun setEqGain(type: Int, gains: IntArray) {
        ui { lastProbe = "EQ type=$type gains=${gains.joinToString(",")}" }
        log(2, "[EQ+] type=$type gains=${gains.joinToString(",")}")
        exec(Command.SetEqGain(type, gains))
        refreshLater()
    }

    /** EQ 恢复平坦（type=1 全零），出噪音时一键救回 */
    fun resetEqFlat() {
        setEqGain(1, IntArray(10))
        log(2, "[EQ+] 已发送平坦恢复（type=1，全 0）")
    }

    /**
     * 诊断：把 a001 下还能读的特征全读一遍，结果打印到日志。
     * 用途：000D（按键映射）是唯一还没挖的可写特征，先看清它当前内容再改。
     */
    fun dumpChars() {
        val g = gatt ?: return
        log(2, "-- 特征转储开始 --")
        Thread {
            for (u in listOf("0000000d", "00001003", "0000000f", "00000009", "0000000b", "00000007")) {
                val c = charOf("0000a001", u)
                if (c == null) { log(2, "  $u：不存在"); continue }
                val canRead = c.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0
                if (!canRead) { log(2, "  $u：不可读"); continue }
                log(2, "  READ $u")
                runCatching { g.readCharacteristic(c) }.onFailure { log(3, "  读 $u 失败: " + it.message) }
                Thread.sleep(650)
            }
            log(2, "-- 特征转储结束 --")
        }.also { it.isDaemon = true }.start()
    }

    /** 写入后等 700ms 再读一次，让界面和耳机真实状态对齐 */
    private fun refreshLater() {
        Thread {
            Thread.sleep(700)
            refreshAll()
        }.also { it.isDaemon = true }.start()
    }

    private fun parseByUuid(uuidStr: String, v: ByteArray) {
        val u = uuidStr.take(8).lowercase()
        if (codec.decode(u, v, activeProfile, sink)) return
        // 本协议族还没定义的、但调试时值得看一眼的特征
        when (u) {
            "0000000d", "00001003", "0000000f" ->
                log(1, "$u = " + HaloProtocol.hex(v) + "  (" + v.size + " 字节)")
        }
    }

}
