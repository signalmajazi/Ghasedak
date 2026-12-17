package ir.ghasedak.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import ir.ghasedak.app.R
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.net.Net
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.theme.LocalG
import ir.ghasedak.app.ui.theme.appBackgroundBrush
import kotlinx.coroutines.delay

/**
 * First screen of the app, like ShareIt's "آماده سازی ها": only Wi-Fi needs
 * to be on. Every permission is optional here — each screen asks for the one
 * it needs when (and if) the user uses that feature — so nothing blocks
 * entering the app.
 */
@Composable
fun SetupGate(core: Core, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val specs = remember { requiredPermissionSpecs() }

    var tick by remember { mutableIntStateOf(0) }
    var entered by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(setOf<String>()) }

    val wifiOn = remember(tick) { isWifiOn(context) }
    val mobileDataOn = remember(tick) { Net.mobileDataActive(context) }
    val items = remember(tick, asked) {
        specs.map { spec ->
            val granted = ContextCompat.checkSelfPermission(context, spec.permission) ==
                PackageManager.PERMISSION_GRANTED
            // Already asked in this session and Android will not show the
            // dialog again: the user has to flip it in app settings.
            val needsSettings = !granted && spec.permission in asked && activity != null &&
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, spec.permission)
            PermissionItem(spec, granted, needsSettings)
        }
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> tick++ }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }

    // Poll while the checklist is on screen so toggling Wi-Fi in the quick
    // panel is picked up right away.
    LaunchedEffect(entered) {
        while (!entered) {
            delay(700)
            tick++
        }
    }

    if (entered) {
        content()
        return
    }

    SetupScreen(
        wifiOn = wifiOn,
        mobileDataOn = mobileDataOn,
        items = items,
        onEnableWifi = {
            // With SIM internet on, the Internet panel has both switches
            // (Wi-Fi and mobile data) in one place: one panel, fewer taps.
            if (mobileDataOn) Net.openInternetPanel(context) else enableWifi(context)
        },
        onDisableMobileData = { Net.openInternetPanel(context) },
        onRequestPermission = { item ->
            asked = asked + item.spec.permission
            runCatching { launcher.launch(item.spec.permission) }
        },
        onOpenSettings = { openAppSettings(context) },
        onContinue = { if (isWifiOn(context)) entered = true }
    )
}

@Composable
private fun SetupScreen(
    wifiOn: Boolean,
    mobileDataOn: Boolean,
    items: List<PermissionItem>,
    onEnableWifi: () -> Unit,
    onDisableMobileData: () -> Unit,
    onRequestPermission: (PermissionItem) -> Unit,
    onOpenSettings: () -> Unit,
    onContinue: () -> Unit
) {
    val c = LocalG.current
    Box(
        Modifier
            .fillMaxSize()
            .background(appBackgroundBrush())
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(24.dp))
            Image(
                painter = painterResource(R.drawable.ic_launcher_preview),
                contentDescription = null,
                modifier = Modifier.size(84.dp)
            )
            Spacer(Modifier.height(14.dp))
            Text(
                "آماده‌سازی‌ها",
                style = MaterialTheme.typography.headlineMedium,
                color = c.text,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "فقط وای‌فای لازم است؛ بقیهٔ موارد اختیاری‌اند و هر وقت لازم شد از خودت پرسیده می‌شود.",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(18.dp))

            GCard(padding = 14.dp) {
                SetupRow(
                    icon = if (wifiOn) Icons.Rounded.Wifi else Icons.Rounded.WifiOff,
                    title = "وای‌فای (WLAN)",
                    subtitle = if (wifiOn) "روشن است"
                    else if (mobileDataOn)
                        "خاموش است؛ اینترنت سیم‌کارت را خاموش و وای‌فای را روشن کن تا خودکار وصل شوی"
                    else "خاموش است؛ برای پیدا کردن دستگاه مقابل و انتقال فایل باید روشن باشد",
                    done = wifiOn,
                    actionText = "روشن کردن",
                    onAction = onEnableWifi
                )
            }
            Spacer(Modifier.height(10.dp))

            if (mobileDataOn) {
                GCard(padding = 14.dp) {
                    SetupRow(
                        icon = Icons.Rounded.SignalCellularAlt,
                        title = "اینترنت سیم‌کارت",
                        subtitle = "روشن است و ممکن است جلوی کار کردن وای‌فای را بگیرد؛ خاموشش کن",
                        done = false,
                        actionText = "خاموش کردن",
                        onAction = onDisableMobileData
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            Text(
                "اختیاری — برای امکانات بیشتر",
                style = MaterialTheme.typography.labelMedium,
                color = c.muted,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, top = 4.dp, bottom = 8.dp)
            )

            items.forEach { item ->
                GCard(padding = 14.dp) {
                    SetupRow(
                        icon = item.spec.icon,
                        title = item.spec.title,
                        subtitle = if (item.granted) "داده شد" else item.spec.desc,
                        done = item.granted,
                        actionText = if (item.needsSettings) "تنظیمات" else "باز کردن",
                        onAction = {
                            if (item.needsSettings) onOpenSettings() else onRequestPermission(item)
                        }
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            Spacer(Modifier.height(8.dp))
            if (wifiOn) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.primary)
                        .clickable { onContinue() }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "ادامه",
                        style = MaterialTheme.typography.titleSmall,
                        color = c.onPrimary
                    )
                }
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(c.surfaceAlt)
                        .clickable { onEnableWifi() }
                        .padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "اول وای‌فای را روشن کن",
                        style = MaterialTheme.typography.titleSmall,
                        color = c.primary
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun SetupRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    done: Boolean,
    actionText: String,
    onAction: () -> Unit
) {
    val c = LocalG.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(13.dp))
                .background(if (done) c.success.copy(alpha = 0.12f) else c.primarySoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = if (done) c.success else c.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = c.muted,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(8.dp))
        if (done) {
            Icon(
                Icons.Rounded.CheckCircle,
                "انجام شد",
                tint = c.success,
                modifier = Modifier.size(22.dp)
            )
        } else {
            Box(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(c.primary)
                    .clickable { onAction() }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(actionText, style = MaterialTheme.typography.labelLarge, color = c.onPrimary)
            }
        }
    }
}

private data class PermSpec(
    val permission: String,
    val title: String,
    val desc: String,
    val icon: ImageVector
)

private data class PermissionItem(
    val spec: PermSpec,
    val granted: Boolean,
    val needsSettings: Boolean
)

/** Only the permissions this Android version actually uses. */
private fun requiredPermissionSpecs(): List<PermSpec> {
    val sdk = Build.VERSION.SDK_INT
    return buildList {
        add(
            PermSpec(
                permission = Manifest.permission.CAMERA,
                title = "دوربین",
                desc = "برای اسکن بارکد دستگاه مقابل",
                icon = Icons.Rounded.PhotoCamera
            )
        )
        if (sdk >= 33) {
            add(
                PermSpec(
                    permission = Manifest.permission.NEARBY_WIFI_DEVICES,
                    title = "دستگاه‌های نزدیک",
                    desc = "برای پیدا کردن دستگاه مقابل و اتصال با وای‌فای دایرکت",
                    icon = Icons.Rounded.Devices
                )
            )
        } else {
            add(
                PermSpec(
                    permission = Manifest.permission.ACCESS_FINE_LOCATION,
                    title = "موقعیت مکانی",
                    desc = "اندروید برای پیدا کردن دستگاه‌های اطراف روی وای‌فای این مجوز را لازم دارد",
                    icon = Icons.Rounded.LocationOn
                )
            )
        }
        if (sdk >= 33) {
            add(
                PermSpec(
                    permission = Manifest.permission.POST_NOTIFICATIONS,
                    title = "اعلان‌ها",
                    desc = "برای دیدن درخواست دریافت و خبر رسیدن فایل",
                    icon = Icons.Rounded.Notifications
                )
            )
        }
        if (sdk < 29) {
            add(
                PermSpec(
                    permission = Manifest.permission.WRITE_EXTERNAL_STORAGE,
                    title = "حافظه",
                    desc = "برای ذخیرهٔ فایل‌های دریافتی در پوشهٔ دانلود",
                    icon = Icons.Rounded.Folder
                )
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun isWifiOn(context: Context): Boolean = runCatching {
    val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    wm?.isWifiEnabled == true
}.getOrDefault(false)

private fun isReadyNow(context: Context, specs: List<PermSpec>): Boolean {
    if (!isWifiOn(context)) return false
    return specs.all {
        ContextCompat.checkSelfPermission(context, it.permission) == PackageManager.PERMISSION_GRANTED
    }
}

private fun enableWifi(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        // The quick Wi-Fi panel lets the user flip the switch and come back.
        runCatching {
            context.startActivity(
                Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    } else {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val turnedOn = runCatching { wm?.setWifiEnabled(true) == true }.getOrDefault(false)
        if (!turnedOn) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}

private fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
