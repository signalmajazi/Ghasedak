package ir.ghasedak.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import ir.ghasedak.app.data.Channel
import ir.ghasedak.app.data.ChannelVersion
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.ui.components.BigActionButton
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SectionHeader
import ir.ghasedak.app.ui.components.SoftPill
import ir.ghasedak.app.ui.theme.LocalG
import kotlinx.coroutines.launch

@Composable
fun UpdatesScreen(core: Core, onNeedPeers: () -> Unit) {
    val c = LocalG.current
    val state by core.state.collectAsStateWithLifecycle()
    val peers by core.peers.collectAsStateWithLifecycle()
    var createDialog by remember { mutableStateOf(false) }
    var openId by remember { mutableStateOf<String?>(null) }
    val channels = state.channels
    val open = channels.firstOrNull { it.id == openId }

    if (open != null) {
        ChannelDetail(
            core = core,
            channel = open,
            peerCount = peers.size,
            onBack = { openId = null },
            onNeedPeers = onNeedPeers
        )
        return
    }

    Column(Modifier.fillMaxSize()) {
        // Fixed header: stays in place while the list scrolls.
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp)
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("بروزرسانی", style = MaterialTheme.typography.headlineMedium, color = c.text)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { createDialog = true }) {
                Icon(Icons.Rounded.Add, "کانال جدید", tint = c.primary)
            }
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
                        Icon(Icons.Rounded.SystemUpdate, null, tint = c.primary, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("کانال بروزرسانی", style = MaterialTheme.typography.titleMedium, color = c.text)
                        Text(
                            "نسخهٔ جدید را یک بار منتشر کن؛ بقیه فقط تفاوت را می‌گیرند و خودکار بروز می‌شوند.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        if (channels.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Rounded.CloudUpload,
                    title = "کانالی نیست",
                    subtitle = "یک کانال بساز، مثلاً برای اپ خودت یا فایل‌های تیم."
                )
            }
        } else {
            items(channels, key = { it.id }) { channel ->
                ChannelCard(channel = channel, onClick = { openId = channel.id })
                Spacer(Modifier.height(10.dp))
            }
        }
        }
    }

    if (createDialog) {
        var name by remember { mutableStateOf("") }
        var description by remember { mutableStateOf("") }
        var packageName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { createDialog = false },
            title = { Text("کانال جدید") },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("نام کانال") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it },
                        label = { Text("توضیح کوتاه") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = packageName,
                        onValueChange = { packageName = it },
                        label = { Text("نام بستهٔ اپ (اختیاری)") },
                        placeholder = { Text("com.example.app") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "اگر برای اپ اندرویدی است، نام بسته را بگذار تا روی دستگاه گیرنده نصب هم بشود.",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted
                    )
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val created = core.createChannel(name, description, packageName)
                    createDialog = false
                    openId = created.id
                }) { Text("ساختن") }
            },
            dismissButton = { TextButton(onClick = { createDialog = false }) { Text("لغو") } }
        )
    }
}

@Composable
private fun ChannelCard(channel: Channel, onClick: () -> Unit) {
    val c = LocalG.current
    val latest = channel.latest
    val isSelf = channel.packageName.isNotBlank() && channel.packageName == "ir.ghasedak.app"
    val newer = isSelf && latest != null && latest.versionCode > BuildConfig.VERSION_CODE
    GCard(padding = 14.dp, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Verified, null, tint = c.accent, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(channel.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                Text(
                    if (latest != null) Fmt.fa("نسخهٔ ${latest.versionName} · ${Fmt.size(latest.size)}")
                    else "هنوز نسخه‌ای منتشر نشده",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
            }
            if (newer) SoftPill(text = "نسخهٔ جدید", color = c.success)
        }
    }
}

@Composable
private fun ChannelDetail(
    core: Core,
    channel: Channel,
    peerCount: Int,
    onBack: () -> Unit,
    onNeedPeers: () -> Unit
) {
    val c = LocalG.current
    val scope = rememberCoroutineScope()
    var publishDialog by remember { mutableStateOf(false) }
    var pendingUri by remember { mutableStateOf<String?>(null) }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                core.context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val file = core.importChannelFile(channel.id, uri, "")
            if (file != null) {
                val next = (channel.latest?.versionCode ?: 0) + 1
                core.publishVersion(channel.id, file, next, "1.0.$next", "")
                publishDialog = false
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "بازگشت", tint = c.text) }
            Text(
                channel.name,
                style = MaterialTheme.typography.headlineSmall,
                color = c.text,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { core.deleteChannel(channel.id); onBack() }) {
                Icon(Icons.Rounded.Delete, "حذف کانال", tint = c.error)
            }
        }

        LazyColumn(
            Modifier.weight(1f).padding(horizontal = 18.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                GCard(padding = 16.dp) {
                    val latest = channel.latest
                    Text(
                        channel.description.ifBlank { "بدون توضیح" },
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.muted
                    )
                    Spacer(Modifier.height(10.dp))
                    if (latest != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.CheckCircle, null, tint = c.success, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                Fmt.fa("آخرین نسخه: ${latest.versionName}"),
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    BigActionButton(
                        text = "انتشار نسخهٔ جدید",
                        icon = Icons.Rounded.CloudUpload,
                        onClick = { pickFile.launch(arrayOf("*/*")) }
                    )
                    Spacer(Modifier.height(8.dp))
                    if (channel.packageName.isNotBlank() && channel.packageName == "ir.ghasedak.app") {
                        TextButton(onClick = {
                            val apk = core.selfApk()
                            if (apk != null) {
                                val copy = core.importFromPath(channel.id, apk)
                                if (copy != null) {
                                    core.publishVersion(
                                        channel.id, copy, BuildConfig.VERSION_CODE,
                                        BuildConfig.VERSION_NAME, "نسخهٔ نصب‌شده روی این گوشی"
                                    )
                                }
                            }
                        }) {
                            Text("انتشار همین نسخهٔ نصب‌شدهٔ قاصدک")
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            item {
                SectionHeader(title = "نسخه‌ها", icon = Icons.Rounded.SystemUpdate)
            }

            if (channel.versions.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.CloudUpload,
                        title = "نسخه‌ای نیست",
                        subtitle = "اولین نسخه را منتشر کن."
                    )
                }
            } else {
                items(channel.versions, key = { it.versionCode }) { version ->
                    VersionRow(version)
                    Spacer(Modifier.height(8.dp))
                }
            }
        }

        Box(Modifier.padding(18.dp)) {
            BigActionButton(
                text = if (peerCount == 0) "دستگاهی نزدیک نیست" else
                    Fmt.fa("ارسال بروزرسانی به $peerCount دستگاه"),
                icon = Icons.Rounded.SystemUpdate,
                enabled = peerCount > 0 && channel.latest != null,
                onClick = {
                    val targets = core.peers.value.values.toList()
                    if (targets.isEmpty()) onNeedPeers()
                    else core.sendChannelVersion(channel.id, targets)
                }
            )
        }
    }

    if (publishDialog) {
        AlertDialog(
            onDismissRequest = { publishDialog = false },
            title = { Text("انتشار نسخه") },
            text = { Text("فایل نسخهٔ جدید را انتخاب کن.") },
            confirmButton = {
                TextButton(onClick = { pickFile.launch(arrayOf("*/*")) }) { Text("انتخاب فایل") }
            },
            dismissButton = { TextButton(onClick = { publishDialog = false }) { Text("لغو") } }
        )
    }
}

@Composable
private fun VersionRow(version: ChannelVersion) {
    val c = LocalG.current
    GCard(padding = 12.dp) {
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
        }
    }
}
