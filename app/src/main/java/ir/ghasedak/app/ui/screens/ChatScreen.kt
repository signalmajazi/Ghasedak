package ir.ghasedak.app.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.EmojiEmotions
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.ChatMessage
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.Group
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.TransferItem
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.FileBadge
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SoftPill
import ir.ghasedak.app.ui.theme.LocalG
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One row of the chat: a text message, a transferred file or a day divider. */
private data class ChatEntry(
    val key: String,
    val at: Long,
    val message: ChatMessage? = null,
    val file: TransferItem? = null,
    val day: String = ""
)

/** A conversation shown in the horizontal picker (a device or a group). */
private data class Conversation(
    val key: String,
    val title: String,
    val online: Boolean,
    val subtitle: String,
    val unread: Int,
    val preview: String,
    val isGroup: Boolean,
    val lastAt: Long
)

private fun onlineLabel(connected: Boolean, method: String): String = when {
    connected && method.isNotBlank() -> "متصل با " + linkMethodLabel(method)
    connected -> "متصل"
    else -> "آفلاین"
}

private fun dayFormat(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd", Locale.US)

private fun dayLabel(at: Long): String {
    if (at <= 0L) return ""
    return runCatching {
        val now = Calendar.getInstance()
        val today = dayFormat().format(now.time)
        now.add(Calendar.DAY_OF_YEAR, -1)
        val yesterday = dayFormat().format(now.time)
        val key = dayFormat().format(Date(at))
        when (key) {
            today -> "امروز"
            yesterday -> "دیروز"
            else -> Fmt.fa(SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(at)))
        }
    }.getOrDefault("")
}

private fun lastSeenLabel(lastSeen: Long): String {
    if (lastSeen <= 0L) return ""
    val diff = System.currentTimeMillis() - lastSeen
    return when {
        diff < 60_000L -> "همین حالا"
        diff < 3_600_000L -> Fmt.fa("${diff / 60_000L} دقیقه پیش")
        diff < 86_400_000L -> Fmt.fa("${diff / 3_600_000L} ساعت پیش")
        else -> Fmt.fa(SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(lastSeen)))
    }
}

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
    val state by core.state.collectAsStateWithLifecycle()
    val unread by core.unreadChatCounts.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current

    val groups = state.groups

    fun isOnline(id: String): Boolean = sessions.containsKey(id) || linked.containsKey(id)

    var selectedId by remember {
        mutableStateOf(presetPeerId.ifBlank { core.unreadChatPeer.value })
    }
    LaunchedEffect(presetPeerId) {
        if (presetPeerId.isNotBlank()) selectedId = presetPeerId
    }

    val conversations: List<Conversation> = remember(
        peers, groups, chat, unread, sessions, linked, state.knownPeers, transfers
    ) {
        val out = mutableListOf<Conversation>()
        // Devices: everyone online plus everyone we have ever chatted with.
        val devices = LinkedHashMap<String, String>()
        peers.values.forEach { devices[it.id] = it.name }
        chat.forEach { m ->
            if (!m.peerId.startsWith("g:") && !devices.containsKey(m.peerId)) {
                val known = state.knownPeers.firstOrNull { it.id == m.peerId }
                devices[m.peerId] = known?.name ?: m.peerName.ifBlank { "دستگاه" }
            }
        }
        devices.forEach { (id, name) ->
            val last = chat.lastOrNull { it.peerId == id }
            val lastAt = last?.at
                ?: transfers.lastOrNull { it.peerId == id && it.kind != "update" && it.groupId.isNullOrBlank() }?.createdAt
                ?: 0L
            val preview = last?.let { (if (it.fromMe) "شما: " else "") + it.text } ?: ""
            out.add(
                Conversation(
                    key = id,
                    title = name,
                    online = isOnline(id),
                    subtitle = if (isOnline(id)) "متصل" else lastSeenLabel(peers[id]?.lastSeen ?: 0L),
                    unread = unread[id] ?: 0,
                    preview = preview,
                    isGroup = false,
                    lastAt = lastAt
                )
            )
        }
        // Groups are always listed so a group conversation can be opened even
        // before the first message.
        groups.forEach { g ->
            val key = core.groupKey(g.id)
            val last = chat.lastOrNull { it.peerId == key }
            val onlineCount = g.memberIds.count { it != core.deviceId && isOnline(it) }
            val preview = last?.let { m ->
                val who = if (m.fromMe) "شما" else m.senderName.ifBlank { m.peerName }
                "$who: ${m.text}"
            } ?: ""
            out.add(
                Conversation(
                    key = key,
                    title = g.name,
                    online = onlineCount > 0,
                    subtitle = Fmt.fa("${g.memberIds.size} عضو · $onlineCount آنلاین"),
                    unread = unread[key] ?: 0,
                    preview = preview,
                    isGroup = true,
                    lastAt = last?.at ?: 0L
                )
            )
        }
        out.sortWith(
            compareByDescending<Conversation> { it.unread > 0 }
                .thenByDescending { it.online }
                .thenByDescending { it.lastAt }
                .thenBy { it.title }
        )
        out
    }

    // Opening a conversation clears its unread badge; leaving the screen stops
    // counting it as visible.
    DisposableEffect(selectedId) {
        core.setChatVisible(selectedId)
        onDispose { core.setChatVisible("") }
    }
    LaunchedEffect(conversations.map { it.key }) {
        if (selectedId.isBlank() && conversations.isNotEmpty()) {
            selectedId = conversations.first().key
        }
    }

    val selectedGroup: Group? = groups.firstOrNull { core.groupKey(it.id) == selectedId }
    val selectedPeer: PeerDevice? = if (selectedGroup == null) {
        peers[selectedId] ?: if (selectedId.isNotBlank()) {
            runCatching { core.resolvePeer(selectedId) }.getOrNull()
        } else null
    } else null

    val connected = if (selectedGroup != null) {
        selectedGroup.memberIds.any { it != core.deviceId && isOnline(it) }
    } else {
        selectedPeer != null && isOnline(selectedPeer.id)
    }
    val method = methods[selectedPeer?.id.orEmpty()].orEmpty()
    val groupOnline = selectedGroup?.memberIds?.count { it != core.deviceId && isOnline(it) } ?: 0

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }

    val entries: List<ChatEntry> = remember(chat, transfers, selectedId, selectedGroup?.id, query) {
        if (selectedId.isBlank()) {
            emptyList()
        } else {
            val msgs = chat.filter { it.peerId == selectedId }
                .map { ChatEntry("m-" + it.id, it.at, message = it) }
            val files = if (selectedGroup != null) {
                transfers
                    .filter { it.groupId == selectedGroup.id && it.kind != "update" }
                    .map { ChatEntry("f-" + it.id, it.createdAt, file = it) }
            } else {
                transfers
                    .filter { it.peerId == selectedId && it.kind != "update" && it.groupId.isNullOrBlank() }
                    .map { ChatEntry("f-" + it.id, it.createdAt, file = it) }
            }
            val all = (msgs + files).sortedBy { it.at }
            val q = query.trim()
            val filtered = if (q.isEmpty()) all else all.filter { e ->
                val body = e.message?.text ?: e.file?.fileName ?: ""
                body.contains(q, ignoreCase = true) ||
                    (e.message?.senderName?.contains(q, ignoreCase = true) == true)
            }
            val withDays = mutableListOf<ChatEntry>()
            var lastDay = ""
            filtered.forEach { e ->
                val dk = if (e.at > 0L) dayFormat().format(Date(e.at)) else ""
                if (dk.isNotEmpty() && dk != lastDay) {
                    withDays.add(ChatEntry("d-" + dk + "-" + withDays.size, e.at, day = dayLabel(e.at)))
                    lastDay = dk
                }
                withDays.add(e)
            }
            withDays
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(entries.size, selectedId) {
        if (entries.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(entries.size - 1) }
        }
    }

    var text by remember { mutableStateOf("") }
    var replyTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var actionTarget by remember { mutableStateOf<ChatMessage?>(null) }
    var clearOpen by remember { mutableStateOf(false) }
    var emojiBar by remember { mutableStateOf(false) }
    val fileRequests by core.fileRequests.collectAsStateWithLifecycle()
    var requestDialog by remember { mutableStateOf(false) }
    var requestText by remember { mutableStateOf("") }
    var pendingRequestId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedId) {
        replyTarget = null
        text = ""
        query = ""
        searching = false
    }

    // Opening a conversation (or a new message arriving while it is open)
    // sends a read receipt so the other side sees «خوانده شد».
    val lastIncomingId = chat.lastOrNull { it.peerId == selectedId && !it.fromMe }?.id
    LaunchedEffect(selectedId, lastIncomingId, connected) {
        if (!connected || selectedId.isBlank()) return@LaunchedEffect
        if (selectedGroup != null) {
            core.notifyGroupChatRead(selectedGroup)
        } else {
            core.notifyChatRead(selectedPeer)
        }
    }

    fun sendPickedFiles(files: List<ir.ghasedak.app.data.OutgoingFile>) {
        if (files.isEmpty()) return
        if (selectedGroup != null) {
            core.sendGroupFiles(selectedGroup, files)
        } else {
            val target = selectedPeer ?: return
            core.sendOutgoing(files, listOf(target))
            pendingRequestId?.let { core.dismissFileRequest(it) }
            pendingRequestId = null
        }
    }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        runCatching {
            uris.forEach {
                core.context.contentResolver.takePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        sendPickedFiles(uris.mapNotNull { core.describe(it) })
    }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        runCatching {
            uris.forEach {
                core.context.contentResolver.takePersistableUriPermission(
                    it, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        sendPickedFiles(uris.mapNotNull { core.describe(it) })
    }

    fun sendCurrent() {
        val message = text.trim()
        if (message.isEmpty()) return
        val reply = replyTarget
        val replyId = reply?.id.orEmpty()
        val replyPreview = reply?.text?.take(80).orEmpty()
        if (selectedGroup != null) {
            core.sendGroupChat(selectedGroup, message, replyId, replyPreview)
        } else {
            val target = selectedPeer ?: return
            core.sendChat(target, message, replyId, replyPreview)
        }
        text = ""
        replyTarget = null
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
                when {
                    selectedGroup != null -> Text(
                        selectedGroup.name + " · " + Fmt.fa("${selectedGroup.memberIds.size} عضو") +
                            " · " + Fmt.fa("$groupOnline آنلاین"),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (connected) c.success else c.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    selectedPeer != null -> {
                        val offlineSeen = lastSeenLabel(selectedPeer.lastSeen)
                        val line = Fmt.ltr(selectedPeer.name) + " · " + onlineLabel(connected, method) +
                            if (!connected && offlineSeen.isNotBlank()) " · آخرین بازدید: $offlineSeen" else ""
                        Text(
                            line,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (connected) c.success else c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    else -> Text(
                        "متن، عکس و فایل را مستقیم در چت بفرست",
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted
                    )
                }
            }
            if (selectedId.isNotBlank() && entries.any { it.message != null || it.file != null }) {
                IconButton(onClick = {
                    searching = !searching
                    if (!searching) query = ""
                }) {
                    Icon(
                        if (searching) Icons.Rounded.Close else Icons.Rounded.Search,
                        "جستجو",
                        tint = if (searching) c.primary else c.muted,
                        modifier = Modifier.size(21.dp)
                    )
                }
                IconButton(onClick = { clearOpen = true }) {
                    Icon(Icons.Rounded.DeleteSweep, "پاک کردن گفت‌وگو", tint = c.muted, modifier = Modifier.size(21.dp))
                }
            }
            if (selectedPeer != null && connected) {
                SoftPill(text = linkMethodLabel(method), color = c.success)
            } else if (selectedGroup != null && connected) {
                SoftPill(text = "گروه", color = c.accent)
            }
        }

        if (searching) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("جستجو در پیام‌ها…") },
                singleLine = true,
                leadingIcon = { Icon(Icons.Rounded.Search, null, tint = c.muted, modifier = Modifier.size(18.dp)) },
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 4.dp)
            )
        }

        if (conversations.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                conversations.forEach { conv ->
                    val active = conv.key == selectedId
                    Column(
                        Modifier
                            .widthIn(min = 96.dp, max = 190.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (active) c.primarySoft else c.surfaceAlt)
                            .clickable {
                                selectedId = conv.key
                                text = ""
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (conv.isGroup) {
                                Icon(
                                    Icons.Rounded.Groups, null, tint = if (active) c.primary else c.accent,
                                    modifier = Modifier.size(15.dp)
                                )
                            } else {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (conv.online) c.success else c.muted)
                                )
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(
                                Fmt.ltr(conv.title),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (active) c.primary else c.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (conv.unread > 0) {
                                Spacer(Modifier.width(5.dp))
                                Box(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(c.error)
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        Fmt.fa(if (conv.unread > 99) "99+" else conv.unread.toString()),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = c.onPrimary
                                    )
                                }
                            }
                        }
                        if (conv.preview.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                conv.preview,
                                style = MaterialTheme.typography.labelSmall,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (selectedId.isBlank()) {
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
            if (selectedPeer != null && connected &&
                selectedPeer.versionCode in 1 until ir.ghasedak.app.BuildConfig.VERSION_CODE
            ) {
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
                        icon = if (selectedGroup != null) Icons.Rounded.Groups else Icons.Rounded.Folder,
                        title = if (query.isNotBlank()) "نتیجه‌ای پیدا نشد" else "هنوز پیامی نیست",
                        subtitle = if (query.isNotBlank()) {
                            "عبارت دیگری را جستجو کن."
                        } else if (selectedGroup != null) {
                            "اولین پیام گروه را بفرست؛ همهٔ عضوها آن را می‌بینند و می‌توانند جواب بدهند."
                        } else {
                            "اولین پیام یا فایل را بفرست؛ هر دو طرف آن را همین‌جا می‌بینند."
                        }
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
                        if (entry.day.isNotBlank()) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Box(
                                    Modifier
                                        .clip(CircleShape)
                                        .background(c.surfaceAlt)
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        entry.day,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = c.muted
                                    )
                                }
                            }
                        } else {
                            val mine = entry.message?.fromMe
                                ?: (entry.file?.direction == Direction.OUT)
                            Box(
                                Modifier.fillMaxWidth(),
                                contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart
                            ) {
                                val message = entry.message
                                if (message != null) {
                                    TextBubble(
                                        message = message,
                                        mine = message.fromMe,
                                        showSender = selectedGroup != null,
                                        onLongClick = { actionTarget = message }
                                    )
                                } else if (entry.file != null) {
                                    FileBubble(entry.file, entry.file.direction == Direction.OUT)
                                }
                            }
                        }
                    }
                }
            }

            // File requests from this peer: accept with one tap (direct chats).
            if (selectedPeer != null) {
                val pending = fileRequests.filter { it.peerId == selectedPeer.id }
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
            }

            // Quoted message being answered
            val reply = replyTarget
            if (reply != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.surfaceAlt)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .width(3.dp)
                            .height(30.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(c.primary)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (reply.fromMe) "پاسخ به پیام شما" else "پاسخ به " + (reply.senderName.ifBlank { reply.peerName.ifBlank { "پیام" } }),
                            style = MaterialTheme.typography.labelSmall,
                            color = c.primary
                        )
                        Text(
                            reply.text,
                            style = MaterialTheme.typography.labelSmall,
                            color = c.muted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = { replyTarget = null }) {
                        Icon(Icons.Rounded.Close, "لغو پاسخ", tint = c.muted, modifier = Modifier.size(18.dp))
                    }
                }
            }

            if (emojiBar) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("😀", "😂", "❤️", "👍", "🙏", "🔥", "🎉", "😍", "😢", "👌", "🤝", "✨").forEach { emoji ->
                        Text(
                            emoji,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier
                                .clip(CircleShape)
                                .clickable { text = text + emoji }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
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
                if (selectedPeer != null) {
                    IconButton(onClick = {
                        requestText = ""
                        requestDialog = true
                    }) {
                        Icon(Icons.Rounded.Download, "درخواست فایل", tint = c.muted, modifier = Modifier.size(22.dp))
                    }
                }
                IconButton(onClick = { emojiBar = !emojiBar }) {
                    Icon(
                        Icons.Rounded.EmojiEmotions,
                        "ایموجی",
                        tint = if (emojiBar) c.primary else c.muted,
                        modifier = Modifier.size(22.dp)
                    )
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = {
                        Text(if (selectedGroup != null) "پیام به گروه…" else "پیام بنویس…")
                    },
                    shape = RoundedCornerShape(20.dp),
                    singleLine = false,
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(6.dp))
                IconButton(
                    onClick = { sendCurrent() },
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
        val target = selectedPeer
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

    val action = actionTarget
    if (action != null) {
        AlertDialog(
            onDismissRequest = { actionTarget = null },
            title = { Text("پیام") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    // Quick reactions: one tap sends the emoji as a reply.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf("❤️", "👍", "😂", "😮", "🙏", "🔥").forEach { emoji ->
                            Text(
                                emoji,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        actionTarget = null
                                        val preview = action.text.take(80)
                                        if (selectedGroup != null) {
                                            core.sendGroupChat(selectedGroup, emoji, action.id, preview)
                                        } else {
                                            selectedPeer?.let {
                                                core.sendChat(it, emoji, action.id, preview)
                                            }
                                        }
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                        }
                    }
                    if (action.failed && action.fromMe) {
                        TextButton(onClick = {
                            actionTarget = null
                            if (selectedGroup != null) core.resendChat(action)
                            else selectedPeer?.let { core.resendChatTo(action, it) } ?: core.resendChat(action)
                        }) { Text("ارسال مجدد", color = c.primary) }
                    }
                    TextButton(onClick = {
                        replyTarget = action
                        actionTarget = null
                    }) { Text("پاسخ", color = c.text) }
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(action.text))
                        actionTarget = null
                    }) { Text("کپی متن", color = c.text) }
                    TextButton(onClick = {
                        core.deleteChat(action.id)
                        actionTarget = null
                    }) { Text("حذف", color = c.error) }
                    if (action.text.isNotBlank()) {
                        Text(
                            action.text,
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { actionTarget = null }) { Text("بستن") }
            }
        )
    }

    if (clearOpen) {
        AlertDialog(
            onDismissRequest = { clearOpen = false },
            title = { Text("پاک کردن گفت‌وگو") },
            text = {
                Text(
                    if (selectedGroup != null) "همهٔ پیام‌های این گروه از این گوشی حذف شود؟"
                    else "همهٔ پیام‌های این گفت‌وگو از این گوشی حذف شود؟"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    core.clearChat(selectedId)
                    clearOpen = false
                }) { Text("پاک کن", color = c.error) }
            },
            dismissButton = {
                TextButton(onClick = { clearOpen = false }) { Text("انصراف") }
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
private fun TextBubble(
    message: ChatMessage,
    mine: Boolean,
    showSender: Boolean = false,
    onLongClick: () -> Unit = {}
) {
    val c = LocalG.current
    Column(
        Modifier
            .widthIn(max = 280.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (mine) c.primarySoft else c.surface)
            .combinedClickable(onClick = {}, onLongClick = onLongClick)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        if (!mine && showSender) {
            val who = message.senderName.ifBlank { message.peerName }
            if (who.isNotBlank()) {
                Text(
                    Fmt.ltr(who),
                    style = MaterialTheme.typography.labelMedium,
                    color = c.accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
            }
        }
        if (message.replyText.isNotBlank()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.surfaceAlt)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .width(3.dp)
                        .height(22.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(c.primary)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    message.replyText,
                    style = MaterialTheme.typography.labelSmall,
                    color = c.muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            message.text,
            style = MaterialTheme.typography.bodyMedium,
            color = c.text
        )
        Spacer(Modifier.height(2.dp))
        val status = when {
            !mine -> ""
            message.sending -> "در حال ارسال… · "
            message.failed -> "ارسال نشد · "
            message.read -> "خوانده شد ✓✓ · "
            else -> "ارسال شد ✓ · "
        }
        Text(
            (if (mine) "شما · " else "") +
                status +
                clock(message.at),
            style = MaterialTheme.typography.labelSmall,
            color = when {
                message.failed -> c.error
                mine && message.sending -> c.muted
                mine && message.read -> c.primary
                else -> c.muted
            }
        )
        if (mine && message.failed) {
            Text(
                "برای ارسال مجدد روی پیام نگه دار",
                style = MaterialTheme.typography.labelSmall,
                color = c.error
            )
        }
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
        if (item.groupName != null && item.groupName.isNotBlank()) {
            Text(
                "گروه " + item.groupName,
                style = MaterialTheme.typography.labelSmall,
                color = c.accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
        }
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
