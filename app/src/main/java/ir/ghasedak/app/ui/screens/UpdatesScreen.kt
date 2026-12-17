package ir.ghasedak.app.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.ChannelVersion
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.ui.components.BigActionButton
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SectionHeader
import ir.ghasedak.app.ui.components.SoftPill
import ir.ghasedak.app.ui.theme.LocalG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Updates for قاصدک itself.
 *
 * The phone that has the newer build publishes the APK it is running; the
 * other phones ask for only the blocks that changed since their own version,
 * apply the patch and install. Nothing here is for arbitrary files or other
 * apps: the whole section is the app's own update channel.
 */
@Composable
fun UpdatesScreen(core: Core, onNeedPeers: () -> Unit) {
    val c = LocalG.current
    val state by core.state.collectAsStateWithLifecycle()
    val peers by core.peers.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        runCatching { core.ensureAppChannel() }
    }

    val channel = state.channels.firstOrNull { it.id == Core.APP_CHANNEL_ID }
    if (channel == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("در حال آماده‌سازی…", style = MaterialTheme.typography.bodyMedium, color = c.muted)
        }
        return
    }

    val latest = channel.latest
    val installedCode = BuildConfig.VERSION_CODE
    val newer = latest != null && latest.versionCode > installedCode
    val targets = peers.values.filter {
        it.versionCode == 0 || it.versionCode < installedCode
    }.size

    Column(Modifier.fillMaxSize()) {
        // Fixed header: stays in place while the list scrolls.
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(vertical = 6.dp)) {
            Text("بروزرسانی‌ها", style = MaterialTheme.typography.headlineMedium, color = c.text)
            Text(
                Fmt.fa("نسخهٔ نصب‌شده: ${BuildConfig.VERSION_NAME}"),
                style = MaterialTheme.typography.labelSmall,
                color = c.muted
            )
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)
        ) {
            item {
                GCard(padding = 16.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(c.primarySoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Rounded.SystemUpdate,
                                null,
                                tint = c.primary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("بروزرسانی خود قاصدک", style = MaterialTheme.typography.titleMedium, color = c.text)
                            Text(
                                when {
                                    latest == null ->
                                        "هنوز نسخه‌ای برای ارسال آماده نشده. همین نسخهٔ نصب‌شده را یک بار منتشر کن."
                                    newer ->
                                        Fmt.fa("نسخهٔ ${latest.versionName} آمادهٔ نصب است؛ فقط بخش‌های تغییرکرده منتقل شده.")
                                    latest.versionCode == installedCode ->
                                        Fmt.fa("نسخهٔ ${latest.versionName} منتشر شده و آمادهٔ ارسال است.")
                                    else ->
                                        "نسخهٔ آمادهٔ ارسال قدیمی‌تر از نسخهٔ نصب‌شده است؛ همین نسخه را منتشر کن."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        }
                    }

                }
                Spacer(Modifier.height(12.dp))
            }

            item {
                GCard(padding = 16.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = c.success, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                Fmt.fa("نسخهٔ فعلی: ${BuildConfig.VERSION_NAME}"),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text
                            )
                            Text(
                                if (latest != null && latest.versionCode == installedCode)
                                    "این نسخه منتشر شده است."
                                else
                                    "برای ارسال، این نسخه را یک بار منتشر کن؛ بقیه فقط تفاوت را می‌گیرند.",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.muted
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    BigActionButton(
                        text = "انتشار همین نسخهٔ نصب‌شده",
                        icon = Icons.Rounded.CloudUpload,
                        enabled = !busy,
                        onClick = {
                            if (!busy) {
                                busy = true
                                notice = null
                                scope.launch {
                                    val v = withContext(Dispatchers.IO) { core.publishInstalledApp() }
                                    busy = false
                                    notice = if (v != null) {
                                        Fmt.fa("نسخهٔ ${v.versionName} منتشر شد؛ حالا می‌توانی برای گوشی‌های دیگر بفرستی.")
                                    } else {
                                        "فایل برنامه پیدا نشد؛ دوباره امتحان کن."
                                    }
                                }
                            }
                        }
                    )
                    notice?.let { text ->
                        Spacer(Modifier.height(8.dp))
                        Text(text, style = MaterialTheme.typography.labelSmall, color = c.primary)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            if (latest != null && newer && File(latest.path).exists()) {
                item {
                    GCard(padding = 14.dp) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Download, null, tint = c.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    Fmt.fa("نسخهٔ ${latest.versionName} آمادهٔ نصب"),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = c.text
                                )
                                Text(
                                    Fmt.fa("${Fmt.size(latest.size)} · فقط تفاوت نسخه دریافت شد"),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = c.muted
                                )
                            }
                            TextButton(onClick = {
                                core.offerInstall(latest.path, latest.versionCode)
                            }) { Text("نصب") }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }

            item {
                SectionHeader(title = "گوشی‌های اطراف", icon = Icons.Rounded.SystemUpdate)
            }

            val peerList = peers.values.sortedBy { it.name }
            if (peerList.isEmpty()) {
                item {
                    GCard(padding = 12.dp) {
                        Text(
                            "هنوز گوشی‌ای پیدا نشده. روی هر دو گوشی وای‌فای روشن باشد تا اینجا بیایند.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                }
            } else {
                items(peerList, key = { it.id }) { peer ->
                    PeerUpdateRow(
                        peer = peer,
                        installedCode = installedCode,
                        busy = busy,
                        onUpdate = {
                            if (!busy) {
                                busy = true
                                notice = null
                                scope.launch {
                                    val v = withContext(Dispatchers.IO) { core.publishInstalledApp() }
                                    if (v == null) {
                                        busy = false
                                        notice = "فایل برنامه پیدا نشد؛ دوباره امتحان کن."
                                        return@launch
                                    }
                                    val fresh = core.peers.value.values.firstOrNull { it.id == peer.id } ?: peer
                                    core.sendChannelVersion(channel.id, listOf(fresh))
                                    busy = false
                                    notice = Fmt.fa("بروزرسانی برای «${peer.name}» فرستاده شد.")
                                }
                            }
                        }
                    )
                    Spacer(Modifier.height(8.dp))
                }
                item { Spacer(Modifier.height(8.dp)) }
            }

            item {
                SectionHeader(title = "نسخه‌ها", icon = Icons.Rounded.SystemUpdate)
            }

            if (channel.versions.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.CloudUpload,
                        title = "نسخه‌ای نیست",
                        subtitle = "همین نسخهٔ نصب‌شده را منتشر کن."
                    )
                }
            } else {
                items(channel.versions, key = { it.versionCode }) { version ->
                    VersionRow(
                        version = version,
                        installed = version.versionCode == installedCode,
                        canInstall = version.versionCode > installedCode && File(version.path).exists(),
                        onInstall = { core.offerInstall(version.path, version.versionCode) }
                    )
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        Box(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 18.dp)) {
            BigActionButton(
                text = if (targets == 0) "همهٔ گوشی‌های اطراف به‌روزند"
                else Fmt.fa("بروزرسانی کنید — ارسال به $targets دستگاه"),
                icon = Icons.Rounded.SystemUpdate,
                enabled = targets > 0 && !busy,
                onClick = {
                    if (!busy) {
                        busy = true
                        notice = null
                        scope.launch {
                            val v = withContext(Dispatchers.IO) { core.publishInstalledApp() }
                            if (v == null) {
                                busy = false
                                notice = "فایل برنامه پیدا نشد؛ دوباره امتحان کن."
                                return@launch
                            }
                            val list = core.peers.value.values.filter {
                                it.versionCode == 0 || it.versionCode < installedCode
                            }
                            if (list.isEmpty()) {
                                busy = false
                                onNeedPeers()
                            } else {
                                core.sendChannelVersion(channel.id, list)
                                busy = false
                                notice = Fmt.fa("ارسال بروزرسانی به ${list.size} دستگاه شروع شد.")
                            }
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun PeerUpdateRow(
    peer: PeerDevice,
    installedCode: Int,
    busy: Boolean,
    onUpdate: () -> Unit
) {
    val c = LocalG.current
    val older = peer.versionCode in 1 until installedCode
    val unknown = peer.versionCode == 0
    val newer = peer.versionCode > installedCode
    val needsUpdate = older || unknown
    GCard(padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(c.primarySoft),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    peer.name.take(1),
                    style = MaterialTheme.typography.titleSmall,
                    color = c.primary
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
                    when {
                        older -> Fmt.fa("نسخهٔ قاصدک روی این گوشی قدیمی است — بروزرسانی کنید")
                        unknown -> "نسخهٔ قاصدک روی این گوشی مشخص نیست — بروزرسانی کنید"
                        newer -> "نسخهٔ جدیدتری روی این گوشی نصب است"
                        else -> "قاصدک روی این گوشی به‌روز است"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (needsUpdate) c.warn else if (newer) c.accent else c.success
                )
            }
            if (needsUpdate) {
                TextButton(onClick = onUpdate, enabled = !busy) {
                    Text("بروزرسانی کنید", color = c.primary)
                }
            }
        }
    }
}

@Composable
private fun VersionRow(
    version: ChannelVersion,
    installed: Boolean,
    canInstall: Boolean,
    onInstall: () -> Unit
) {
    val c = LocalG.current
    GCard(padding = 12.dp) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.surfaceAlt),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        Fmt.fa(version.versionName),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.primary
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        version.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        color = c.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        Fmt.fa("${Fmt.size(version.size)} · ${Fmt.timeAgo(version.createdAt)}"),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted
                    )
                    if (version.changelog.isNotBlank()) {
                        Text(
                            version.changelog,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted,
                            maxLines = 2
                        )
                    }
                }
                when {
                    installed -> SoftPill(text = "نصب‌شده", color = c.success)
                    canInstall -> TextButton(onClick = onInstall) { Text("نصب") }
                }
            }
        }
    }
}
