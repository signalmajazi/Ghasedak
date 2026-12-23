package ir.ghasedak.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.core.Qr
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Group
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.ui.components.BigActionButton
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SectionHeader
import ir.ghasedak.app.ui.theme.LocalG

@Composable
fun GroupsScreen(
    core: Core,
    onSendToGroup: (Group) -> Unit,
    onChatGroup: (Group) -> Unit = {}
) {
    val c = LocalG.current
    val state by core.state.collectAsStateWithLifecycle()
    val peers by core.peers.collectAsStateWithLifecycle()
    var createDialog by remember { mutableStateOf(false) }
    var openGroupId by remember { mutableStateOf<String?>(null) }
    val groups = state.groups
    val openGroup = groups.firstOrNull { it.id == openGroupId }

    if (openGroup != null) {
        GroupDetail(
            core = core,
            group = openGroup,
            peers = peers.values.toList(),
            onBack = { openGroupId = null },
            onSend = { onSendToGroup(openGroup) },
            onChat = { onChatGroup(openGroup) }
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
            Text("گروه‌ها", style = MaterialTheme.typography.headlineMedium, color = c.text)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { createDialog = true }) {
                Icon(Icons.Rounded.Add, "گروه جدید", tint = c.primary)
            }
        }

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 16.dp)
        ) {
            item {
                GCard(padding = 14.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.primarySoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Rounded.Groups, null, tint = c.primary, modifier = Modifier.size(20.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "با گروه، یک فایل را با یک دکمه برای همه می‌فرستی. هر عضو وضعیت خودش را دارد.",
                        style = MaterialTheme.typography.bodySmall,
                        color = c.muted
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        if (groups.isEmpty()) {
            item {
                EmptyState(
                    icon = Icons.Rounded.Groups,
                    title = "هنوز گروهی نیست",
                    subtitle = "یک گروه بساز و اعضای نزدیک را اضافه کن."
                )
            }
        } else {
            items(groups, key = { it.id }) { group ->
                val online = group.memberIds.count { peers.containsKey(it) }
                GCard(padding = 14.dp, onClick = { openGroupId = group.id }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).background(c.accent.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Groups, null, tint = c.accent, modifier = Modifier.size(22.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(group.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                            Text(
                                Fmt.fa("${group.memberIds.size} عضو · $online آنلاین"),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.muted
                            )
                        }
                        Icon(Icons.Rounded.Send, null, tint = c.muted, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
        }
        }
    }

    if (createDialog) {
        CreateGroupDialog(
            peers = peers.values.toList(),
            onDismiss = { createDialog = false },
            onCreate = { name, members ->
                val group = core.createGroup(name, members)
                createDialog = false
                openGroupId = group.id
            }
        )
    }
}

@Composable
private fun GroupDetail(
    core: Core,
    group: Group,
    peers: List<PeerDevice>,
    onBack: () -> Unit,
    onSend: () -> Unit,
    onChat: () -> Unit = {}
) {
    val c = LocalG.current
    var addDialog by remember { mutableStateOf(false) }
    var inviteDialog by remember { mutableStateOf(false) }
    val members = group.memberIds.mapNotNull { id -> peers.firstOrNull { it.id == id } }
    val unknown = group.memberIds.size - members.size

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.Rounded.ArrowBack, "بازگشت", tint = c.text)
            }
            Text(
                group.name,
                style = MaterialTheme.typography.headlineSmall,
                color = c.text,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { inviteDialog = true }) {
                Icon(Icons.Rounded.QrCode2, "دعوت با بارکد", tint = c.primary)
            }
            IconButton(onClick = { core.deleteGroup(group.id); onBack() }) {
                Icon(Icons.Rounded.Delete, "حذف گروه", tint = c.error)
            }
        }

        LazyColumn(
            Modifier.weight(1f).padding(horizontal = 18.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            item {
                // Every member can write to the whole group; replies arrive
                // from all phones that joined (not just the owner).
                GCard(padding = 12.dp, onClick = onChat) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(c.primarySoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.Chat, null, tint = c.primary, modifier = Modifier.size(19.dp))
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "گفت‌وگوی گروهی",
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text
                            )
                            Text(
                                "هر عضو می‌تواند پیام بفرستد و بقیه می‌بینند",
                                style = MaterialTheme.typography.labelSmall,
                                color = c.muted
                            )
                        }
                        Icon(Icons.Rounded.Send, null, tint = c.primary, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))
            }
            item {
                SectionHeader(
                    title = "اعضا",
                    icon = Icons.Rounded.Groups,
                    trailing = {
                        Text(
                            "افزودن",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.primary,
                            modifier = Modifier.clickable { addDialog = true }.padding(6.dp)
                        )
                    }
                )
            }
            if (members.isEmpty()) {
                item {
                    EmptyState(
                        icon = Icons.Rounded.PersonAdd,
                        title = "عضوی آنلاین نیست",
                        subtitle = "اعضا وقتی نزدیک باشند اینجا دیده می‌شوند."
                    )
                }
            } else {
                items(members, key = { it.id }) { peer ->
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
                                Text(Fmt.ltr(peer.ip), style = MaterialTheme.typography.labelSmall, color = c.muted)
                            }
                            IconButton(onClick = { core.removeMember(group.id, peer.id) }) {
                                Icon(Icons.Rounded.Delete, "حذف", tint = c.muted, modifier = Modifier.size(17.dp))
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (unknown > 0) {
                item {
                    Text(
                        Fmt.fa("$unknown عضو دیگر (الان آنلاین نیست)"),
                        style = MaterialTheme.typography.labelSmall,
                        color = c.muted,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }

        Box(Modifier.padding(18.dp)) {
            BigActionButton(
                text = "ارسال فایل به گروه",
                icon = Icons.Rounded.Send,
                onClick = onSend
            )
        }
    }

    if (inviteDialog) {
        val text = remember(group.id, group.name, group.memberIds.size) {
            runCatching { core.groupInviteText(group) }.getOrDefault("")
        }
        val bitmap = remember(text) {
            if (text.isBlank()) null else runCatching { Qr.encode(text, 640) }.getOrNull()
        }
        AlertDialog(
            onDismissRequest = { inviteDialog = false },
            title = { Text("دعوت به گروه") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = "بارکد دعوت گروه",
                            modifier = Modifier.size(220.dp).clip(RoundedCornerShape(16.dp))
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "دوستت این بارکد را در بخش «اتصال» اسکن کند تا همین گروه را داشته باشد.",
                            style = MaterialTheme.typography.bodySmall,
                            color = c.muted,
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Text("ساخت بارکد ممکن نشد.", color = c.muted)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inviteDialog = false }) { Text("بستن") }
            }
        )
    }

    if (addDialog) {
        val available = peers.filter { !group.memberIds.contains(it.id) }
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text("افزودن عضو") },
            text = {
                Column {
                    if (available.isEmpty()) {
                        Text("دستگاه نزدیکی برای افزودن نیست.", color = c.muted)
                    } else {
                        available.forEach { peer ->
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        core.addMember(group.id, peer.id)
                                        addDialog = false
                                    }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.PersonAdd, null, tint = c.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(Fmt.ltr(peer.name), color = c.text)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { addDialog = false }) { Text("بستن") }
            }
        )
    }
}

@Composable
private fun CreateGroupDialog(
    peers: List<PeerDevice>,
    onDismiss: () -> Unit,
    onCreate: (String, List<PeerDevice>) -> Unit
) {
    val c = LocalG.current
    var name by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("گروه جدید") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("نام گروه") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("اعضا", style = MaterialTheme.typography.labelLarge, color = c.muted)
                Spacer(Modifier.height(6.dp))
                if (peers.isEmpty()) {
                    Text("دستگاه نزدیکی نیست.", style = MaterialTheme.typography.bodySmall, color = c.muted)
                } else {
                    peers.take(6).forEach { peer ->
                        val active = selected.contains(peer.id)
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) c.primarySoft else Color.Transparent)
                                .clickable {
                                    if (active) selected.remove(peer.id) else selected.add(peer.id)
                                }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(20.dp).clip(CircleShape)
                                    .background(if (active) c.primary else c.stroke),
                                contentAlignment = Alignment.Center
                            ) {
                                if (active) Icon(
                                    Icons.Rounded.Check, null, tint = Color.White,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(
                                Fmt.ltr(peer.name),
                                style = MaterialTheme.typography.bodyMedium,
                                color = c.text
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    onCreate(name, peers.filter { selected.contains(it.id) })
                }
            ) { Text("ساختن") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("لغو") } }
    )
}
