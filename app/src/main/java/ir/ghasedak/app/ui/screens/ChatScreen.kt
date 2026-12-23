package ir.ghasedak.app.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.ChatMessage
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.TransferItem
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.FileBadge
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SoftPill
import ir.ghasedak.app.ui.theme.LocalG
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One row of the chat: either a text message or a transferred file. */
private data class ChatEntry(
    val key: String,
    val at: Long,
    val message: ChatMessage? = null,
    val file: TransferItem? = null
)

@Composable
fun ChatScreen(
    core: Core,
    presetPeerId: String = "",
    onConnect: () -> Unit = {}
) {
    val c = LocalG.current
    val peers by core.peers.collectAsStateWithLifecycle()
    val sessions by core.activeSessions.collectAsStateWithLifecycle()
    val linked by core.connectedPeers.collectAsStateWithLifecycle()
    val methods by core.linkMethods.collectAsStateWithLifecycle()
    val chat by core.chat.collectAsStateWithLifecycle()
    val transfers by core.transfers.collectAsStateWithLifecycle()

    var selectedId by remember {
        mutableStateOf(presetPeerId.ifBlank { core.unreadChatPeer.value })
    }
    LaunchedEffect(presetPeerId) {
        if (presetPeerId.isNotBlank()) selectedId = presetPeerId
    }
    // Opening a conversation clears its unread dot; leaving the screen stops
    // marking messages as read.
    DisposableEffect(selectedId) {
        core.setChatVisible(selectedId)
        onDispose { core.setChatVisible("") }
    }
    val peerList = peers.values.sortedWith(
        compareByDescending<PeerDevice> {
            sessions.containsKey(it.id) || linked.containsKey(it.id)
        }.thenBy { it.name }
    )
    LaunchedEffect(peerList.map { it.id }) {
        if (selectedId.isBlank() && peerList.isNotEmpty()) {
            selectedId = peerList.first().id
        }
    }

    val selected: PeerDevice? = peers[selectedId] ?: if (selectedId.isNotBlank()) {
        runCatching { core.resolvePeer(selectedId) }.getOrNull()
    } else null
    val connected = selected != null &&
        (sessions.containsKey(selected.id) || linked.containsKey(selected.id))
    val method = methods[selected?.id.orEmpty()].orEmpty()

    val entries: List<ChatEntry> = remember(chat, transfers, selectedId) {
        if (selectedId.isBlank()) emptyList() else {
            val msgs = chat.filter { it.peerId == selectedId }.map {
                ChatEntry(key = "m-" + it.id, at = it.at, message = it)
            }
            val files = transfers
                .filter { it.peerId == selectedId && it.kind != "update" }
                .map { ChatEntry(key = "f-" + it.id, at = it.createdAt, file = it) }
            (msgs + files).sortedBy { it.at }
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(entries.size, selectedId) {
        if (entries.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(entries.size - 1) }
        }
    }

    var text by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<ChatMessage?>(null) }
    val fileRequests by core.fileRequests.collectAsStateWithLifecycle()
    var requestDialog by remember { mutableStateOf(false) }
    var requestText by remember { mutableStateOf("") }
    var pendingRequestId by remember { mutableStateOf<String?>(null) }

    // Opening a conversation (or a new message arriving while it is open)
    // sends a read receipt so the other side sees «خوانده شد».
    val lastIncomingId = chat.lastOrNull { it.peerId == selectedId && !it.fromMe }?.id
    LaunchedEffect(selectedId, lastIncomingId, connected) {
        if (connected && selectedId.isNotBlank()) core.notifyChatRead(selected)
    }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = selected ?: return@rememberLauncherForActivityResult
        runCatching {
            uris.forEach {
                core.context.contentResolver.takePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        val files = uris.mapNotNull { core.describe(it) }
        if (files.isNotEmpty()) {
            core.sendOutgoing(files, listOf(target))
            pendingRequestId?.let { core.dismissFileRequest(it) }
            pendingRequestId = null
        }
    }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = selected ?: return@rememberLauncherForActivityResult
        runCatching {
            uris.forEach {
                core.context.contentResolver.takePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        val files = uris.mapNotNull { core.describe(it) }
        if (files.isNotEmpty()) core.sendOutgoing(files, listOf(target))
    }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        // Header
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("چت", style = MaterialTheme.typography.headlineMedium, color = c.text)
                if (selected != null) {
                    Text(
                        Fmt.ltr(selected.name) + " · " + when {
                            connected && method.isNotBlank() -> "متصل با " + linkMethodLabel(method)
                            connected -> "متصل"
                            else -> "آفلاین"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (connected) c.success else c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                } else {
                    Text(
                        "متن، عکس و فایل را مستقیم در چت بفرست",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted
                    )
                }
            }
            if (selected != null && connected) {
                SoftPill(text = linkMethodLabel(method), color = c.success)
            }
        }

        if (peerList.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                peerList.forEach { peer ->
                    val active = peer.id == selectedId
                    val online = sessions.containsKey(peer.id) || linked.containsKey(peer.id)
                    Row(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (active) c.primarySoft else c.surfaceAlt)
                            .clickable {
                                selectedId = peer.id
                                text = ""
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (online) c.success else c.muted)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            Fmt.ltr(peer.name),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (active) c.primary else c.text,
                            maxLines = 1
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (selected == null) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                GCard(padding = 8.dp) {
                    EmptyState(
                        icon = Icons.Rounded.Devices,
                        title = "با کسی وصل نیستی",
                        subtitle = "برای چت و ارسال فایل، اول از بارکد یا کد ۶ رقمی به گوشی مقابل وصل شو."
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(c.primary)
                            .clickable { onConnect() }
                            .padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.QrCodeScanner, null, tint = c.onPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("اتصال به دستگاه", style = MaterialTheme.typography.labelLarge, color = c.onPrimary)
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
        } else {
            if (connected && selected.versionCode in 1 until ir.ghasedak.app.BuildConfig.VERSION_CODE) {
                GCard(
                    padding = 10.dp,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
                ) {
                    Text(
                        Fmt.fa(
                            "نسخهٔ قاصدک روی این گوشی قدیمی‌تر است؛ از تب «بروزرسانی» برایش بروزرسانی بفرست."
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.warn
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            if (entries.isEmpty()) {
                Box(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    EmptyState(
                        icon = Icons.Rounded.Folder,
                        title = "هنوز پیامی نیست",
                        subtitle = "اولین پیام یا فایل را بفرست؛ هر دو طرف آن را همین‌جا می‌بینند."
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp),
                    contentPadding = PaddingValues(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(entries, key = { it.key }) { entry ->
                        val mine = entry.message?.fromMe
                            ?: (entry.file?.direction == Direction.OUT)
                        Box(
                            Modifier.fillMaxWidth(),
                            contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart
                        ) {
                            if (entry.message != null) {
                                TextBubble(
                                    message = entry.message,
                                    mine = entry.message.fromMe,
                                    onLongClick = {
                                        if (entry.message.fromMe) deleteTarget = entry.message
                                    }
                                )
                            } else if (entry.file != null) {
                                FileBubble(entry.file, entry.file.direction == Direction.OUT)
                            }
                        }
                    }
                }
            }

            // File requests from this peer: accept with one tap.
            val pending = fileRequests.filter { it.peerId == selectedId }
            if (pending.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    pending.take(2).forEach { req ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.primarySoft)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Download, null, tint = c.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "درخواست فایل: ${req.text}",
                                style = MaterialTheme.typography.bodySmall,
                                color = c.text,
                                modifier = Modifier.weight(1f),
                                maxLines = 2
                            )
                            Text(
                                "انتخاب فایل",
                                style = MaterialTheme.typography.labelLarge,
                                color = c.primary,
                                modifier = Modifier
                                    .clickable {
                                        pendingRequestId = req.id
                                        pickFiles.launch(arrayOf("*/*"))
                                    }
                                    .padding(6.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            // Composer
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(c.surface)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { pickImages.launch(arrayOf("image/*")) }) {
                    Icon(Icons.Rounded.Image, "ارسال عکس", tint = c.accent, modifier = Modifier.size(22.dp))
                }
                IconButton(onClick = { pickFiles.launch(arrayOf("*/*")) }) {
                    Icon(Icons.Rounded.Folder, "ارسال فایل", tint = c.primary, modifier = Modifier.size(22.dp))
                }
                IconButton(onClick = {
                    requestText = ""
                    requestDialog = true
                }) {
                    Icon(Icons.Rounded.Download, "درخواست فایل", tint = c.muted, modifier = Modifier.size(22.dp))
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("پیام بنویس…") },
                    shape = RoundedCornerShape(20.dp),
                    singleLine = false,
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = {
                        val target = selected ?: return@IconButton
                        val message = text.trim()
                        if (message.isNotEmpty()) {
                            core.sendChat(target, message)
                            text = ""
                        }
                    },
                    enabled = text.isNotBlank()
                ) {
                    Icon(
                        Icons.Rounded.Send,
                        "ارسال",
                        tint = if (text.isNotBlank()) c.primary else c.muted,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }

    if (requestDialog) {
        val target = selected
        AlertDialog(
            onDismissRequest = { requestDialog = false },
            title = { Text("درخواست فایل") },
            text = {
                Column {
                    Text(
                        "چه فایلی می‌خواهی «${target?.name ?: "دستگاه مقابل"}» برایت بفرستد؟",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = requestText,
                        onValueChange = { requestText = it },
                        singleLine = true,
                        placeholder = { Text("مثلاً عکس‌های سفر یا فایل PDF") },
                        shape = RoundedCornerShape(14.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (target != null && requestText.isNotBlank()) {
                        core.sendFileRequest(target, requestText)
                    }
                    requestDialog = false
                }) { Text("ارسال درخواست") }
            },
            dismissButton = {
                TextButton(onClick = { requestDialog = false }) { Text("لغو") }
            }
        )
    }

    val pendingDelete = deleteTarget
    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("حذف پیام") },
            text = { Text("این پیام از گفت‌وگوی این گوشی حذف شود؟") },
            confirmButton = {
                Text(
                    "حذف",
                    color = LocalG.current.error,
                    modifier = Modifier
                        .clickable {
                            core.deleteChat(pendingDelete.id)
                            deleteTarget = null
                        }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
            },
            dismissButton = {
                Text(
                    "انصراف",
                    color = LocalG.current.muted,
                    modifier = Modifier
                        .clickable { deleteTarget = null }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        )
    }
}

/** Human label for the link method stored in Core. */
fun linkMethodLabel(method: String): String = when (method) {
    "qr" -> "بارکد (QR)"
    "code" -> "کد ۶ رقمی"
    "p2p" -> "وای‌فای دایرکت"
    "hotspot" -> "هات‌اسپات موقت"
    "wifi" -> "وای‌فای مشترک"
    else -> if (method.isBlank()) "وای‌فای" else method
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TextBubble(message: ChatMessage, mine: Boolean, onLongClick: () -> Unit = {}) {
    val c = LocalG.current
    Column(
        Modifier
            .widthIn(max = 280.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (mine) c.primarySoft else c.surface)
            .combinedClickable(onClick = {}, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Text(
            message.text,
            style = MaterialTheme.typography.bodyMedium,
            color = c.text
        )
        Spacer(Modifier.height(2.dp))
        val status = when {
            !mine -> ""
            message.failed -> "ارسال نشد · "
            message.read -> "خوانده شد · "
            else -> "ارسال شد · "
        }
        Text(
            (if (mine) "شما · " else "") +
                status +
                clock(message.at),
            style = MaterialTheme.typography.labelSmall,
            color = when {
                message.failed -> c.error
                mine && message.read -> c.primary
                else -> c.muted
            }
        )
    }
}

@Composable
private fun FileBubble(item: TransferItem, mine: Boolean) {
    val c = LocalG.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val canOpen = item.direction == Direction.IN &&
        item.status == TransferStatus.DONE && item.localPath != null
    Column(
        Modifier
            .widthIn(max = 290.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (mine) c.primarySoft else c.surface)
            .let { m ->
                if (canOpen) m.clickable { openFile(context, item.localPath, item.mime) } else m
            }
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FileBadge(item.mime, item.fileName, size = 38.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    item.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = c.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val status = when (item.status) {
                    TransferStatus.DONE -> "انجام شد"
                    TransferStatus.FAILED -> "ناموفق"
                    TransferStatus.DECLINED -> "رد شد"
                    TransferStatus.ACTIVE -> Fmt.percent(item.bytesDone, item.size)
                    TransferStatus.WAITING_PEER -> "در انتظار دستگاه"
                    TransferStatus.PAUSED -> "متوقف"
                    TransferStatus.QUEUED -> "در صف"
                }
                Text(
                    Fmt.size(item.size) + " · " + status + " · " + clock(item.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.status == TransferStatus.FAILED) c.error else c.muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (!item.isFinished) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { item.progress },
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
                color = c.primary,
                trackColor = c.stroke
            )
        }
        if (canOpen) {
            Spacer(Modifier.height(4.dp))
            Text("برای باز کردن بزن", style = MaterialTheme.typography.labelSmall, color = c.primary)
        }
    }
}

private fun clock(at: Long): String {
    if (at <= 0) return ""
    return runCatching {
        Fmt.fa(SimpleDateFormat("HH:mm", Locale.US).format(Date(at)))
    }.getOrDefault("")
}
