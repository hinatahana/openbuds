package dev.atri.openbuds

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID

/**
 * 经典蓝牙 SPP 通道（AB Mate 协议）
 *
 * 帧: seq低4位 / 0x27 / type / 0x00 / len / TLV...
 *   type: 1=请求 2=响应 3=通知
 *   TLV:  tag(1) len(1) value(n)
 *
 * 已知 tag: 1=电量请求 2=固件版本 4=EQ 6=音量 8=工作模式(降噪)
 */
@SuppressLint("MissingPermission")
class HaloSpp(private val ctx: Context) {

    companion object {
        val SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        val SPP_CUSTOM = UUID.fromString("B6632277-0642-458B-A7A0-23FB1DC92C93")
        const val MAGIC = 0x27
        const val T_CMD = 1
        const val T_RSP = 2
        const val T_NTF = 3
    }

    var connected by mutableStateOf(false); private set
    var peerName by mutableStateOf(""); private set
    val logs = mutableStateListOf<HaloBle.LogLine>()
    val values = androidx.compose.runtime.mutableStateMapOf<String, String>()

    private val main = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter? =
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private var socket: BluetoothSocket? = null
    private var seq = 0
    private var reader: Thread? = null
    private var lastSend = ByteArray(0)

    fun log(kind: Int, msg: String) {
        android.util.Log.d("HaloSpp", msg)
        runCatching {
            val f = java.io.File(ctx.filesDir, "halo.log")
            f.appendText(msg + "\n")
        }
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        main.post {
            logs.add(HaloBle.LogLine(t, kind, msg))
            if (logs.size > 400) logs.removeRange(0, logs.size - 400)
        }
    }

    fun bonded(): List<BluetoothDevice> =
        runCatching { adapter?.bondedDevices?.toList().orEmpty() }.getOrDefault(emptyList())

    fun connectByName(fragment: String = "LINKLIKE"): Boolean {
        val dev = bonded().firstOrNull { (it.name ?: "").contains(fragment, true) }
        if (dev != null) { Thread { connect(dev) }.also { it.isDaemon = true }.start(); return true }

        // 没配对上：扫经典蓝牙，边扫边连
        log(2, "没有已配对的 $fragment，开始经典蓝牙发现（约 12s）")
        val filter = android.content.IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        var done = false
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: android.content.Intent?) {
                when (intent?.action) {
                    BluetoothDevice.ACTION_FOUND -> {
                        @Suppress("DEPRECATION")
                        val d = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                        val n = runCatching { d.name }.getOrNull().orEmpty()
                        val rssi = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, 0.toShort())
                        log(2, "经典发现 ${n.ifEmpty { "?" }} ${d.address} rssi=$rssi")
                        if (!done && n.contains(fragment, true)) {
                            done = true
                            runCatching { adapter?.cancelDiscovery() }
                            runCatching { ctx.unregisterReceiver(this) }
                            Thread { ensureBondedThen(d) { connect(d) } }.also { it.isDaemon = true }.start()
                        }
                    }
                    BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                        if (!done) log(3, "经典发现结束，没找到 $fragment")
                        runCatching { ctx.unregisterReceiver(this) }
                    }
                }
            }
        }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33)
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            else
                ctx.registerReceiver(receiver, filter)
        }.onFailure { log(3, "注册广播失败: ${it.message}") }
        runCatching { adapter?.startDiscovery() }.onFailure { log(3, "开始发现失败: ${it.message}") }
        return true
    }

    private var connecting = false

    /** 先完成系统配对（bond），再执行动作。未配对时耳机只开放基础串口，不开放控制协议。 */
    private fun ensureBondedThen(dev: BluetoothDevice, action: () -> Unit) {
        val st = runCatching { dev.bondState }.getOrDefault(BluetoothDevice.BOND_NONE)
        log(2, "配对状态 bondState=$st（10=未配对 11=配对中 12=已配对）")
        if (st == BluetoothDevice.BOND_BONDED) { action(); return }

        val filter = android.content.IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        var fired = false
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: android.content.Intent?) {
                @Suppress("DEPRECATION")
                val d = intent?.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                if (d.address != dev.address) return
                val s2 = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
                log(2, "配对状态变化 -> $s2")
                if (s2 == BluetoothDevice.BOND_BONDED) {
                    if (fired) return
                    fired = true
                    runCatching { ctx.unregisterReceiver(this) }
                    log(2, "✅ 配对成功，开始连接")
                    Thread.sleep(600)
                    action()
                } else if (s2 == BluetoothDevice.BOND_NONE) {
                    fired = true
                    runCatching { ctx.unregisterReceiver(this) }
                    log(3, "❌ 配对失败/被取消")
                }
            }
        }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33)
                ctx.registerReceiver(r, filter, Context.RECEIVER_EXPORTED)
            else ctx.registerReceiver(r, filter)
        }
        val ok = runCatching { dev.createBond() }.getOrDefault(false)
        log(2, "发起配对 createBond=$ok")
        if (!ok) runCatching { ctx.unregisterReceiver(r) }
    }

    fun connect(dev: BluetoothDevice): Boolean {
        if (connecting) { log(3, "已在连接中，忽略重复请求"); return false }
        connecting = true
        try { return connectInner(dev) } finally { connecting = false }
    }

    private fun connectInner(dev: BluetoothDevice): Boolean {
        close()
        log(2, "SPP 连接 ${dev.name} ${dev.address}")
        runCatching { adapter?.cancelDiscovery() }

        // 依次尝试：SDP 标准 SPP → 反射 RFCOMM 通道 1..5
        // （未配对时 SDP 查询常卡死，反射通道多半能直连）
        val attempts = ArrayList<Pair<String, () -> BluetoothSocket>>()
        attempts.add("SDP B6632277" to { dev.createRfcommSocketToServiceRecord(SPP_CUSTOM) })
        attempts.add("SDP 1101" to { dev.createRfcommSocketToServiceRecord(SPP) })
        for (ch in intArrayOf(1, 2, 3, 4, 5)) {
            attempts.add("chan$ch" to {
                val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(dev, ch) as BluetoothSocket
            })
        }

        for ((label, factory) in attempts) {
            var s: BluetoothSocket? = null
            try {
                s = factory()
                s.connect()
                socket = s
                connected = true
                peerName = dev.name ?: dev.address
                log(2, "SPP 已连接（$label）")
                startReader()
                // 协议已确认走 BLE 的 FF 帧，SPP 不再自动发探测帧（避免往耳机灌垃圾数据）
                // autoProbe()
                return true
            } catch (e: Exception) {
                log(3, "$label 失败: ${e.message}")
                runCatching { s?.close() }
                // SDP 超时后立刻换反射通道，不等下一轮
                Thread.sleep(150)
            }
        }
        connected = false
        log(3, "所有通道都失败，可能需要先配对")
        return false
    }

    private fun startReader() {
        val s = socket ?: return
        reader = Thread {
            val buf = ByteArray(1024)
            val acc = ArrayList<Byte>()
            try {
                val ins = s.inputStream
                while (connected) {
                    val n = ins.read(buf)
                    if (n <= 0) break
                    log(1, "RAW(" + n + ") " + HaloProtocol.hex(buf.copyOf(n)))
                    for (i in 0 until n) acc.add(buf[i])
                    // 按 header 里的 len 切帧
                    while (acc.size >= 5) {
                        val len = acc[4].toInt() and 0xFF
                        if (acc.size < 5 + len) break
                        val frame = ByteArray(5 + len) { acc[it] }
                        repeat(5 + len) { acc.removeAt(0) }
                        onFrame(frame)
                    }
                }
            } catch (e: Exception) {
                log(3, "读线程结束: ${e.message}")
            }
            main.post { connected = false }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun onFrame(f: ByteArray) {
        log(1, "RX " + HaloProtocol.hex(f))
        val type = f[2].toInt() and 0xFF
        if (type != T_RSP && type != T_NTF) return
        val payload = f.copyOfRange(5, f.size)
        var i = 0
        while (i + 2 <= payload.size) {
            val tag = payload[i].toInt() and 0xFF
            val len = payload[i + 1].toInt() and 0xFF
            if (i + 2 + len > payload.size) break
            val v = payload.copyOfRange(i + 2, i + 2 + len)
            val name = TAG_NAME[tag] ?: "tag$tag"
            val text = when {
                tag == 2 && v.size >= 4 -> String.format("%d.%d.%d.%d",
                    v[3].toInt() and 0xFF, v[2].toInt() and 0xFF, v[1].toInt() and 0xFF, v[0].toInt() and 0xFF)
                else -> if (v.all { it.toInt() in 32..126 } && v.isNotEmpty())
                    String(v, Charsets.US_ASCII) else HaloProtocol.hex(v)
            }
            log(2, "  $name($tag) len=$len = $text")
            main.post { values[name] = text }
            if (tag == 8 && len == 1) main.post { values["降噪模式"] = ANC_NAME[v[0].toInt()] ?: "${v[0]}" }
            i += 2 + len
        }
    }

    private fun autoProbe() {
        val act = ctx as? android.app.Activity
        val brute = act?.intent?.getStringExtra("brute") != null
        Thread {
            val mode = runCatching {
                java.io.File(ctx.filesDir, "probe.txt").readText().trim()
            }.getOrDefault("")
            log(2, "探针模式=[$mode]")
            if (mode == "z5a") {
                log(2, "【5A00 模式】发交接包协议帧")
                for (cmd in intArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)) {
                    val f = HaloProtocol.build(cmd)
                    log(2, "5A TX cmd=0x%02x".format(cmd))
                    sendRaw(f)
                    Thread.sleep(700)
                }
                log(2, "【5A00 模式】结束")
                return@Thread
            }
            if (mode == "listen") {
                log(2, "【监听】不发任何数据，静听 12 秒…")
                Thread.sleep(12000)
                log(2, "【监听】结束")
                return@Thread
            }
            Thread.sleep(500)
            // 中科蓝讯 ABMate 公版协议：必须先发 INFO_MTU 询问最大包长，
            // 固件才会响应其它指令。否则一律回 01 fa（拒绝）。
            seq = 0
            log(2, "① INFO_MTU 询问最大包长")
            sendRaw(byteArrayOf(0x00, 0x27, 0x01, 0x00, 0x02, 0xFF.toByte(), 0x00))
            Thread.sleep(1000)
            if (brute) {
                // 试命令码层：cmd 0..0x40，payload 空
                log(2, "开始 cmd 扫描 0x00..0x40（空 payload）")
                for (c in 0..0x40) {
                    val f = byteArrayOf((seq and 0x0F).toByte(), c.toByte(), 0x01, 0x00, 0x00)
                    seq = (seq + 1) and 0x0F
                    sendRaw(f)
                    Thread.sleep(260)
                }
                log(2, "cmd 扫描结束")
            } else {
                // 慢速单点：给固件足够时间，避免响应错位
                for (t in intArrayOf(1, 2, 3, 4, 6, 8)) {
                    log(2, "→ 单独请求 tag=$t")
                    sendTlv(t)
                    Thread.sleep(1200)
                }
                log(2, "③ 单点探测结束")
            }
        }.also { it.isDaemon = true }.start()
    }

    /** 发送一个 TLV 请求 */
    fun sendTlv(tag: Int, value: ByteArray = ByteArray(0)) {
        val payload = byteArrayOf(0x00, 0x00) // 占位，下面填
        val tlv = byteArrayOf(tag.toByte(), value.size.toByte()) + value
        val frame = byteArrayOf(
            (seq and 0x0F).toByte(),
            MAGIC.toByte(),
            T_CMD.toByte(),
            0x00,
            tlv.size.toByte()
        ) + tlv
        seq = (seq + 1) and 0x0F
        sendRaw(frame)
    }

    fun sendHex(input: String) {
        val v = input.replace(" ", "").trim()
        if (v.length % 2 != 0 || v.isEmpty()) { log(3, "hex 长度不对"); return }
        val bytes = runCatching { v.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }.getOrNull()
            ?: run { log(3, "hex 解析失败"); return }
        sendRaw(bytes)
    }

    private fun sendRaw(b: ByteArray) {
        val s = socket ?: run { log(3, "SPP 未连接"); return }
        try {
            s.outputStream.write(b)
            s.outputStream.flush()
            lastSend = b
            log(0, "TX " + HaloProtocol.hex(b))
        } catch (e: Exception) {
            log(3, "发送失败: ${e.message}")
        }
    }

    fun resend() {
        if (lastSend.isNotEmpty()) sendRaw(lastSend)
    }

    fun close() {
        connected = false
        runCatching { socket?.close() }
        socket = null
        reader = null
    }

    val TAG_NAME = mapOf(
        1 to "电量", 2 to "固件", 3 to "?", 4 to "EQ", 5 to "?", 6 to "音量",
        7 to "?", 8 to "工作模式", 0x21 to "音乐控制", 0x24 to "恢复出厂",
        0x25 to "工作模式2", 0x32 to "空间音频", 0x33 to "多点连接"
    )

    val ANC_NAME = mapOf(0 to "关闭", 1 to "降噪", 2 to "通透", 3 to "自适应")
}
