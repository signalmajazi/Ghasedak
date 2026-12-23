package ir.ghasedak.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.TextSnippet
import androidx.compose.material.icons.rounded.UploadFile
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ir.ghasedak.app.core.Crypto
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Group
import ir.ghasedak.app.data.OutgoingFile
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.SendDraft
import ir.ghasedak.app.ui.components.BigActionButton
import ir.ghasedak.app.ui.components.EmptyState
import ir.ghasedak.app.ui.components.MediaThumb
import ir.ghasedak.app.ui.components.GCard
import ir.ghasedak.app.ui.components.SectionHeader
import ir.ghasedak.app.ui.theme.LocalG
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SendScreen(
    core: Core,
    presetPeerIds: List<String> = emptyList(),
    onSent: () -> Unit,
    onConnect: () -> Unit = {}
) {
    val c = LocalG.current
    val scope = rememberCoroutineScope()

    // Files picked before going to the scan/direct screen come back with us.
    val initialDraft = remember { core.sendDraft.value }
    val selectedFiles = remember {
        mutableStateListOf<OutgoingFile>().also { it.addAll(initialDraft.files) }
    }
    val selectedPeers = remember {
        mutableStateListOf<String>().also { list ->
            list.addAll(initialDraft.peerIds)
            presetPeerIds.forEach { id -> if (id.isNotBlank() && !list.contains(id)) list.add(id) }
        }
    }
    var selectedGroup by remember {
        mutableStateOf(
            initialDraft.groupId?.let { id -> core.state.value.groups.firstOrNull { it.id == id } }
        )
    }
    var textDialog by remember { mutableStateOf(false) }
    var textValue by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }

    val peers by core.peers.collectAsStateWithLifecycle()
    val state by core.state.collectAsStateWithLifecycle()
    val sharedUris by core.sharedUris.collectAsStateWithLifecycle()
    val sharedText by core.sharedText.collectAsStateWithLifecycle()
    val groups = state.groups

    // Files handed over from another app's Share menu.
    LaunchedEffect(sharedUris) {
        if (sharedUris.isEmpty()) return@LaunchedEffect
        val incoming = sharedUris
        val added = withContext(Dispatchers.IO) {
            incoming.mapNotNull { raw ->
                runCatching {
                    core.context.contentResolver.takePersistableUriPermission(
                        Uri.parse(raw), Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                runCatching { core.describe(Uri.parse(raw)) }.getOrNull()
            }
        }
        added.forEach { file ->
            if (selectedFiles.none { it.uri == file.uri }) selectedFiles.add(file)
        }
        core.consumeSharedUris()
    }

    LaunchedEffect(sharedText) {
        if (sharedText.isBlank()) return@LaunchedEffect
        textValue = sharedText
        textDialog = true
        core.consumeSharedText()
    }

    androidx.compose.runtime.LaunchedEffect(presetPeerIds) {
        presetPeerIds.forEach { id ->
            if (id.isNotBlank() && !selectedPeers.contains(id)) selectedPeers.add(id)
        }
    }

    androidx.compose.runtime.LaunchedEffect(
        selectedFiles.toList(),
        selectedPeers.toList(),
        selectedGroup?.id
    ) {
        core.saveSendDraft(
            SendDraft(
                files = selectedFiles.toList(),
                peerIds = selectedPeers.toList(),
                groupId = selectedGroup?.id
            )
        )
    }

    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { uri ->
            runCatching {
                core.context.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            core.describe(uri)?.let { file ->
                if (selectedFiles.none { it.uri == file.uri }) selectedFiles.add(file)
            }
        }
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching {
            core.context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        scanning = true
        scope.launch {
            val root = DocumentFile.fromTreeUri(core.context, uri)
            if (root != null) {
                val files = collectTree(core, root)
                files.forEach { f -> if (selectedFiles.none { it.uri == f.uri }) selectedFiles.add(f) }
            }
            scanning = false
        }
    }

    // Members who are offline right now are still queued; the engine sends as
    // soon as they show up on the network.
    val targets: List<PeerDevice> = selectedPeers.mapNotNull { core.resolvePeer(it) }
    val totalSize = selectedFiles.sumOf { it.size }

    Column(Modifier.fillMaxSize()) {
        // Fixed header: stays in place while the list scrolls.
        Text(
            "ارسال",
            style = MaterialTheme.typography.headlineMedium,
            color = c.text,
            modifier = Modifier.padding(horizontal = 18.dp).padding(vertical = 6.dp)
        )

        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 4.dp, bottom = 16.dp)
        ) {
            item {
                GCard {
                    SectionHeader(title = "چی می‌فرستی؟", icon = Icons.Rounded.UploadFile)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickerTile(
                        title = "عکس",
                        icon = Icons.Rounded.Image,
                        modifier = Modifier.weight(1f)
                    ) { pickFiles.launch(arrayOf("image/*")) }
                    PickerTile(
                        title = "فیلم",
                        icon = Icons.Rounded.Movie,
                        modifier = Modifier.weight(1f)
                    ) { pickFiles.launch(arrayOf("video/*")) }
                    PickerTile(
                        title = "آهنگ",
                        icon = Icons.Rounded.MusicNote,
                        modifier = Modifier.weight(1f)
                    ) { pickFiles.launch(arrayOf("audio/*")) }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickerTile(
                        title = "APK",
                        icon = Icons.Rounded.Android,
                        modifier = Modifier.weight(1f)
                    ) {
                        pickFiles.launch(
                            arrayOf(
                                "application/vnd.android.package-archive",
                                "application/octet-stream"
                            )
                        )
                    }
                    PickerTile(
                        title = "فایل",
                        icon = Icons.Rounded.Add,
                        modifier = Modifier.weight(1f)
                    ) { pickFiles.launch(arrayOf("*/*")) }
                    PickerTile(
                        title = "پوشه",
                        icon = Icons.Rounded.CreateNewFolder,
                        modifier = Modifier.weight(1f)
                    ) { pickFolder.launch(null) }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PickerTile(
                        title = "ارسال متن یا لینک",
                        icon = Icons.Rounded.TextSnippet,
                        modifier = Modifier.weight(1f)
                    ) { textDialog = true }
                }
                if (scanning) {
                    Spacer(Modifier.height(10.dp))
                    Text("در حال خواندن پوشه…", style = MaterialTheme.typography.bodySmall, color = c.muted)
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (selectedFiles.isNotEmpty()) {
            item {
                SectionHeader(
                    title = "انتخاب‌شده‌ها",
                    icon = Icons.Rounded.Folder,
                    trailing = {
                        Text(
                            Fmt.fa("${selectedFiles.size} فایل · ${Fmt.size(totalSize)}"),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.muted
                        )
                    }
                )
            }
            // Snapshot the list before handing it to LazyColumn: the key
            // lambda must never index into the mutable state list, because the
            // list is cleared right after "send" and that used to crash with
            // IndexOutOfBoundsException while the screen was animating out.
            val filesNow = selectedFiles.toList()
            items(filesNow, key = { it.fileId }) { file ->
                GCard(padding = 10.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MediaThumb(file.uri, file.mime, file.name, size = 38.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                file.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = c.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                Fmt.size(file.size) + (file.relativePath?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = c.muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(onClick = { selectedFiles.removeAll { it.fileId == file.fileId } }) {
                            Icon(Icons.Rounded.Close, "حذف", tint = c.muted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            item { Spacer(Modifier.height(6.dp)) }
        }

        item {
            GCard {
                SectionHeader(title = "به کی؟", icon = Icons.Rounded.Groups)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.surfaceAlt)
                        .clickable { onConnect() }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.QrCodeScanner, null, tint = c.primary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "اسکن بارکد یا وای‌فای دایرکت",
                            style = MaterialTheme.typography.labelLarge,
                            color = c.text
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (peers.isEmpty() && groups.isEmpty()) {
                    EmptyState(
                        icon = Icons.Rounded.Groups,
                        title = "کسی پیدا نشد",
                        subtitle = "روی هر دو گوشی وای‌فای روشن باشد، یا از دکمهٔ بالا بارکد را اسکن یا وای‌فای دایرکت را وصل کن."
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        groups.forEach { group ->
                            val active = selectedGroup?.id == group.id
                            GroupChip(
                                group = group,
                                active = active,
                                onClick = {
                                    if (active) {
                                        selectedGroup = null
                                        selectedPeers.clear()
                                    } else {
                                        selectedGroup = group
                                        selectedPeers.clear()
                                        selectedPeers.addAll(group.memberIds)
                                    }
                                }
                            )
                        }
                        peers.values.forEach { peer ->
                            PeerChip(
                                peer = peer,
                                active = selectedPeers.contains(peer.id),
                                onClick = {
                                    if (selectedPeers.contains(peer.id)) selectedPeers.remove(peer.id)
                                    else selectedPeers.add(peer.id)
                                }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            BigActionButton(
                text = if (selectedFiles.isEmpty()) "اول فایل انتخاب کن" else
                    Fmt.fa("ارسال به ${targets.size} دستگاه"),
                icon = Icons.Rounded.Send,
                enabled = selectedFiles.isNotEmpty() && targets.isNotEmpty(),
                onClick = {
                    core.sendOutgoing(selectedFiles.toList(), targets, selectedGroup)
                    core.clearSendDraft()
                    selectedFiles.clear()
                    selectedPeers.clear()
                    selectedGroup = null
                    onSent()
                }
            )
        }
        }
    }

    if (textDialog) {
        AlertDialog(
            onDismissRequest = { textDialog = false },
            title = { Text("ارسال متن") },
            text = {
                OutlinedTextField(
                    value = textValue,
                    onValueChange = { textValue = it },
                    placeholder = { Text("متن یا لینک…") },
                    minLines = 3,
                    shape = RoundedCornerShape(14.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = if (targets.isNotEmpty()) targets else peers.values.toList()
                    if (textValue.isNotBlank() && target.isNotEmpty()) {
                        core.sendText(textValue, target)
                    }
                    textValue = ""
                    textDialog = false
                }) { Text("ارسال") }
            },
            dismissButton = {
                TextButton(onClick = { textDialog = false }) { Text("بستن") }
            }
        )
    }
}

@Composable
private fun PickerTile(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val c = LocalG.current
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(c.surfaceAlt)
            .clickable { onClick() }
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(c.primarySoft),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, null, tint = c.primary, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, color = c.text)
    }
}

@Composable
private fun PeerChip(peer: PeerDevice, active: Boolean, onClick: () -> Unit) {
    val c = LocalG.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) c.primarySoft else c.surfaceAlt)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(30.dp).clip(CircleShape).background(if (active) c.primary else c.stroke),
            contentAlignment = Alignment.Center
        ) {
            if (active) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
            else Text(
                peer.name.take(1),
                style = MaterialTheme.typography.labelMedium,
                color = c.muted
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(Fmt.ltr(peer.name), style = MaterialTheme.typography.titleSmall, color = c.text)
            Text(Fmt.ltr(peer.ip), style = MaterialTheme.typography.labelSmall, color = c.muted)
        }
    }
}

@Composable
private fun GroupChip(group: Group, active: Boolean, onClick: () -> Unit) {
    val c = LocalG.current
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) c.accent.copy(alpha = 0.12f) else c.surfaceAlt)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Rounded.Groups, null, tint = if (active) c.accent else c.muted, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(group.name, style = MaterialTheme.typography.titleSmall, color = c.text)
            Text(
                Fmt.fa("${group.memberIds.size} عضو"),
                style = MaterialTheme.typography.labelSmall,
                color = c.muted
            )
        }
        if (active) Icon(Icons.Rounded.Check, null, tint = c.accent, modifier = Modifier.size(18.dp))
    }
}

private suspend fun collectTree(core: Core, root: DocumentFile): List<OutgoingFile> =
    withContext(Dispatchers.IO) {
        val out = mutableListOf<OutgoingFile>()
        var budget = 4000

        fun walk(dir: DocumentFile, prefix: String) {
            if (budget <= 0) return
            dir.listFiles().forEach { item ->
                if (budget <= 0) return@forEach
                val name = item.name ?: return@forEach
                val relative = if (prefix.isEmpty()) name else "$prefix/$name"
                if (item.isDirectory) {
                    walk(item, relative)
                } else {
                    // describe() also handles providers that hide the size.
                    val described = core.describe(item.uri) ?: return@forEach
                    budget--
                    out.add(described.copy(name = name, relativePath = relative))
                }
            }
        }
        walk(root, "")
        out
    }
