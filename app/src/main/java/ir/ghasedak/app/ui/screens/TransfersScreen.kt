package ir.ghasedak.app.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.util.PublicStore
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.TransferItem
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.FileBadge
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SoftPill
import ir.ghasedak.app.ui.theme.LocalG
import java.io.File

@Composable
fun TransfersScreen(core: Core) {
    val c = LocalG.current
    val transfers by core.transfers.collectAsStateWithLifecycle()
    var tab by remember { mutableIntStateOf(0) }

    // When a file starts arriving the app jumps to the incoming tab.
    val focus by core.transfersFocus.collectAsStateWithLifecycle()
    LaunchedEffect(focus) {
        if (focus >= 0) {
            tab = focus.coerceIn(0, 2)
            core.consumeTransfersFocus()
        }
    }

    var category by remember { mutableStateOf("همه") }
    var query by remember { mutableStateOf("") }

    val active = transfers.filter { !it.isFinished }
    val incoming = transfers
        .filter { it.direction == Direction.IN }
        .sortedBy { if (it.isFinished) 1 else 0 }
    val history = transfers.filter { it.isFinished }
    val categories = listOf("همه", "عکس", "فیلم", "آهنگ", "فایل", "APK")
    val needle = query.trim().lowercase()
    fun matches(item: TransferItem): Boolean =
        needle.isEmpty() ||
            item.fileName.lowercase().contains(needle) ||
            item.peerName.lowercase().contains(needle)
    val tabList = when (tab) {
        0 -> active
        1 -> if (category == "همه") incoming else incoming.filter { fileCategory(it) == category }
        else -> history
    }
    val list = tabList.filter { matches(it) }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("انتقال‌ها", style = MaterialTheme.typography.headlineMedium, color = c.text)
            Spacer(Modifier.weight(1f))
            if (history.isNotEmpty()) {
                Text(
                    "پاک‌کردن",
                    style = MaterialTheme.typography.labelLarge,
                    color = c.muted,
                    modifier = Modifier.clickable { core.clearHistory() }.padding(6.dp)
                )
            }
        }

        Row(
            Modifier
                .padding(horizontal = 18.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.surfaceAlt)
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            TabButton("در حال انجام", active.size, tab == 0, Modifier.weight(1f)) { tab = 0 }
            TabButton("دریافتی‌ها", incoming.size, tab == 1, Modifier.weight(1f)) { tab = 1 }
            TabButton("تاریخچه", history.size, tab == 2, Modifier.weight(1f)) { tab = 2 }
        }

        if (tab == 1 && incoming.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                categories.forEach { name ->
                    val count = if (name == "همه") incoming.size
                    else incoming.count { fileCategory(it) == name }
                    val activeCat = category == name
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (activeCat) c.primarySoft else c.surfaceAlt)
                            .clickable { category = name }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            if (count > 0) Fmt.fa("$name $count") else name,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (activeCat) c.primary else c.muted,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        if (tab != 0) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                placeholder = { Text("جست‌وجوی نام فایل یا دستگاه", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = c.muted, modifier = Modifier.size(18.dp)) },
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(10.dp))
        }

        if (list.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                EmptyState(
                    icon = when (tab) {
                        0 -> Icons.Rounded.Upload
                        1 -> Icons.Rounded.Download
                        else -> Icons.Rounded.History
                    },
                    title = when (tab) {
                        0 -> "انتقال فعالی نیست"
                        1 -> if (category == "همه") "هنوز دریافتی‌ای نیست" else "در بخش «$category» چیزی نیست"
                        else -> "تاریخچه خالی است"
                    },
                    subtitle = when (tab) {
                        0 -> "فایلی بفرست تا اینجا زنده ببینی."
                        1 -> if (category == "همه") "فایلی که برایت می‌فرستند همین‌جا زنده نشان داده می‌شود."
                        else "دستهٔ دیگری را انتخاب کن یا همه را ببین."
                        else -> "هر ارسال و دریافتی اینجا ثبت می‌شود."
                    }
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(horizontal = 18.dp),
                contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(list, key = { it.id }) { item ->
                    TransferCard(item, core)
                }
            }
        }
    }
}

@Composable
private fun TabButton(label: String, count: Int, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalG.current
    Box(
        modifier
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) c.surface else Color.Transparent)
            .clickable { onClick() }
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (count > 0) Fmt.fa("$label · $count") else label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) c.text else c.muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun TransferCard(item: TransferItem, core: Core) {
    val c = LocalG.current
    val context = core.context
    GCard(padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileBadge(item.mime, item.fileName)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (item.direction == Direction.IN) Icons.Rounded.Download else Icons.Rounded.Upload,
                        null,
                        tint = c.muted,
                        modifier = Modifier.size(12.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        Fmt.ltr(item.peerName.ifBlank { "دستگاه" }) + " · " + Fmt.size(item.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            StatusPill(item)
        }

        if (!item.isFinished) {
            Spacer(Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { item.progress },
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                color = c.primary,
                trackColor = c.stroke
            )
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    Fmt.percent(item.bytesDone, item.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted
                )
                Text(
                    if (item.speed > 0) Fmt.speed(item.speed) else "در صف",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.primary
                )
            }
        }

        if (item.isFinished) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        Fmt.timeAgo(item.finishedAt.takeIf { it > 0 } ?: item.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted
                    )
                    if (item.status == TransferStatus.DONE &&
                        item.direction == Direction.IN &&
                        item.localPath != null
                    ) {
                        val where = PublicStore.describeLocation(item.localPath, item.mime)
                        if (where != null) {
                            Text(
                                "ذخیره در " + Fmt.ltr(where),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (item.status == TransferStatus.DONE && item.direction == Direction.IN && item.localPath != null) {
                    IconButton(onClick = { openFile(context, item.localPath, item.mime) }) {
                        Icon(Icons.Rounded.OpenInNew, "باز کردن", tint = c.primary, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { shareFile(context, item.localPath, item.mime) }) {
                        Icon(Icons.Rounded.Share, "اشتراک", tint = c.muted, modifier = Modifier.size(18.dp))
                    }
                }
                if (item.status != TransferStatus.DONE && item.direction == Direction.OUT) {
                    IconButton(onClick = { core.engine.retry(item.id) }) {
                        Icon(Icons.Rounded.Refresh, "تلاش دوباره", tint = c.primary, modifier = Modifier.size(18.dp))
                    }
                }
                if (item.error != null) {
                    Text(
                        errorText(item.error),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.error
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(item: TransferItem) {
    val c = LocalG.current
    val (text, color, icon) = when (item.status) {
        TransferStatus.DONE -> Triple("انجام شد", c.success, Icons.Rounded.OpenInNew)
        TransferStatus.FAILED -> Triple("ناموفق", c.error, Icons.Rounded.Cancel)
        TransferStatus.DECLINED -> Triple("رد شد", c.error, Icons.Rounded.Cancel)
        TransferStatus.WAITING_PEER -> Triple("در انتظار دستگاه", c.warn, Icons.Rounded.History)
        TransferStatus.ACTIVE -> Triple("در حال انتقال", c.primary, Icons.Rounded.Upload)
        TransferStatus.PAUSED -> Triple("متوقف", c.warn, Icons.Rounded.Cancel)
        TransferStatus.QUEUED -> Triple("در صف", c.muted, Icons.Rounded.History)
    }
    SoftPill(text = text, color = color, icon = icon)
}

/** Bucket used by the received-files tabs: photo, video, music, APK or other. */
fun fileCategory(item: TransferItem): String {
    val mime = item.mime.lowercase()
    val name = item.fileName.lowercase()
    fun ends(vararg ext: String) = ext.any { name.endsWith(it) }
    return when {
        mime == "application/vnd.android.package-archive" || ends(".apk", ".xapk", ".apks") -> "APK"
        mime.startsWith("image/") || ends(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".heic") -> "عکس"
        mime.startsWith("video/") || ends(".mp4", ".mkv", ".mov", ".avi", ".3gp", ".webm") -> "فیلم"
        mime.startsWith("audio/") || ends(".mp3", ".m4a", ".wav", ".ogg", ".flac", ".aac") -> "آهنگ"
        else -> "فایل"
    }
}

private fun errorText(raw: String): String = when (raw) {
    "checksum" -> "فایل خراب شد"
    "patch failed" -> "بازسازی ناموفق"
    else -> raw
}

fun openFile(context: Context, path: String?, mime: String) {
    if (path == null) return
    runCatching {
        val uri = PublicStore.uriOf(context, path) ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime.ifBlank { "application/octet-stream" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}

fun shareFile(context: Context, path: String?, mime: String) {
    if (path == null) return
    runCatching {
        val uri = PublicStore.uriOf(context, path) ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime.ifBlank { "application/octet-stream" }
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "اشتراک فایل"))
    }
}
