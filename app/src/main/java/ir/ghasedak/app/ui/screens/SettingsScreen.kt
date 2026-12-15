package ir.ghasedak.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.security.BiometricAuth
import ir.ghasedak.app.ui.components.DividerLine
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.RowLabel
import ir.ghasedak.app.ui.components.SectionHeader
import ir.ghasedak.app.ui.theme.LocalG

@Composable
fun SettingsScreen(core: Core, onBack: () -> Unit, onScan: () -> Unit) {
    val c = LocalG.current
    val state by core.state.collectAsStateWithLifecycle()
    val settings = state.settings
    var nameDialog by remember { mutableStateOf(false) }
    var wifiDialog by remember { mutableStateOf(false) }

    val lockState by core.lock.state.collectAsStateWithLifecycle()
    var biometricReady by remember { mutableStateOf(BiometricAuth.canUse(core.context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        biometricReady = BiometricAuth.canUse(core.context)
    }
    var setupPin by remember { mutableStateOf(false) }
    var disableLock by remember { mutableStateOf(false) }
    var changePinStep by remember { mutableStateOf(0) } // 0 off, 1 verify current, 2 set new
    var timeoutDialog by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 18.dp),
        contentPadding = PaddingValues(bottom = 40.dp)
    ) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "بازگشت", tint = c.text) }
                Text("تنظیمات", style = MaterialTheme.typography.headlineSmall, color = c.text)
            }
            Spacer(Modifier.height(6.dp))
        }

        item {
            GCard {
                SectionHeader(title = "دستگاه", icon = Icons.Rounded.Person)
                SettingRow(
                    title = "نام دستگاه",
                    subtitle = settings.deviceName,
                    onClick = { nameDialog = true }
                )
                DividerLine()
                SettingRow(
                    title = "حالت مخفی",
                    subtitle = "در لیست دستگاه‌های دیگران دیده نشو",
                    trailing = {
                        Switch(
                            checked = settings.privateMode,
                            onCheckedChange = { on -> core.updateSettings { it.copy(privateMode = on) } }
                        )
                    }
                )
                DividerLine()
                SettingRow(
                    title = "پذیرش خودکار از دستگاه‌های مورداعتماد",
                    subtitle = "بدون پرسیدن، مستقیم دریافت کن",
                    trailing = {
                        Switch(
                            checked = settings.autoAcceptTrusted,
                            onCheckedChange = { on -> core.updateSettings { it.copy(autoAcceptTrusted = on) } }
                        )
                    }
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "قفل برنامه", icon = Icons.Rounded.Lock)
                SettingRow(
                    title = "قفل با رمز و اثر انگشت",
                    subtitle = if (lockState.enabled) "هر بار ورود، رمز ۴ رقمی یا اثر انگشت می‌خواهد"
                    else "از فایل‌ها و تاریخچهٔ برنامه محافظت کن",
                    trailing = {
                        Switch(
                            checked = lockState.enabled,
                            onCheckedChange = { on ->
                                if (on) setupPin = true else disableLock = true
                            }
                        )
                    }
                )
                if (lockState.enabled) {
                    DividerLine()
                    SettingRow(
                        title = "ورود با اثر انگشت",
                        subtitle = if (biometricReady) "علاوه بر رمز، با اثر انگشت هم باز می‌شود"
                        else "اثر انگشتی روی این گوشی ثبت نشده",
                        trailing = {
                            Switch(
                                checked = lockState.biometricEnabled && biometricReady,
                                enabled = biometricReady,
                                onCheckedChange = { on -> core.lock.setBiometricEnabled(on) }
                            )
                        }
                    )
                    DividerLine()
                    SettingRow(
                        title = "تغییر رمز",
                        subtitle = "رمز ۴ رقمی جدید بگذار",
                        onClick = { changePinStep = 1 }
                    )
                    DividerLine()
                    SettingRow(
                        title = "قفل دوباره بعد از",
                        subtitle = timeoutLabel(lockState.timeoutSeconds),
                        onClick = { timeoutDialog = true }
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "ظاهر", icon = Icons.Rounded.Settings)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("سیستم", "روشن", "تیره").forEachIndexed { index, label ->
                        val active = settings.themeMode == index
                        Box(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) c.primarySoft else c.surfaceAlt)
                                .clickable { core.updateSettings { it.copy(themeMode = index) } }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) c.primary else c.muted
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "شبکه", icon = Icons.Rounded.Wifi)
                RowLabel("آدرس این دستگاه", Fmt.fa("${core.qrPayload().ip}:${core.port}"))
                RowLabel("پورت کشف", Fmt.fa("8788"))
                DividerLine()
                SettingRow(
                    title = "بدون روتر (وای‌فای دایرکت)",
                    subtitle = "وقتی هیچ مودمی نیست",
                    onClick = { wifiDialog = true }
                )
                SettingRow(
                    title = "اتصال با بارکد",
                    subtitle = "اسکن بارکد دستگاه مقابل",
                    onClick = onScan
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "امنیت", icon = Icons.Rounded.Security)
                RowLabel("اثر انگشت کلید", core.fingerprint)
                RowLabel("رمزنگاری", "AES-256-GCM")
                RowLabel("بررسی فایل", "SHA-256")
                DividerLine()
                Text(
                    "همهٔ انتقال‌ها فقط روی شبکهٔ محلی انجام می‌شود و از اینترنت رد نمی‌شود.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "دستگاه‌های مورداعتماد", icon = Icons.Rounded.Lock)
                if (state.trusted.isEmpty()) {
                    Text(
                        "هنوز دستگاهی اضافه نشده. اولین اتصال با بارکد، دستگاه را مورداعتماد می‌کند.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.muted
                    )
                } else {
                    state.trusted.forEach { peer ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(30.dp).clip(CircleShape).background(c.primarySoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Rounded.Devices, null, tint = c.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    Fmt.ltr(peer.name),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = c.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    Fmt.timeAgo(peer.addedAt),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.muted
                                )
                            }
                            TextButton(onClick = { core.untrustPeer(peer.id) }) {
                                Text("حذف", color = c.error)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (state.blocked.isNotEmpty()) {
            item {
                GCard {
                    SectionHeader(title = "مسدودها", icon = Icons.Rounded.Block)
                    state.blocked.forEach { id ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                Fmt.fa(id.take(10)),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = { core.unblockPeer(id) }) { Text("رفع مسدودی") }
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
        }

        item {
            GCard {
                SectionHeader(title = "ذخیره‌سازی", icon = Icons.Rounded.Folder)
                RowLabel(
                    "مسیر دریافت",
                    if (settings.saveToMediaStore) "Movies · Music · Pictures · Download / Ghasedak"
                    else core.incomingDir().absolutePath
                )
                DividerLine()
                SettingRow(
                    title = "ذخیره در پوشهٔ دانلود",
                    subtitle = "فایل‌ها جای پیدا هستند؛ اگر خاموش شود در حافظهٔ خود برنامه می‌مانند",
                    trailing = {
                        Switch(
                            checked = settings.saveToMediaStore,
                            onCheckedChange = { on ->
                                core.updateSettings { it.copy(saveToMediaStore = on) }
                            }
                        )
                    }
                )
                DividerLine()
                SettingRow(
                    title = "پاک‌کردن تاریخچه",
                    subtitle = "فقط لیست پاک می‌شود، فایل‌ها می‌مانند",
                    onClick = { core.clearHistory() }
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "درباره", icon = Icons.Rounded.Info)
                RowLabel("نسخه", Fmt.fa(BuildConfig.VERSION_NAME))
                RowLabel("کد نسخه", Fmt.fa("${BuildConfig.VERSION_CODE}"))
                RowLabel("بسته", BuildConfig.APPLICATION_ID)
                DividerLine()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val canInstall = core.context.packageManager.canRequestPackageInstalls()
                    SettingRow(
                        title = if (canInstall) "اجازهٔ نصب بروزرسانی داده شده" else "اجازهٔ نصب بروزرسانی",
                        subtitle = "برای نصب نسخهٔ جدید قاصدک لازم است",
                        onClick = {
                            runCatching {
                                core.context.startActivity(
                                    Intent(
                                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                        Uri.parse("package:${core.context.packageName}")
                                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                    )
                }
                DividerLine()
                Text(
                    "قاصدک · ارسال آفلاین روی وای‌فای",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (nameDialog) {
        var value by remember { mutableStateOf(settings.deviceName) }
        AlertDialog(
            onDismissRequest = { nameDialog = false },
            title = { Text("نام دستگاه") },
            text = {
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    core.setDeviceName(value)
                    nameDialog = false
                }) { Text("ذخیره") }
            },
            dismissButton = { TextButton(onClick = { nameDialog = false }) { Text("لغو") } }
        )
    }

    if (wifiDialog) {
        WifiDirectDialog(core = core, onDismiss = { wifiDialog = false })
    }

    if (setupPin) {
        PinSetupDialog(
            title = "قفل برنامه",
            subtitle = "یک رمز ۴ رقمی انتخاب کن",
            lock = core.lock,
            onDismiss = { setupPin = false },
            onCreated = {
                setupPin = false
                core.lock.setBiometricEnabled(biometricReady)
            }
        )
    }

    if (disableLock) {
        PinPromptDialog(
            title = "خاموش کردن قفل",
            subtitle = "برای خاموش کردن قفل، رمز فعلی را وارد کن",
            lock = core.lock,
            allowBiometric = biometricReady && lockState.biometricEnabled,
            onDismiss = { disableLock = false },
            onVerified = {
                core.lock.disable()
                disableLock = false
            }
        )
    }

    if (changePinStep == 1) {
        PinPromptDialog(
            title = "تغییر رمز",
            subtitle = "اول رمز فعلی را وارد کن",
            lock = core.lock,
            allowBiometric = biometricReady && lockState.biometricEnabled,
            onDismiss = { changePinStep = 0 },
            onVerified = { changePinStep = 2 }
        )
    }

    if (changePinStep == 2) {
        PinSetupDialog(
            title = "رمز جدید",
            subtitle = "رمز ۴ رقمی جدید را وارد کن",
            lock = core.lock,
            onDismiss = { changePinStep = 0 },
            onCreated = { changePinStep = 0 }
        )
    }

    if (timeoutDialog) {
        val options = listOf(
            0 to "بلافاصله وقتی از برنامه بیرون رفتی",
            60 to "یک دقیقه بعد از بیرون رفتن",
            300 to "پنج دقیقه بعد از بیرون رفتن"
        )
        AlertDialog(
            onDismissRequest = { timeoutDialog = false },
            title = { Text("قفل دوباره بعد از") },
            text = {
                Column {
                    options.forEach { (seconds, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    core.lock.setTimeoutSeconds(seconds)
                                    timeoutDialog = false
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = lockState.timeoutSeconds == seconds,
                                onClick = {
                                    core.lock.setTimeoutSeconds(seconds)
                                    timeoutDialog = false
                                }
                            )
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = c.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { timeoutDialog = false }) { Text("بستن") } }
        )
    }
}

private fun timeoutLabel(seconds: Int): String = when (seconds) {
    0 -> "بلافاصله"
    60 -> "بعد از ۱ دقیقه"
    300 -> "بعد از ۵ دقیقه"
    else -> Fmt.fa("$seconds ثانیه")
}

@Composable
private fun SettingRow(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val c = LocalG.current
    var modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (onClick != null) modifier = modifier.clickable { onClick() }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = c.text)
            if (subtitle != null) {
                Text(
                    Fmt.fa(subtitle),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
private fun WifiDirectDialog(core: Core, onDismiss: () -> Unit) {
    val c = LocalG.current
    val state by core.wifiDirect.state.collectAsStateWithLifecycle()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("وای‌فای دایرکت") },
        text = {
            Column {
                Text(
                    "اگر هیچ مودم یا وای‌فای مشترکی نیست، این گوشی می‌تواند میزبان گروه شود.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted
                )
                Spacer(Modifier.height(10.dp))
                if (!state.supported) {
                    Text("این دستگاه از وای‌فای دایرکت پشتیبانی نمی‌کند.", color = c.error)
                } else {
                    if (state.ownerIp != null) {
                        Text(
                            Fmt.fa("آدرس میزبان: ${state.ownerIp}"),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.primary
                        )
                        Spacer(Modifier.height(6.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { core.wifiDirect.createGroup() }) { Text("ساخت گروه") }
                        TextButton(onClick = { core.wifiDirect.discover() }) { Text("جست‌وجو") }
                        TextButton(onClick = { core.wifiDirect.removeGroup() }) { Text("بستن") }
                    }
                    state.message?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall, color = c.muted)
                    }
                    if (state.peers.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        state.peers.forEach { (name, address) ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable { core.wifiDirect.connect(address) }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Rounded.Wifi, null, tint = c.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(Fmt.ltr(name), style = MaterialTheme.typography.bodySmall, color = c.text)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("بستن") } }
    )
}
