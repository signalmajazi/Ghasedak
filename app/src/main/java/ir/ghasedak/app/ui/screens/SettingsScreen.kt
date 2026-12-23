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
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Refresh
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

    val lockState by core.lock.state.collectAsStateWithLifecycle()
    var biometricReady by remember { mutableStateOf(BiometricAuth.canUse(core.context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        biometricReady = BiometricAuth.canUse(core.context)
    }
    var setupPin by remember { mutableStateOf(false) }
    var disableLock by remember { mutableStateOf(false) }
    var changePinStep by remember { mutableStateOf(0) } // 0 off, 1 verify current, 2 set new
    var timeoutDialog by remember { mutableStateOf(false) }
    var clearDialog by remember { mutableStateOf(false) }
    var nickTarget by remember { mutableStateOf<Pair<String, String>?>(null) }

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
                DividerLine()
                Text(
                    "اندازهٔ نوشته‌ها",
                    style = MaterialTheme.typography.labelLarge,
                    color = c.text
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "کوچک" to 0.88f,
                        "عادی" to 1f,
                        "بزرگ" to 1.15f
                    ).forEach { (label, value) ->
                        val active = kotlin.math.abs(settings.fontScale - value) < 0.02f
                        Box(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) c.primarySoft else c.surfaceAlt)
                                .clickable { core.updateSettings { it.copy(fontScale = value) } }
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
                    title = "وای‌فای دایرکت خودکار",
                    subtitle = "به‌محض باز شدن برنامه، دستگاه برای اتصال مستقیم (بدون مودم) قابل‌شناسایی باشد",
                    trailing = {
                        Switch(
                            checked = settings.autoDirectLink,
                            onCheckedChange = { on ->
                                core.updateSettings { it.copy(autoDirectLink = on) }
                                if (on) runCatching { core.wifiDirect.discover() }
                            }
                        )
                    }
                )
                DividerLine()
                SettingRow(
                    title = "بدون روتر (وای‌فای دایرکت)",
                    subtitle = "وقتی هیچ مودمی نیست؛ از تب «دایرکت» وصل شو",
                    onClick = onScan
                )
                SettingRow(
                    title = "اتصال با بارکد",
                    subtitle = "اسکن بارکد دستگاه مقابل",
                    onClick = onScan
                )
                DividerLine()
                SettingRow(
                    title = "کد ۶ رقمی جدید بساز",
                    subtitle = "کد فعلی باطل می‌شود و یک کد تازه ساخته می‌شود",
                    onClick = { core.renewPairingCode() }
                )
                SettingRow(
                    title = "جست‌وجوی دوبارهٔ دستگاه‌ها",
                    subtitle = "فوراً دستگاه‌های اطراف را روی وای‌فای صدا بزن",
                    onClick = {
                        runCatching { core.discovery.sweep() }
                        runCatching { core.discovery.announceNow() }
                    }
                )
                DividerLine()
                RowLabel("روش انتقال", "وای‌فای مشترک · وای‌فای دایرکت · هات‌اسپات موقت")
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "اعلان‌ها و نگهداری", icon = Icons.Rounded.Notifications)
                SettingRow(
                    title = "اعلان دریافت فایل",
                    subtitle = "وقتی فایلی می‌رسد یا کسی درخواست اتصال می‌دهد خبر بده",
                    trailing = {
                        Switch(
                            checked = settings.receiveNotifications,
                            onCheckedChange = { on ->
                                core.updateSettings { it.copy(receiveNotifications = on) }
                            }
                        )
                    }
                )
                DividerLine()
                SettingRow(
                    title = "پاک‌کردن خودکار تاریخچه",
                    subtitle = when (settings.autoClearDays) {
                        0 -> "هرگز"
                        else -> Fmt.fa("بعد از ${settings.autoClearDays} روز")
                    },
                    onClick = { clearDialog = true }
                )
                DividerLine()
                SettingRow(
                    title = "پاک کردن همهٔ پیام‌های چت",
                    subtitle = "فقط متن‌های چت پاک می‌شوند، فایل‌های دریافتی می‌مانند",
                    onClick = { core.clearAllChat() }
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
                            TextButton(onClick = {
                                nickTarget = peer.id to (settings.nicknames[peer.id] ?: peer.name)
                            }) { Text("نام") }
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
                DividerLine()
                SettingRow(
                    title = "پاک‌سازی فایل‌های موقت",
                    subtitle = "نسخه‌های نیمه‌کاره و فایل‌های موقت آزاد می‌شوند",
                    onClick = { core.clearTempFiles() }
                )
                DividerLine()
                SettingRow(
                    title = "دریافتی‌ها را دسته‌بندی کن",
                    subtitle = "در تب «انتقال» بخش «دریافتی‌ها»: عکس، فیلم، آهنگ، فایل و APK",
                    onClick = onBack
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "آمار انتقال", icon = Icons.Rounded.Insights)
                val done = state.history.filter { it.status == ir.ghasedak.app.data.TransferStatus.DONE }
                val sent = done.filter { it.direction == ir.ghasedak.app.data.Direction.OUT }
                val got = done.filter { it.direction == ir.ghasedak.app.data.Direction.IN }
                RowLabel("فرستاده‌شده", Fmt.fa("${sent.size} فایل · ${Fmt.size(sent.sumOf { it.size })}"))
                RowLabel("دریافت‌شده", Fmt.fa("${got.size} فایل · ${Fmt.size(got.sumOf { it.size })}"))
                RowLabel("مجموع انتقال‌ها", Fmt.fa("${done.size}"))
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "راهنمای سریع", icon = Icons.Rounded.Info)
                Text(
                    "۱) برای اتصال، روی هر دو گوشی وای‌فای را روشن کن و از خانه بارکد یکی را اسکن کن یا کد ۶ رقمی را وارد کن.\n۲) بعد از اتصال، صفحهٔ چت باز می‌شود؛ متن، عکس و هر فایل را همان‌جا بفرست؛ هر دو طرف در همین چت می‌بینند.\n۳) اگر گوشی مقابل نسخهٔ قدیمی قاصدک دارد، در تب «آپدیت» دکمهٔ «بروزرسانی کنید» را بزن؛ فقط بخش‌های تغییرکرده منتقل می‌شود.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted
                )
            }
            Spacer(Modifier.height(14.dp))
        }

        item {
            GCard {
                SectionHeader(title = "درباره ما", icon = Icons.Rounded.Info)
                Text(
                    "قاصدک برای فرستادن و گرفتن فایل بین گوشی‌های نزدیک ساخته شده است؛ بدون اینترنت و بدون سرور.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.text
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "فایل‌ها مستقیم از گوشی تو به گوشی طرف مقابل می‌روند؛ روی وای‌فای مشترک یا وای‌فای دایرکت، رمزنگاری‌شده و با بررسی صحت کامل. با آن فیلم، آهنگ، عکس، برنامه و هر فایل دیگری را می‌فرستی یا دریافت می‌کنی، برای دوستان و خانواده گروه می‌سازی و با کانال بروزرسانی، نسخه‌های جدید را خودکار به بقیه می‌رسانی. هیچ نسخه‌ای از فایل‌هایت روی هیچ سروری ذخیره نمی‌شود.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted
                )
                DividerLine()
                RowLabel("نسخه", Fmt.fa(BuildConfig.VERSION_NAME))
                RowLabel("کد نسخه", Fmt.fa("${BuildConfig.VERSION_CODE}"))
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

    if (nickTarget != null) {
        val target = nickTarget!!
        var value by remember(target.first) { mutableStateOf(target.second) }
        AlertDialog(
            onDismissRequest = { nickTarget = null },
            title = { Text("نام مستعار دستگاه") },
            text = {
                Column {
                    Text(
                        "این نام فقط روی گوشی خودت نمایش داده می‌شود.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = value,
                        onValueChange = { value = it },
                        singleLine = true,
                        placeholder = { Text("مثلاً گوشی علی") },
                        shape = RoundedCornerShape(14.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    core.setNickname(target.first, value)
                    nickTarget = null
                }) { Text("ذخیره") }
            },
            dismissButton = { TextButton(onClick = { nickTarget = null }) { Text("لغو") } }
        )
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

    if (clearDialog) {
        val options = listOf(
            0 to "هرگز",
            7 to "بعد از ۷ روز",
            30 to "بعد از ۳۰ روز"
        )
        AlertDialog(
            onDismissRequest = { clearDialog = false },
            title = { Text("پاک‌کردن خودکار تاریخچه") },
            text = {
                Column {
                    options.forEach { (days, label) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    core.updateSettings { it.copy(autoClearDays = days) }
                                    clearDialog = false
                                }
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.autoClearDays == days,
                                onClick = {
                                    core.updateSettings { it.copy(autoClearDays = days) }
                                    clearDialog = false
                                }
                            )
                            Text(label, style = MaterialTheme.typography.bodyMedium, color = c.text)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { clearDialog = false }) { Text("بستن") } }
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
