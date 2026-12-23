package ir.ghasedak.app.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.core.Qr
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.net.Net
import ir.ghasedak.app.net.WifiDirect
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.theme.LocalG
import kotlinx.coroutines.delay

@Composable
fun QrScreen(core: Core, onBack: () -> Unit) {
    val c = LocalG.current
    val state by core.state.collectAsStateWithLifecycle()
    val token by core.token.collectAsStateWithLifecycle()
    val code by core.pairingCode.collectAsStateWithLifecycle()
    var nonce by remember { mutableStateOf(0) }
    val wd by core.wifiDirect.state.collectAsStateWithLifecycle()
    val hs by core.hotspot.state.collectAsStateWithLifecycle()
    val lastLink by core.lastLink.collectAsStateWithLifecycle()
    var wifiOn by remember { mutableStateOf(Net.wifiEnabled(core.context)) }
    var p2pGranted by remember { mutableStateOf(WifiDirect.hasPermission(core.context)) }
    var locationOn by remember { mutableStateOf(Net.locationEnabled(core.context)) }
    var dataOn by remember { mutableStateOf(Net.mobileDataActive(core.context)) }

    val p2pLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        p2pGranted = ok
        if (ok) core.prepareDirectLink()
    }

    // The token is renewed from one button only (here or on the connect
    // screen), so the code stays valid while the user walks between screens.

    // Wi-Fi (and the nearby-devices permission) may be turned on while this
    // screen is open; keep checking so the direct group is opened the moment
    // the phone is ready, and the QR code updates by itself.
    LaunchedEffect(Unit) {
        while (true) {
            wifiOn = Net.wifiEnabled(core.context)
            p2pGranted = WifiDirect.hasPermission(core.context)
            locationOn = Net.locationEnabled(core.context)
            dataOn = Net.mobileDataActive(core.context)
            delay(500)
        }
    }

    // Be ready to be joined straight away: the QR code carries the name and
    // passphrase of this phone's Wi-Fi Direct group (joined like a normal
    // Wi-Fi network). The temporary hotspot is only for phones without Wi-Fi
    // Direct.
    LaunchedEffect(wifiOn, p2pGranted, hs.active) {
        if (!wifiOn) return@LaunchedEffect
        while (true) {
            val st = runCatching { core.wifiDirect.state.value }.getOrNull()
            val hsState = core.hotspot.state.value
            val groupReady = st != null && st.groupFormed && st.groupOwner && st.groupSsid.isNotBlank()
            if (!hsState.active && !groupReady) core.prepareDirectLink()
            delay(1500)
        }
    }

    // Leaving the QR screen stops preparing a link and frees the hotspot.
    DisposableEffect(Unit) {
        onDispose { core.stopDirectLink() }
    }

    val payloadText = remember(
        token, nonce, state.settings.deviceName, state.settings.privateMode,
        wd.selfAddress, wd.selfName, wd.groupFormed, wd.groupOwner, wd.ownerIp, wifiOn,
        wd.groupSsid, wd.groupPass,
        p2pGranted, hs.active, hs.ssid, hs.passphrase, hs.security
    ) {
        core.json.encodeToString(
            ir.ghasedak.app.core.QrPayload.serializer(),
            core.qrPayload()
        )
    }
    val bitmap = remember(payloadText) {
        Qr.encode(payloadText, 720)
    }
    val p2pDiscoverable = wd.supported && p2pGranted
    val link = lastLink
    val linkedRecently = link != null && link.incoming &&
        System.currentTimeMillis() - link.at < 120_000

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "بازگشت", tint = c.text) }
            Text("بارکد من", style = MaterialTheme.typography.headlineSmall, color = c.text)
        }

        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (linkedRecently && link != null) {
                GCard(padding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.CheckCircle, null, tint = c.success,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "متصل شد",
                                style = MaterialTheme.typography.titleMedium,
                                color = c.success
                            )
                            Text(
                                Fmt.fa("«${link.peerName}» به این دستگاه متصل شد؛ حالا می‌توانید فایل بفرستید یا دریافت کنید."),
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (wifiOn && dataOn) {
                GCard(padding = 12.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.SignalCellularAlt, null, tint = c.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "اینترنت سیم‌کارت روشن است",
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text
                            )
                            Text(
                                "اتصال مستقیم خودکار برقرار می‌شود؛ اگر گوشی مقابل وصل نشد، اینترنت سیم‌کارت را خاموش کن.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        }
                        Spacer(Modifier.size(8.dp))
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(c.primary)
                                .clickable { Net.openInternetPanel(core.context) }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Text(
                                "خاموش کردن",
                                style = MaterialTheme.typography.labelLarge,
                                color = c.onPrimary
                            )
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            if (!wifiOn) {
                GCard(padding = 14.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.Wifi, null, tint = c.error,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.size(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "وای‌فای خاموش است",
                                style = MaterialTheme.typography.titleMedium,
                                color = c.text
                            )
                            Text(
                                if (dataOn)
                                    "اینترنت سیم‌کارت را خاموش و وای‌فای را روشن کن؛ به‌محض روشن شدن، بارکد خودش آماده می‌شود."
                                else
                                    "برای اینکه گوشی مقابل بتواند این بارکد را اسکن کند و وصل شود، وای‌فای را روشن کن. به‌محض روشن شدن، بارکد خودش آماده می‌شود.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.primary)
                            .clickable {
                                if (dataOn) Net.openInternetPanel(core.context)
                                else Net.openWifiPanel(core.context)
                            }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (dataOn) "خاموش کردن اینترنت و روشن کردن وای‌فای"
                            else "روشن کردن وای‌فای",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.onPrimary
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            } else if (android.os.Build.VERSION.SDK_INT < 33 && !locationOn) {
                GCard(padding = 14.dp) {
                    Text(
                        "برای اتصال مستقیم روی این نسخهٔ اندروید، «موقعیت مکانی» دستگاه باید روشن باشد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.muted
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.primary)
                            .clickable { Net.openLocationSettings(core.context) }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "روشن کردن موقعیت مکانی",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.onPrimary
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            } else if (wd.supported && !p2pGranted) {
                GCard(padding = 14.dp) {
                    Text(
                        "برای اتصال بدون مودم (وای‌فای دایرکت) اجازهٔ «دستگاه‌های نزدیک» لازم است.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.muted
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.primary)
                            .clickable { p2pLauncher.launch(WifiDirect.requiredPermission()) }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "اجازه دادن",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.onPrimary
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }

            GCard(padding = 22.dp) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "بارکد اتصال",
                        modifier = Modifier.size(230.dp).clip(RoundedCornerShape(16.dp))
                    )
                }
                Spacer(Modifier.height(16.dp))
                Text(
                    Fmt.fa(state.settings.deviceName.ifBlank { "دستگاه من" }),
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    when {
                        !wifiOn -> "برای اتصال، وای‌فای را روشن کن"
                        wd.supported && !p2pGranted -> "این بارکد را دستگاه مقابل اسکن کند · برای اتصال بدون مودم اجازهٔ «دستگاه‌های نزدیک» را بده"
                        wd.groupFormed && wd.groupOwner && wd.groupSsid.isNotBlank() ->
                            "آماده با وای‌فای مستقیم (بدون مودم) · دستگاه مقابل بارکد را اسکن کند"
                        hs.active -> "آماده با شبکهٔ موقت (بدون مودم) · دستگاه مقابل بارکد را اسکن کند"
                        p2pDiscoverable -> "آماده با وای‌فای دایرکت (بدون مودم) · دستگاه مقابل بارکد را اسکن کند"
                        wd.supported -> "در حال آماده‌سازی اتصال مستقیم… چند لحظه صبر کن و بعد اسکن کن"
                        hs.message != null -> hs.message!!
                        else -> "این بارکد را دستگاه مقابل اسکن کند"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                if (wifiOn && wd.supported && !hs.active) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "تلاش دوباره",
                        style = MaterialTheme.typography.labelLarge,
                        color = c.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { core.prepareDirectLink() }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            GCard(padding = 18.dp) {
                Text(
                    "کد عددی",
                    style = MaterialTheme.typography.labelLarge,
                    color = c.muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    Fmt.fa(code.chunked(3).joinToString(" ")),
                    style = MaterialTheme.typography.displayMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 34.sp
                    ),
                    color = c.primary,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    Fmt.fa("${core.qrPayload().ip}:${core.port}"),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center
                )
            }

            Spacer(Modifier.height(14.dp))

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceAlt)
                        .clickable { core.rotateToken(); nonce++ }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Refresh, null, tint = c.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text(
                            "کد جدید",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.text,
                            modifier = Modifier.padding(2.dp)
                        )
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceAlt)
                        .clickable {
                            val context = core.context
                            val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(
                                    android.content.Intent.EXTRA_TEXT,
                                    "قاصدک · ${state.settings.deviceName}\nکد اتصال: $code"
                                )
                            }
                            runCatching {
                                context.startActivity(
                                    android.content.Intent.createChooser(send, "اشتراک کد")
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Share, null, tint = c.primary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.size(6.dp))
                        Text("اشتراک", style = MaterialTheme.typography.labelLarge, color = c.text)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Text(
                "اتصال فقط روی شبکهٔ محلی انجام می‌شود و رمزنگاری‌شده است.",
                style = MaterialTheme.typography.labelSmall,
                color = c.muted,
                textAlign = TextAlign.Center
            )
        }
    }
}
