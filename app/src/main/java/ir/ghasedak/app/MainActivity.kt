package ir.ghasedak.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.ui.screens.ChatScreen
import ir.ghasedak.app.ui.screens.GroupsScreen
import ir.ghasedak.app.ui.screens.HomeScreen
import ir.ghasedak.app.ui.screens.LockGate
import ir.ghasedak.app.ui.screens.QrScreen
import ir.ghasedak.app.ui.screens.ScanScreen
import ir.ghasedak.app.ui.screens.SendScreen
import ir.ghasedak.app.ui.screens.SetupGate
import ir.ghasedak.app.ui.screens.SettingsScreen
import ir.ghasedak.app.ui.screens.linkMethodLabel
import ir.ghasedak.app.ui.screens.TransfersScreen
import ir.ghasedak.app.ui.screens.UpdatesScreen
import ir.ghasedak.app.ui.theme.GhasedakTheme
import ir.ghasedak.app.ui.theme.LocalG
import ir.ghasedak.app.ui.theme.appBackgroundBrush
import ir.ghasedak.app.util.ApkCheck
import ir.ghasedak.app.util.ApkInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val core = Core.init(applicationContext)
        handleShareIntent(intent, core)
        setContent {
            val state by core.state.collectAsStateWithLifecycle()
            GhasedakTheme(mode = state.settings.themeMode) {
                val baseDensity = LocalDensity.current
                val scale = state.settings.fontScale.coerceIn(0.85f, 1.3f)
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(baseDensity.density, baseDensity.fontScale * scale)
                ) {
                    LockGate(core) {
                        SetupGate(core) {
                            AppRoot(core)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent, Core.init(applicationContext))
    }

    /** Files or text shared from another app land on the Send screen. */
    @Suppress("DEPRECATION")
    private fun handleShareIntent(intent: Intent?, core: Core) {
        if (intent == null) return
        val uris = ArrayList<String>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val stream = intent.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                if (stream != null) uris.add(stream.toString())
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()
                if (uris.isEmpty() && text.isNotBlank()) core.offerSharedText(text)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = intent.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)
                streams?.forEach { if (it != null) uris.add(it.toString()) }
            }
        }
        if (uris.isNotEmpty()) core.offerSharedUris(uris)
    }
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab("home", "خانه", Icons.Rounded.Home),
    Tab("send", "ارسال", Icons.Rounded.Upload),
    Tab("chat", "چت", Icons.Rounded.Chat),
    Tab("transfers", "انتقال", Icons.Rounded.SwapVert),
    Tab("groups", "گروه", Icons.Rounded.Groups),
    Tab("updates", "آپدیت", Icons.Rounded.SystemUpdate)
)

@Composable
private fun AppRoot(core: Core) {
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: "home"
    // Routes with arguments look like "send?peers={peers}" or "chat?peer={peer}";
    // the bottom bar must stay on those screens too and mark the right tab.
    val baseRoute = route.substringBefore("?")
    val showBar = true
    val snackbar = remember { SnackbarHostState() }
    val uiScope = rememberCoroutineScope()

    val requests by core.requests.collectAsStateWithLifecycle()
    val install by core.pendingInstall.collectAsStateWithLifecycle()
    val unreadChatPeer by core.unreadChatPeer.collectAsStateWithLifecycle()
    val unreadChatCounts by core.unreadChatCounts.collectAsStateWithLifecycle()
    val pairRequests by core.pairRequests.collectAsStateWithLifecycle()
    val lastLink by core.lastLink.collectAsStateWithLifecycle()
    val transfers by core.transfers.collectAsStateWithLifecycle()
    val sharedUris by core.sharedUris.collectAsStateWithLifecycle()
    val sharedText by core.sharedText.collectAsStateWithLifecycle()

    // Something was shared from another app: land on the Send screen.
    LaunchedEffect(sharedUris.isNotEmpty(), sharedText.isNotBlank()) {
        if (sharedUris.isNotEmpty() || sharedText.isNotBlank()) {
            nav.navigate("send") { launchSingleTop = true }
        }
    }

    // A new chat message no longer interrupts with a popup: the «چت» tab gets
    // a small dot instead, and opening that conversation clears it.

    // Both phones say "connected" as soon as the link is up: the scanner gets
    // "you connected to X", the scanned phone gets "X connected", and the
    // message names the link (Wi-Fi, QR, code, Direct or hotspot) so the user
    // knows what is actually connected.
    LaunchedEffect(lastLink?.id) {
        val link = lastLink ?: return@LaunchedEffect
        val how = linkMethodLabel(link.method)
        val text = if (link.incoming) {
            "«${link.peerName}» به این دستگاه متصل شد ✅\nروش اتصال: $how — حالا می‌توانید چت و فایل بفرستید."
        } else {
            "به «${link.peerName}» متصل شدید ✅\nروش اتصال: $how — حالا می‌توانید چت و فایل بفرستید."
        }
        snackbar.showSnackbar(text, duration = SnackbarDuration.Long)
    }

    // After the system installer closes, confirm that the remembered update
    // really landed and tell the user which version is installed now.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val message = ApkInstaller.checkPostInstall(core.context)
                if (message != null) {
                    uiScope.launch { snackbar.showSnackbar(message, duration = SnackbarDuration.Long) }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // When a file starts arriving, go straight to the incoming list so the
    // receiver sees it coming and its progress.
    val seenIncoming = remember { mutableSetOf<String>() }
    LaunchedEffect(transfers) {
        val activeIncoming = transfers.filter { it.direction == Direction.IN && !it.isFinished }
        val fresh = activeIncoming.filter { seenIncoming.add(it.id) }
        if (fresh.isEmpty()) return@LaunchedEffect
        val entry = nav.currentBackStackEntry ?: return@LaunchedEffect
        val resumed = entry.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (resumed && entry.destination.route != "transfers") {
            core.focusTransfers(1)
            nav.navigate("transfers") { launchSingleTop = true }
        }
    }

    Box(Modifier.fillMaxSize().background(appBackgroundBrush())) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (showBar) {
                    GhasedakBottomBar(
                        current = baseRoute,
                        chatUnread = unreadChatPeer.isNotBlank(),
                        chatUnreadCount = unreadChatCounts.values.sum()
                    ) { target ->
                        // Always land on the tab itself and keep Home at the
                        // bottom of the stack, so Home is reachable from every
                        // screen (transfers, scan, settings, chat…).
                        nav.navigate(target) {
                            launchSingleTop = true
                            popUpTo("home") { inclusive = false }
                        }
                    }
                }
            }
        ) { padding ->
            NavHost(
                navController = nav,
                startDestination = "home",
                modifier = Modifier.padding(padding)
            ) {
                composable("home") {
                    HomeScreen(
                        core = core,
                        onSend = { nav.navigate("send") },
                        onScan = { nav.navigate("scan") },
                        onShowQr = { nav.navigate("qr") },
                        onTransfers = { nav.navigate("transfers") },
                        onSettings = { nav.navigate("settings") },
                        onPeers = { nav.navigate("send") }
                    )
                }
                composable(
                    route = "send?peers={peers}",
                    arguments = listOf(navArgument("peers") { defaultValue = "" })
                ) { entry ->
                    val preset = entry.arguments?.getString("peers").orEmpty()
                        .split(",").filter { it.isNotBlank() }
                    SendScreen(
                        core = core,
                        presetPeerIds = preset,
                        onSent = { nav.navigate("transfers") { popUpTo("home") } },
                        onConnect = { nav.navigate("scan") }
                    )
                }
                composable("transfers") { TransfersScreen(core) }
                composable(
                    route = "chat?peer={peer}",
                    arguments = listOf(navArgument("peer") { defaultValue = "" })
                ) { entry ->
                    val peerId = entry.arguments?.getString("peer").orEmpty()
                    ChatScreen(
                        core = core,
                        presetPeerId = peerId,
                        onConnect = { nav.navigate("scan") }
                    )
                }
                composable("groups") {
                    GroupsScreen(
                        core = core,
                        onSendToGroup = { group ->
                            nav.navigate("send?peers=" + group.memberIds.joinToString(","))
                        },
                        onChatGroup = { group ->
                            nav.navigate("chat?peer=" + Uri.encode(core.groupKey(group.id)))
                        }
                    )
                }
                composable("updates") {
                    UpdatesScreen(core, onNeedPeers = { nav.navigate("home") })
                }
                composable("settings") {
                    SettingsScreen(
                        core = core,
                        onBack = { nav.popBackStack() },
                        onScan = { nav.navigate("scan") }
                    )
                }
                composable("scan") {
                    ScanScreen(
                        core = core,
                        onBack = { nav.popBackStack() },
                        onShowQr = { nav.navigate("qr") },
                        onPaired = { peer ->
                            nav.navigate("chat?peer=${peer.id}") {
                                popUpTo("home")
                            }
                        }
                    )
                }
                composable("qr") {
                    QrScreen(core = core, onBack = { nav.popBackStack() })
                }
            }
        }
    }

    val request = requests.firstOrNull()
    if (request != null) {
        AlertDialog(
            onDismissRequest = { core.answerRequest(request.id, false) },
            title = { Text(if (request.update != null) "بروزرسانی رسید" else "درخواست دریافت") },
            text = {
                Column {
                    Text(
                        Fmt.fa("از ${request.peerName}"),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Spacer(Modifier.height(6.dp))
                    request.update?.let { update ->
                        Text(
                            Fmt.fa("نسخهٔ ${update.versionName} کانال ${update.channelName}"),
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (update.changelog.isNotBlank()) {
                            Text(update.changelog, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    request.files.take(4).forEach { file ->
                        Text(
                            Fmt.fa("${file.name} · ${Fmt.size(file.size)}"),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (request.files.size > 4) {
                        Text(Fmt.fa("و ${request.files.size - 4} فایل دیگر"))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        Fmt.fa("حجم کل: ${Fmt.size(request.totalSize)}"),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { core.answerRequest(request.id, true) }) { Text("قبول") }
            },
            dismissButton = {
                TextButton(onClick = { core.answerRequest(request.id, false) }) { Text("رد") }
            }
        )
    }

    val pairing = pairRequests.firstOrNull()
    if (pairing != null) {
        AlertDialog(
            onDismissRequest = { core.answerPairing(pairing.id, false) },
            title = { Text("درخواست اتصال") },
            text = {
                Column {
                    Text(
                        Fmt.fa("${pairing.peerName} می‌خواهد به این دستگاه وصل شود."),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        Fmt.fa("اثرانگشت: ${pairing.fingerprint}"),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "اگر این دستگاه را نمی‌شناسی، رد کن.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { core.answerPairing(pairing.id, true) }) { Text("اجازه بده") }
            },
            dismissButton = {
                TextButton(onClick = { core.answerPairing(pairing.id, false) }) { Text("رد") }
            }
        )
    }

    val pending = install
    if (pending != null) {
        var checking by remember(pending.path) { mutableStateOf(true) }
        var check by remember(pending.path) { mutableStateOf<ApkCheck?>(null) }
        LaunchedEffect(pending.path) {
            checking = true
            check = withContext(Dispatchers.IO) {
                ApkInstaller.verify(
                    core.context,
                    File(pending.path),
                    expectedPackage = pending.packageName,
                    expectedVersionCode = pending.versionCode,
                    expectedVersionName = pending.versionName,
                    expectedSha256 = pending.sha256
                )
            }
            checking = false
        }
        val result = check
        AlertDialog(
            onDismissRequest = { if (!checking) core.clearInstallOffer() },
            title = {
                Text(
                    when {
                        pending.isUpdate -> "بروزرسانی کنید"
                        pending.packageName.isNotBlank() -> "نصب برنامه"
                        else -> "نسخهٔ جدید قاصدک"
                    }
                )
            },
            text = {
                Column {
                    val version = pending.versionName.ifBlank { "نسخهٔ " + pending.versionCode }
                    Text(
                        Fmt.fa(
                            if (pending.isUpdate)
                                "برنامهٔ روی این گوشی قدیمی است. $version دریافت شد؛ برای بروزرسانی دکمهٔ زیر را بزن."
                            else "$version دریافت شد. برای نصب، اجازهٔ نصب بسته لازم است."
                        )
                    )
                    if (pending.isUpdate) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "فقط بخش‌های تغییرکرده منتقل شده و اطلاعات برنامه حفظ می‌شود.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    when {
                        checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "بررسی امنیتی فایل نصب…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        result != null && !result.ok -> Text(
                            result.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                        result != null -> {
                            Text(
                                "بررسی امنیتی کامل شد: امضا، نام بسته و شمارهٔ نسخه درست است.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (result.sha256.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    Fmt.ltr("SHA-256: " + result.sha256.take(16) + "…"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !checking && result?.ok == true,
                    onClick = {
                        val r = result ?: return@TextButton
                        val file = File(pending.path)
                        if (ApkInstaller.canInstall(core.context)) {
                            ApkInstaller.markPending(
                                core.context,
                                r.packageName,
                                r.versionCode,
                                r.versionName
                            )
                            val started = ApkInstaller.install(core.context, file)
                            if (!started) {
                                uiScope.launch {
                                    snackbar.showSnackbar("باز کردن نصب‌کننده ممکن نشد؛ دوباره تلاش کن.")
                                }
                            }
                        } else {
                            ApkInstaller.requestPermission(core.context)
                        }
                        core.clearInstallOffer()
                    }
                ) { Text(if (pending.isUpdate) "بروزرسانی و نصب" else "نصب") }
            },
            dismissButton = {
                TextButton(onClick = { core.clearInstallOffer() }) { Text("بعداً") }
            }
        )
    }
}

@Composable
private fun GhasedakBottomBar(
    current: String,
    chatUnread: Boolean = false,
    chatUnreadCount: Int = 0,
    onSelect: (String) -> Unit
) {
    val c = LocalG.current
    Row(
        Modifier
            .fillMaxWidth()
            // Ride above the gesture/navigation bar instead of hiding behind it.
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(26.dp))
            .background(c.surface)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        tabs.forEach { tab ->
            val active = tab.route == current
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (active) c.primarySoft else Color.Transparent)
                    .clickable { onSelect(tab.route) }
                    .padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(contentAlignment = Alignment.TopEnd) {
                    Icon(
                        tab.icon,
                        tab.label,
                        tint = if (active) c.primary else c.muted,
                        modifier = Modifier.size(21.dp)
                    )
                    if (tab.route == "chat" && chatUnread) {
                        if (chatUnreadCount > 0) {
                            Box(
                                Modifier
                                    .clip(CircleShape)
                                    .background(c.error)
                                    .padding(horizontal = 4.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    Fmt.fa(if (chatUnreadCount > 99) "99+" else chatUnreadCount.toString()),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.onPrimary
                                )
                            }
                        } else {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(c.error)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    tab.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) c.primary else c.muted,
                    maxLines = 1
                )
            }
        }
    }
}
