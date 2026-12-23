package ir.ghasedak.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.QrCode
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.core.QrPayload
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.QrConnectResult
import ir.ghasedak.app.net.Net
import ir.ghasedak.app.net.WifiDirect
import ir.ghasedak.app.net.WifiDirectPeer
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.theme.LocalG
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class ConnectMode { SCAN, CODE, NEARBY, DIRECT }

/**
 * One place to make a connection: scan the other device's code, type its six
 * digit code, or simply tap it in the nearby list. The device's own code is
 * always visible here with a single button to renew it.
 */
@Composable
fun ScanScreen(
    core: Core,
    onBack: () -> Unit,
    onPaired: (PeerDevice) -> Unit,
    onShowQr: () -> Unit
) {
    val c = LocalG.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf(ConnectMode.SCAN) }
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    var queued by remember { mutableStateOf<QrPayload?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var connectingTo by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var wifiOn by remember { mutableStateOf(Net.wifiEnabled(context)) }
    var p2pGranted by remember { mutableStateOf(WifiDirect.hasPermission(context)) }
    var cooldownId by remember { mutableStateOf("") }
    var cooldownUntil by remember { mutableStateOf(0L) }
    var dataOn by remember { mutableStateOf(Net.mobileDataActive(context)) }
    // Set when an attempt failed while SIM internet was on: the scanned code
    // stays pending and the connection retries by itself once data goes off.
    var awaitingDataOff by remember { mutableStateOf(false) }
    var retryTick by remember { mutableIntStateOf(0) }
    var autoWifiOpenedFor by remember { mutableStateOf("") }
    var autoDataOpenedFor by remember { mutableStateOf("") }

    val myCode by core.pairingCode.collectAsStateWithLifecycle()
    val peers by core.peers.collectAsStateWithLifecycle()
    val p2pNearby by core.p2pNearby.collectAsStateWithLifecycle()
    val p2pState by core.wifiDirect.state.collectAsStateWithLifecycle()
    var p2pConnecting by remember { mutableStateOf<String?>(null) }
    val p2pDevices = p2pNearby.filter {
        it.address.isNotBlank() &&
            it.address != p2pState.selfAddress &&
            !(it.name.isNotBlank() && it.name == p2pState.selfName)
    }
    // Tap on a Wi-Fi Direct device: join it, register with it and hand the
    // connected peer to the rest of the app so sending can start right away.
    val connectP2p: (WifiDirectPeer) -> Unit = { device ->
        if (p2pConnecting == null) {
            p2pConnecting = device.address
            message = null
            scope.launch {
                val peer = try {
                    core.connectP2pDevice(device.address, device.name)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
                p2pConnecting = null
                if (peer != null) {
                    onPaired(peer)
                } else {
                    message = "اتصال به ${device.name.ifBlank { "دستگاه مقابل" }} برقرار نشد. مطمئن شو روی گوشی مقابل هم قاصدک باز است و دوباره امتحان کن."
                }
            }
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { result -> granted = result }

    // Tapping a nearby device needs one tap on the other phone ("اجازه بده").
    // Say so while waiting instead of leaving the user staring at "در حال اتصال…".
    LaunchedEffect(p2pConnecting) {
        val hint = "روی گوشی مقابل پنجرهٔ «اجازه بده» باز است؛ آن را بزن."
        if (p2pConnecting == null) {
            if (notice == hint) notice = null
            return@LaunchedEffect
        }
        delay(5000)
        if (p2pConnecting != null) notice = hint
    }

    val p2pLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        p2pGranted = ok
        if (!ok) {
            queued = null
            message = "اجازهٔ «دستگاه‌های نزدیک» داده نشد؛ اگر هر دو گوشی به یک وای‌فای وصل باشند، اتصال بدون این اجازه هم کار می‌کند."
        }
    }

    LaunchedEffect(Unit) {
        core.rotateToken()
        if (!granted) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // Wi-Fi can be switched on from the quick panel; keep checking so the
    // pending connection continues on its own the moment it turns on. SIM
    // internet is watched too: when it is on, the app can route everything
    // over the local link and guide the user to switch it off with one tap.
    LaunchedEffect(Unit) {
        while (true) {
            wifiOn = Net.wifiEnabled(context)
            p2pGranted = WifiDirect.hasPermission(context)
            dataOn = Net.mobileDataActive(context)
            delay(500)
        }
    }

    // A code was just scanned and the radio is off: open the right system
    // panel straight away instead of waiting for a tap.
    LaunchedEffect(queued, wifiOn) {
        val payload = queued ?: return@LaunchedEffect
        if (!wifiOn && autoWifiOpenedFor != payload.id) {
            autoWifiOpenedFor = payload.id
            if (dataOn) Net.openInternetPanel(context) else Net.openWifiPanel(context)
        }
    }

    // The attempt failed while SIM internet was on: show the one-tap Internet
    // panel right away. When the user switches data off, the effect below
    // retries the connection by itself.
    LaunchedEffect(awaitingDataOff, dataOn, queued) {
        val payload = queued ?: return@LaunchedEffect
        if (wifiOn && awaitingDataOff && dataOn && autoDataOpenedFor != payload.id) {
            autoDataOpenedFor = payload.id
            Net.openInternetPanel(context)
        }
    }

    LaunchedEffect(queued, wifiOn, p2pGranted, dataOn, retryTick) {
        val payload = queued ?: return@LaunchedEffect
        if (!wifiOn) return@LaunchedEffect
        if (awaitingDataOff && dataOn) return@LaunchedEffect
        awaitingDataOff = false
        connectingTo = payload.name.ifBlank { "دستگاه مقابل" }
        message = null
        val result = try {
            core.connectFromQr(payload)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            QrConnectResult.Failed("اتصال به دستگاه مقابل برقرار نشد. دوباره اسکن کن.")
        }
        if (queued !== payload) return@LaunchedEffect
        connectingTo = null
        when (result) {
            is QrConnectResult.Connected -> {
                queued = null
                cooldownId = ""
                onPaired(result.peer)
            }
            QrConnectResult.NeedWifi -> Unit
            QrConnectResult.NeedPermission -> {
                // Shared Wi-Fi did not work and the direct link needs the
                // nearby-devices permission; ask and keep the code pending so
                // the connection resumes on its own once it is granted.
                p2pLauncher.launch(WifiDirect.requiredPermission())
            }
            is QrConnectResult.Failed -> {
                if (dataOn && payload.hs.isBlank()) {
                    // SIM internet is the usual reason a local-only Wi-Fi link
                    // fails on phones that prefer mobile data. Keep the code
                    // pending and retry by itself the moment data is off.
                    awaitingDataOff = true
                    message = "اینترنت سیم‌کارت را خاموش کن؛ اتصال خودکار ادامه می‌یابد."
                } else {
                    queued = null
                    message = result.message
                    cooldownId = payload.id
                    cooldownUntil = SystemClock.elapsedRealtime() + 4000
                }
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "بازگشت", tint = c.text) }
            Column(Modifier.weight(1f)) {
                Text("اتصال", style = MaterialTheme.typography.headlineSmall, color = c.text)
                Text(
                    "اسکن کن، کد بزن یا با وای‌فای دایرکت وصل شو",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ModeTab(
                title = "اسکن",
                icon = Icons.Rounded.QrCodeScanner,
                active = mode == ConnectMode.SCAN,
                modifier = Modifier.weight(1f)
            ) { mode = ConnectMode.SCAN }
            ModeTab(
                title = "کد",
                icon = Icons.Rounded.Dialpad,
                active = mode == ConnectMode.CODE,
                modifier = Modifier.weight(1f)
            ) { mode = ConnectMode.CODE }
            ModeTab(
                title = "نزدیک",
                icon = Icons.Rounded.Devices,
                active = mode == ConnectMode.NEARBY,
                modifier = Modifier.weight(1f)
            ) { mode = ConnectMode.NEARBY }
            ModeTab(
                title = "دایرکت",
                icon = Icons.Rounded.Wifi,
                active = mode == ConnectMode.DIRECT,
                modifier = Modifier.weight(1f)
            ) { mode = ConnectMode.DIRECT }
        }

        if (dataOn) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.primarySoft)
                    .clickable { Net.openInternetPanel(context) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Rounded.SignalCellularAlt,
                    null,
                    tint = c.primary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "اینترنت سیم‌کارت روشن است؛ اگر اتصال برقرار نشد خاموشش کن",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.text,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "خاموش کردن",
                    style = MaterialTheme.typography.labelLarge,
                    color = c.primary
                )
            }
        }

        Box(Modifier.weight(1f).padding(horizontal = 18.dp)) {
            when (mode) {
                ConnectMode.SCAN -> ScanPanel(
                    core = core,
                    granted = granted,
                    lifecycleOwner = lifecycleOwner,
                    onRequestPermission = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                    onError = { message = it },
                    onGroupInvite = { invite ->
                        val group = core.joinGroupByInvite(invite)
                        message = null
                        notice = "به گروه «${group.name}» پیوستی؛ در تب گروه‌ها ببینش."
                    },
                    onPayload = { payload ->
                        val now = SystemClock.elapsedRealtime()
                        val cooling = payload.id == cooldownId && now < cooldownUntil
                        if (queued == null && !cooling) {
                            message = null
                            queued = payload
                        }
                    }
                )

                ConnectMode.CODE -> CodePanel(
                    code = code,
                    searching = searching,
                    onCodeChange = { code = it.filter { ch -> ch.isDigit() }.take(6) },
                    onConnect = {
                        searching = true
                        message = null
                        scope.launch {
                            val peer = core.pairByCode(code)
                            searching = false
                            if (peer != null) onPaired(peer)
                            else message = "دستگاهی با این کد پیدا نشد. مطمئن شو هر دو روی یک وای‌فای هستید."
                        }
                    }
                )

                ConnectMode.NEARBY -> NearbyPanel(
                    peers = peers.values.toList(),
                    p2pPeers = p2pDevices,
                    connecting = p2pConnecting,
                    p2pGranted = p2pGranted,
                    onGrantP2p = { p2pLauncher.launch(WifiDirect.requiredPermission()) },
                    onPeer = { peer ->
                        message = null
                        onPaired(peer)
                    },
                    onP2p = connectP2p
                )

                ConnectMode.DIRECT -> DirectPanel(
                    core = core,
                    connecting = p2pConnecting,
                    onPeer = { peer ->
                        message = null
                        onPaired(peer)
                    },
                    onP2p = connectP2p
                )
            }
        }

        if (message != null) {
            Text(
                message!!,
                style = MaterialTheme.typography.bodySmall,
                color = c.error,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
            )
        }
        if (notice != null) {
            Text(
                notice!!,
                style = MaterialTheme.typography.bodySmall,
                color = c.success,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
            )
        }

        MyCodeCard(
            code = myCode,
            onClick = onShowQr,
            onRefresh = { core.rotateToken(); message = null }
        )
    }

    val connecting = connectingTo
    val waiting = queued
    when {
        connecting != null -> AlertDialog(
            onDismissRequest = { },
            title = { Text("در حال اتصال…") },
            text = {
                Column {
                    Text(
                        Fmt.fa("اتصال به «$connecting» برقرار می‌شود. چند لحظه صبر کن…"),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "اگر وای‌فای مشترکی نباشد، اول با وای‌فای دایرکت و اگر نشد با شبکهٔ موقت گوشی مقابل وصل می‌شوم. " +
                            "وای‌فای هر دو گوشی باید روشن باشد. اگر اندروید پرسید «به این شبکه وصل شوم؟» اجازه بده.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.muted
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    waiting?.let {
                        cooldownId = it.id
                        cooldownUntil = SystemClock.elapsedRealtime() + 2500
                    }
                    core.releaseHotspotJoin()
                    queued = null
                    connectingTo = null
                    message = "اتصال لغو شد."
                }) { Text("انصراف") }
            }
        )
        waiting != null && awaitingDataOff && dataOn && wifiOn -> AlertDialog(
            onDismissRequest = { },
            title = { Text("اینترنت سیم‌کارت روشن است") },
            text = {
                Column {
                    Text(
                        "اینترنت سیم‌کارت جلوی کار کردن وای‌فای را گرفته است. پنل اینترنت باز شد؛ " +
                            "سوئیچ اینترنت سیم‌کارت را خاموش کن. به‌محض خاموش شدن، اتصال به «${waiting.name.ifBlank { "دستگاه مقابل" }}» خودکار انجام می‌شود."
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(onClick = {
                        awaitingDataOff = false
                        retryTick++
                    }) { Text("تلاش دوباره با همین وضعیت") }
                    TextButton(onClick = {
                        queued = null
                        awaitingDataOff = false
                        message = "اتصال لغو شد."
                    }) { Text("انصراف", color = c.muted) }
                }
            },
            confirmButton = {
                TextButton(onClick = { Net.openInternetPanel(context) }) {
                    Text("خاموش کردن اینترنت")
                }
            }
        )
        waiting != null && !wifiOn -> AlertDialog(
            onDismissRequest = { queued = null },
            title = {
                Text(
                    if (dataOn) "وای‌فای خاموش است و اینترنت سیم‌کارت روشن"
                    else "وای‌فای خاموش است"
                )
            },
            text = {
                Text(
                    if (dataOn)
                        "برای اتصال به گوشی مقابل، وای‌فای باید روی هر دو گوشی روشن باشد. " +
                            "اینترنت سیم‌کارت را خاموش و وای‌فای را روشن کن؛ اتصال خودکار ادامه پیدا می‌کند."
                    else
                        "برای اتصال به گوشی مقابل، وای‌فای باید روی هر دو گوشی روشن باشد. " +
                            "وای‌فای را روشن کن؛ اتصال خودکار ادامه پیدا می‌کند."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (dataOn) Net.openInternetPanel(context) else Net.openWifiPanel(context)
                }) {
                    Text(
                        if (dataOn) "خاموش کردن اینترنت و روشن کردن وای‌فای"
                        else "روشن کردن وای‌فای"
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { queued = null }) { Text("انصراف") }
            }
        )
    }
}

@Composable
private fun ModeTab(
    title: String,
    icon: ImageVector,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalG.current
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) c.primarySoft else c.surfaceAlt)
            .clickable { onClick() }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(icon, null, tint = if (active) c.primary else c.muted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(3.dp))
        Text(
            title,
            style = MaterialTheme.typography.labelSmall,
            color = if (active) c.primary else c.muted
        )
    }
}

@Composable
private fun ScanPanel(
    core: Core,
    granted: Boolean,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    onRequestPermission: () -> Unit,
    onError: (String) -> Unit,
    onGroupInvite: (ir.ghasedak.app.core.GroupInvite) -> Unit,
    onPayload: (QrPayload) -> Unit
) {
    val c = LocalG.current
    Box(
        Modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(26.dp))
            .background(c.surfaceAlt),
        contentAlignment = Alignment.Center
    ) {
        if (granted) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val previewView = PreviewView(ctx).apply {
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                    val executor = ContextCompat.getMainExecutor(ctx)
                    val future = ProcessCameraProvider.getInstance(ctx)
                    future.addListener({
                        runCatching {
                            val provider = future.get()
                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis.setAnalyzer(executor) { proxy ->
                                val text = decodeQr(proxy)
                                proxy.close()
                                if (text == null) return@setAnalyzer
                                val payload = core.parseQr(text)
                                if (payload == null) {
                                    val invite = core.parseGroupInvite(text)
                                    if (invite != null) onGroupInvite(invite)
                                    else onError("این بارکد مربوط به قاصدک نیست")
                                } else if (payload.id != core.deviceId) {
                                    onPayload(payload)
                                }
                            }
                            provider.unbindAll()
                            provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis
                            )
                        }
                    }, executor)
                    previewView
                }
            )
            Box(
                Modifier
                    .size(210.dp)
                    .border(2.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(24.dp))
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp)
            ) {
                Icon(Icons.Rounded.QrCodeScanner, null, tint = c.muted, modifier = Modifier.size(40.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    "برای اسکن بارکد به دوربین نیاز است",
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.muted,
                    textAlign = TextAlign.Center
                )
                TextButton(onClick = onRequestPermission) { Text("اجازهٔ دوربین") }
            }
        }
    }
}

@Composable
private fun CodePanel(
    code: String,
    searching: Boolean,
    onCodeChange: (String) -> Unit,
    onConnect: () -> Unit
) {
    val c = LocalG.current
    GCard(padding = 18.dp) {
        Text(
            "کدی که روی صفحهٔ دستگاه مقابل می‌بینی را وارد کن.",
            style = MaterialTheme.typography.bodySmall,
            color = c.muted
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = code,
            onValueChange = onCodeChange,
            label = { Text("کد ۶ رقمی") },
            placeholder = { Text("۱۲۳۴۵۶") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(12.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(if (code.length == 6 && !searching) c.primary else c.surfaceAlt)
                .clickable(enabled = code.length == 6 && !searching) { onConnect() }
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                if (searching) "در حال جست‌وجو…" else "اتصال",
                style = MaterialTheme.typography.labelLarge,
                color = if (code.length == 6 && !searching) c.onPrimary else c.muted
            )
        }
    }
}

@Composable
private fun NearbyPanel(
    peers: List<PeerDevice>,
    p2pPeers: List<WifiDirectPeer>,
    connecting: String?,
    p2pGranted: Boolean,
    onGrantP2p: () -> Unit,
    onPeer: (PeerDevice) -> Unit,
    onP2p: (WifiDirectPeer) -> Unit
) {
    val c = LocalG.current
    Column(Modifier.fillMaxSize()) {
    if (!p2pGranted) {
        GCard(padding = 16.dp) {
            Text(
                "برای پیدا کردن گوشی‌های اطراف بدون مودم و اینترنت، به قاصدک اجازهٔ دیدن دستگاه‌های نزدیک را بده.",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.primary)
                    .clickable { onGrantP2p() }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("اجازه دادن", style = MaterialTheme.typography.labelLarge, color = c.onPrimary)
            }
        }
        Spacer(Modifier.height(10.dp))
    }
    if (peers.isEmpty() && p2pPeers.isEmpty()) {
        GCard(padding = 6.dp) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(Icons.Rounded.Devices, null, tint = c.muted, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(10.dp))
                Text("دستگاهی پیدا نشد", style = MaterialTheme.typography.titleSmall, color = c.text)
                Spacer(Modifier.height(4.dp))
                Text(
                    "روی گوشی مقابل هم قاصدک را باز کن؛ همین صفحه خودش گوشی‌های اطراف را پیدا می‌کند.",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    textAlign = TextAlign.Center
                )
            }
        }
    } else {
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (p2pPeers.isNotEmpty()) {
            item {
                Text(
                    "گوشی‌های اطراف (بدون مودم و اینترنت)",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
            }
            items(p2pPeers, key = { "p2p-${it.address}" }) { device ->
                GCard(
                    padding = 12.dp,
                    onClick = { if (connecting == null) onP2p(device) }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(40.dp).clip(CircleShape).background(c.primarySoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.Wifi,
                                null,
                                tint = c.primary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                Fmt.ltr(device.name),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (connecting == device.address) "در حال اتصال…"
                                else "وای‌فای دایرکت",
                                style = MaterialTheme.typography.labelSmall,
                                color = c.muted
                            )
                        }
                        Text(
                            if (connecting == device.address) "…" else "اتصال",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (connecting == null) c.primary else c.muted
                        )
                    }
                }
            }
        }
        if (peers.isNotEmpty() && p2pPeers.isNotEmpty()) {
            item {
                Text(
                    "روی همین وای‌فای",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
            }
        }
        items(peers, key = { "net-${it.id}" }) { peer ->
            GCard(padding = 12.dp, onClick = { onPeer(peer) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(40.dp).clip(CircleShape).background(c.primarySoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            peer.name.take(1),
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = c.primary
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            Fmt.ltr(peer.name),
                            style = MaterialTheme.typography.titleSmall,
                            color = c.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            Fmt.ltr(peer.ip) + if (peer.trusted) " · مورد اعتماد" else "",
                            style = MaterialTheme.typography.labelSmall,
                            color = c.muted
                        )
                    }
                    Text(
                        "اتصال",
                        style = MaterialTheme.typography.labelLarge,
                        color = c.primary
                    )
                }
            }
        }
    }
    }
    }
}

/**
 * Wi-Fi Direct: no router and no internet. Both phones keep the app open;
 * one searches and taps the other, Android forms a group, and the two phones
 * register with each other automatically. Once paired the peer shows up here
 * and can be used to send in either direction.
 */
@Composable
private fun DirectPanel(
    core: Core,
    connecting: String?,
    onPeer: (PeerDevice) -> Unit,
    onP2p: (WifiDirectPeer) -> Unit
) {
    val c = LocalG.current
    val context = LocalContext.current
    val state by core.wifiDirect.state.collectAsStateWithLifecycle()
    val peers by core.peers.collectAsStateWithLifecycle()

    var granted by remember { mutableStateOf(WifiDirect.hasPermission(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { ok ->
        granted = ok
        if (ok) {
            core.wifiDirect.refresh()
            core.wifiDirect.discover()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = WifiDirect.hasPermission(context)
        if (now != granted) granted = now
    }

    LaunchedEffect(granted) {
        if (!granted) return@LaunchedEffect
        core.wifiDirect.refresh()
        core.wifiDirect.discover()
        while (true) {
            delay(6000)
            val current = core.wifiDirect.state.value
            if (current.groupFormed) core.wifiDirect.requestInfo() else core.wifiDirect.discover()
        }
    }

    val p2pPeers = peers.values
        .filter { Net.isP2pAddress(it.ip) }
        .sortedByDescending { it.lastSeen }

    if (!state.supported) {
        GCard(padding = 18.dp) {
            Text(
                "این گوشی از وای‌فای دایرکت پشتیبانی نمی‌کند. با وای‌فای مشترک یا اسکن بارکد امتحان کن.",
                style = MaterialTheme.typography.bodyMedium,
                color = c.muted
            )
        }
        return
    }

    if (!granted) {
        GCard(padding = 18.dp) {
            Text(
                "برای اتصال مستقیم بدون مودم، به قاصدک اجازهٔ دیدن دستگاه‌های نزدیک را بده.",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(c.primary)
                    .clickable { permissionLauncher.launch(WifiDirect.requiredPermission()) }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("اجازه دادن", style = MaterialTheme.typography.labelLarge, color = c.onPrimary)
            }
        }
        return
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            GCard(padding = 16.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Wifi, null, tint = c.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (state.groupFormed) "وای‌فای دایرکت برقرار است"
                            else "بدون مودم و اینترنت",
                            style = MaterialTheme.typography.titleMedium,
                            color = c.text
                        )
                        Text(
                            if (state.groupFormed) {
                                if (state.groupOwner) "این گوشی میزبان گروه است"
                                else "به گوشی میزبان وصل هستی"
                            } else {
                                "روی هر دو گوشی قاصدک باز باشد؛ یکی جست‌وجو کند و گوشی مقابل را بزند."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                }
            }
        }

        if (state.groupFormed) {
            if (p2pPeers.isNotEmpty()) {
                items(p2pPeers, key = { "p2p-${it.id}" }) { peer ->
                    GCard(padding = 12.dp, onClick = { onPeer(peer) }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(40.dp).clip(CircleShape).background(c.primarySoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    peer.name.take(1),
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                    color = c.primary
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    Fmt.ltr(peer.name),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = c.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    Fmt.ltr(peer.ip) + " · جفت‌شده",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.muted
                                )
                            }
                            Text("ارسال فایل", style = MaterialTheme.typography.labelLarge, color = c.primary)
                        }
                    }
                }
            } else {
                item {
                    GCard(padding = 16.dp) {
                        Text(
                            if (state.groupOwner) {
                                "گوشی مقابل هنوز وصل نشده است. تا برنامهٔ قاصدک روی آن باز شود صبر کن."
                            } else {
                                "در حال جفت‌سازی با گوشی مقابل… برنامهٔ قاصدک را روی آن باز نگه دار."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                }
            }
            state.message?.let { msg ->
                item {
                    Text(msg, style = MaterialTheme.typography.labelSmall, color = c.muted)
                }
            }
            item {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceAlt)
                        .clickable { core.wifiDirect.removeGroup() }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("قطع وای‌فای دایرکت", style = MaterialTheme.typography.labelLarge, color = c.error)
                }
            }
        } else {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PanelButton(
                        title = "جست‌وجوی گوشی‌ها",
                        icon = Icons.Rounded.Refresh,
                        modifier = Modifier.weight(1f)
                    ) {
                        core.wifiDirect.discover()
                        core.wifiDirect.requestPeers()
                    }
                    PanelButton(
                        title = "میزبانی این گوشی",
                        icon = Icons.Rounded.Wifi,
                        modifier = Modifier.weight(1f)
                    ) {
                        core.wifiDirect.createGroup()
                    }
                }
            }
            state.message?.let { msg ->
                item {
                    Text(msg, style = MaterialTheme.typography.labelSmall, color = c.muted)
                }
            }
            val discovered = state.peers.filter {
                it.address.isNotBlank() && it.address != state.selfAddress
            }
            if (discovered.isEmpty()) {
                item {
                    GCard(padding = 16.dp) {
                        Text(
                            "هنوز گوشی‌ای پیدا نشده. روی گوشی مقابل هم قاصدک را باز کن، سپس دوباره جست‌وجو بزن.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                }
            } else {
                items(discovered, key = { it.address }) { device ->
                    GCard(
                        padding = 12.dp,
                        onClick = { if (connecting == null) onP2p(device) }
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Devices, null, tint = c.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    Fmt.ltr(device.name),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = c.text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    Fmt.ltr(device.address),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.muted
                                )
                            }
                            Text(
                                if (device.available && connecting != device.address) "اتصال"
                                else if (connecting == device.address) "در حال اتصال…"
                                else "در دسترس نیست",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (device.available && connecting == null) c.primary else c.muted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelButton(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalG.current
    Row(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(c.surfaceAlt)
            .clickable { onClick() }
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = c.primary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(title, style = MaterialTheme.typography.labelMedium, color = c.text)
    }
}

/** Your own code, always one tap away so the other side can type it in. */
@Composable
private fun MyCodeCard(code: String, onClick: () -> Unit, onRefresh: () -> Unit) {
    val c = LocalG.current
    GCard(modifier = Modifier.padding(18.dp), padding = 14.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable { onClick() }) {
                Text(
                    "کد من برای دستگاه مقابل",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
                Text(
                    Fmt.fa(code.chunked(3).joinToString(" ")),
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 26.sp
                    ),
                    color = c.primary
                )
            }
            IconButton(onClick = onClick) {
                Icon(Icons.Rounded.QrCode, "نمایش بارکد", tint = c.primary)
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Rounded.Refresh, "کد تازه", tint = c.muted)
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            "برای کد تازه، دکمهٔ بازآوری را بزن.",
            style = MaterialTheme.typography.labelSmall,
            color = c.muted
        )
    }
}

private val qrReader = MultiFormatReader().apply {
    setHints(
        mapOf(
            DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true
        )
    )
}

private fun decodeQr(image: ImageProxy): String? {
    return runCatching {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val data = ByteArray(buffer.remaining())
        buffer.get(data)
        val source = PlanarYUVLuminanceSource(
            data,
            plane.rowStride,
            image.height,
            0,
            0,
            image.width,
            image.height,
            false
        )
        val bitmap = BinaryBitmap(HybridBinarizer(source))
        synchronized(qrReader) {
            qrReader.decodeWithState(bitmap).text
        }
    }.getOrNull()
}
