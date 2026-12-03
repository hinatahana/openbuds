package dev.atri.openbuds.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver

/**
 * 蓝牙权限的唯一真相源。
 *
 * 之前的问题：权限检查和请求写在 Composable 里、只挂在一条入口上，
 * 连接弹窗里的「开始扫描」直接调 ble.startScan() —— 清除应用数据后运行时权限被撤销，
 * SecurityException 无人捕获，直接闪退。
 *
 * 现在：任何要碰蓝牙的动作，先问 [BlePermController.status]；
 * 不是 Granted 就只显示引导卡片，物理上不存在"绕过权限去调 BLE"的路径。
 */
val BLE_PERMISSIONS: Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

enum class BlePermStatus {
    /** 已授权，可以扫描 */
    Granted,

    /** 还没授权，但系统仍允许弹系统对话框 */
    Requestable,

    /** 已被永久拒绝（系统不再弹框），只能去设置页开 */
    Blocked,
}

class BlePermController(
    val status: BlePermStatus,
    val request: () -> Unit,
    val openSettings: () -> Unit,
)

fun blePermissionsGranted(ctx: Context): Boolean =
    BLE_PERMISSIONS.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

@Composable
fun rememberBlePermission(): BlePermController {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(blePermissionsGranted(ctx)) }
    var asked by rememberSaveable { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        asked = true
        granted = result.isNotEmpty() && result.values.all { it }
    }

    // 从系统设置页返回时重新读一次（用户可能刚在设置里打开）
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) granted = blePermissionsGranted(ctx)
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    val activity = ctx.findActivity()
    val canAskAgain = activity != null && BLE_PERMISSIONS.any {
        ActivityCompat.shouldShowRequestPermissionRationale(activity, it)
    }
    val status = when {
        granted -> BlePermStatus.Granted
        // 请求过一次、系统又不再给弹框 → 视为永久拒绝
        asked && !canAskAgain -> BlePermStatus.Blocked
        else -> BlePermStatus.Requestable
    }

    return BlePermController(
        status = status,
        request = { launcher.launch(BLE_PERMISSIONS) },
        openSettings = {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", ctx.packageName, null)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    )
}

/**
 * 权限引导卡片：讲清楚"要什么权限、干什么用、怎么开"。
 * 只在未授权时出现；点击按钮才触发系统权限框（首次必须由用户手势发起）。
 */
@Composable
fun BlePermNotice(perm: BlePermController, modifier: Modifier = Modifier) {
    if (perm.status == BlePermStatus.Granted) return
    val cs = MaterialTheme.colorScheme
    val blocked = perm.status == BlePermStatus.Blocked

    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(cs.secondaryContainer.copy(alpha = .55f))
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(cs.primary.copy(alpha = .14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Filled.Lock, null,
                    tint = cs.primary, modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    if (blocked) "蓝牙权限已被关闭" else "需要蓝牙权限",
                    fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = cs.onSurface
                )
                Text(
                    if (blocked) "请在系统设置里重新开启"
                    else "用于搜索附近的耳机",
                    fontSize = 12.sp, color = cs.onSurfaceVariant
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            if (blocked)
                "设置 → 权限 → 附近的设备，勾选为「允许」。回来后会自动刷新。"
            else
                "搜索和连接耳机需要「附近的设备」权限。应用只用它扫描蓝牙设备，" +
                    "不做定位，也不会上传任何位置信息。",
            fontSize = 12.sp, lineHeight = 17.sp, color = cs.onSurfaceVariant
        )

        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { if (blocked) perm.openSettings() else perm.request() },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.height(40.dp)
            ) {
                Text(
                    if (blocked) "前往设置" else "授予权限",
                    fontSize = 13.5.sp, fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var c: Context = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}
