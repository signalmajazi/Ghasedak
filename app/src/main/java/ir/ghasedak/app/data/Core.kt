package ir.ghasedak.app.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.Crypto
import ir.ghasedak.app.core.FileMeta
import ir.ghasedak.app.core.QrPayload
import ir.ghasedak.app.core.UpdateMeta
import ir.ghasedak.app.net.Discovery
import ir.ghasedak.app.net.DiscoveryPacket
import ir.ghasedak.app.net.Net
import ir.ghasedak.app.net.TransferServer
import ir.ghasedak.app.net.WifiDirect
import ir.ghasedak.app.transfer.TransferEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyPair
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A pending decision shown to the user when someone wants to send files. */
data class IncomingRequest(
    val id: String,
    val peerId: String,
    val peerName: String,
    val files: List<FileMeta>,
    val kind: String,
    val update: UpdateMeta?,
    val totalSize: Long,
    val groupName: String?
) {
    val title: String
        get() = when {
            update != null -> "بروزرسانی ${update.channelName}"
            files.size == 1 -> files.first().name
            else -> "${files.size} فایل"
        }
}

class Core(val context: Context) {

    companion object {
        @Volatile
        private var instance: Core? = null

        fun init(ctx: Context): Core {
            val existing = instance
            if (existing != null) return existing
            synchronized(this) {
                val again = instance
                if (again != null) return again
                val created = Core(ctx.applicationContext)
                instance = created
                return created
            }
        }

        fun get(): Core = instance ?: error("Core not initialised")
    }

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateFile = File(context.filesDir, "ghasedak-state.json")

    private val _state = MutableStateFlow(PersistedState())
    val state: StateFlow<PersistedState> = _state.asStateFlow()

    val keyPair: KeyPair
    val deviceId: String
    val publicKeyB64: String
    val fingerprint: String

    private val _token = MutableStateFlow(Crypto.randomToken())
    private val _code = MutableStateFlow(Crypto.numericCode())
    val token: StateFlow<String> = _token.asStateFlow()
    val pairingCode: StateFlow<String> = _code.asStateFlow()

    val peers = MutableStateFlow<Map<String, PeerDevice>>(emptyMap())
    val activeSessions = MutableStateFlow<Map<String, Int>>(emptyMap())

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val _requests = MutableStateFlow<List<IncomingRequest>>(emptyList())
    val requests: StateFlow<List<IncomingRequest>> = _requests.asStateFlow()

    private val _inbox = MutableStateFlow<List<InboxMessage>>(emptyList())
    val inbox: StateFlow<List<InboxMessage>> = _inbox.asStateFlow()

    /** Path of an APK that arrived over the update channel and waits to be installed. */
    private val _pendingInstall = MutableStateFlow<InstallOffer?>(null)
    val pendingInstall: StateFlow<InstallOffer?> = _pendingInstall.asStateFlow()

    private val pendingDecisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private var persistJob: Job? = null

    @Volatile
    var port: Int = 8787

    lateinit var discovery: Discovery
    lateinit var server: TransferServer
    lateinit var engine: TransferEngine
    val wifiDirect: WifiDirect by lazy { WifiDirect(context).also { it.start() } }
    private var started = false

    init {
        val loaded = loadState()
        var working = loaded
        if (loaded.privateKey.isBlank() || loaded.publicKey.isBlank()) {
            val generated = Crypto.generateKeyPair()
            working = loaded.copy(
                deviceId = UUID.randomUUID().toString().replace("-", "").take(16),
                privateKey = Crypto.encodePrivate(generated.private),
                publicKey = Crypto.encodePublic(generated.public)
            )
        }
        if (working.settings.deviceName.isBlank()) {
            working = working.copy(settings = working.settings.copy(deviceName = defaultDeviceName()))
        }
        keyPair = KeyPair(
            Crypto.decodePublic(working.publicKey),
            Crypto.decodePrivate(working.privateKey)
        )
        deviceId = working.deviceId
        publicKeyB64 = working.publicKey
        fingerprint = Crypto.fingerprint(working.publicKey)
        _state.value = working
        _transfers.value = working.history.sortedByDescending { it.createdAt }
        persistNow()
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isEmpty()) "گوشی من" else model.take(22)
    }

    // ---------------------------------------------------------------- state

    private fun loadState(): PersistedState {
        if (!stateFile.exists()) return PersistedState()
        return runCatching {
            json.decodeFromString(PersistedState.serializer(), stateFile.readText())
        }.getOrElse { PersistedState() }
    }

    fun persistNow() {
        val snapshot = _state.value.copy(
            history = _transfers.value.filter { it.isFinished }.take(400)
        )
        runCatching { stateFile.writeText(json.encodeToString(PersistedState.serializer(), snapshot)) }
    }

    private fun schedulePersist() {
        if (persistJob?.isActive == true) return
        persistJob = scope.launch {
            delay(1200)
            persistNow()
        }
    }

    private fun mutateState(block: (PersistedState) -> PersistedState) {
        _state.value = block(_state.value)
        schedulePersist()
    }

    val settings: AppSettings get() = _state.value.settings
    val deviceName: String get() = _state.value.settings.deviceName

    fun updateSettings(block: (AppSettings) -> AppSettings) {
        mutateState { it.copy(settings = block(it.settings)) }
    }

    fun setDeviceName(name: String) {
        val clean = name.trim().take(30)
        if (clean.isEmpty()) return
        updateSettings { it.copy(deviceName = clean) }
    }

    // ------------------------------------------------------------ lifecycle

    fun start() {
        if (started) return
        started = true
        discovery = Discovery(
            context = context,
            localId = deviceId,
            packetProvider = {
                DiscoveryPacket(
                    id = deviceId,
                    name = deviceName,
                    port = port,
                    fp = fingerprint,
                    vc = BuildConfig.VERSION_CODE,
                    hidden = settings.privateMode
                )
            },
            codeProvider = { _code.value }
        )
        server = TransferServer(this)
        server.start()
        engine = TransferEngine(this)
        engine.start()

        discovery.onPeerAppeared = { peer -> engine.onPeerAvailable(peer) }
        discovery.start(scope)

        scope.launch {
            discovery.peers.collect { map ->
                val merged = peers.value.toMutableMap()
                merged.putAll(map)
                peers.value = merged
            }
        }
        scope.launch {
            while (true) {
                delay(6000)
                val cutoff = System.currentTimeMillis() - 15000
                val alive = peers.value.filterValues { it.lastSeen > cutoff || activeSessions.value.containsKey(it.id) }
                if (alive.size != peers.value.size) peers.value = alive
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { discovery.stop() }
        runCatching { server.stop() }
        runCatching { engine.stop() }
        persistNow()
    }

    fun rotateToken() {
        _token.value = Crypto.randomToken()
        _code.value = Crypto.numericCode()
    }

    // --------------------------------------------------------------- access

    fun isTrusted(id: String): Boolean = _state.value.trusted.any { it.id == id }
    fun isBlocked(id: String): Boolean = _state.value.blocked.contains(id)

    fun trustPeer(id: String, name: String, publicKey: String) {
        if (isTrusted(id)) return
        mutateState {
            it.copy(trusted = it.trusted + TrustedPeer(id, name, publicKey, System.currentTimeMillis()))
        }
    }

    fun untrustPeer(id: String) {
        mutateState { st -> st.copy(trusted = st.trusted.filterNot { it.id == id }) }
    }

    fun blockPeer(id: String) {
        mutateState { st ->
            st.copy(
                blocked = (st.blocked + id).distinct(),
                trusted = st.trusted.filterNot { it.id == id }
            )
        }
        peers.value = peers.value - id
    }

    fun unblockPeer(id: String) {
        mutateState { st -> st.copy(blocked = st.blocked.filterNot { it == id }) }
    }

    fun tokenMatches(candidate: String?): Boolean {
        if (candidate.isNullOrBlank()) return false
        return candidate == _token.value || candidate == _code.value
    }

    // --------------------------------------------------------------- groups

    fun createGroup(name: String, members: List<PeerDevice>): Group {
        val group = Group(
            id = UUID.randomUUID().toString().take(8),
            name = name.trim(),
            memberIds = members.map { it.id }.distinct(),
            createdAt = System.currentTimeMillis()
        )
        mutateState { it.copy(groups = it.groups + group) }
        return group
    }

    fun updateGroup(group: Group) {
        mutateState { st -> st.copy(groups = st.groups.map { if (it.id == group.id) group else it }) }
    }

    fun deleteGroup(id: String) {
        mutateState { st -> st.copy(groups = st.groups.filterNot { it.id == id }) }
    }

    fun addMember(groupId: String, peerId: String) {
        mutateState { st ->
            st.copy(groups = st.groups.map {
                if (it.id == groupId && !it.memberIds.contains(peerId)) {
                    it.copy(memberIds = it.memberIds + peerId)
                } else it
            })
        }
    }

    fun removeMember(groupId: String, peerId: String) {
        mutateState { st ->
            st.copy(groups = st.groups.map {
                if (it.id == groupId) it.copy(memberIds = it.memberIds - peerId) else it
            })
        }
    }

    // ------------------------------------------------------------- channels

    fun createChannel(name: String, description: String, packageName: String): Channel {
        val channel = Channel(
            id = UUID.randomUUID().toString().take(8),
            name = name.trim(),
            description = description.trim(),
            packageName = packageName.trim(),
            updatedAt = System.currentTimeMillis()
        )
        mutateState { it.copy(channels = it.channels + channel) }
        return channel
    }

    fun channel(id: String): Channel? = _state.value.channels.firstOrNull { it.id == id }

    fun deleteChannel(id: String) {
        mutateState { st -> st.copy(channels = st.channels.filterNot { it.id == id }) }
        runCatching { channelDir(id).deleteRecursively() }
    }

    fun channelDir(id: String): File = File(context.filesDir, "channels/$id").apply { mkdirs() }

    /** Copies the picked file into app storage so the channel can republish it later. */
    fun importChannelFile(channelId: String, uri: Uri, versionName: String): File? {
        val name = displayName(uri) ?: "file.bin"
        val target = File(channelDir(channelId), "${System.currentTimeMillis()}-${sanitize(name)}")
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            } ?: return null
            target
        }.getOrNull()
    }

    /** Copies a file from disk into the channel folder (used for the app's own APK). */
    fun importFromPath(channelId: String, source: File): File? {
        if (!source.exists()) return null
        val target = File(channelDir(channelId), "${System.currentTimeMillis()}-${sanitize(source.name)}")
        return runCatching {
            source.inputStream().use { input ->
                target.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            }
            target
        }.getOrNull()
    }

    /** The APK of the running app, so it can be published to other devices. */
    fun selfApk(): File? = runCatching {
        val info = context.packageManager.getApplicationInfo(context.packageName, 0)
        val path = info.publicSourceDir ?: return null
        File(path)
    }.getOrNull()

    fun publishVersion(
        channelId: String,
        file: File,
        versionCode: Int,
        versionName: String,
        changelog: String
    ): ChannelVersion? {
        val channel = channel(channelId) ?: return null
        val sha = Crypto.sha256File(file)
        val version = ChannelVersion(
            versionCode = versionCode,
            versionName = versionName,
            fileName = file.name.substringAfter('-', file.name),
            size = file.length(),
            sha256 = sha,
            changelog = changelog,
            path = file.absolutePath,
            createdAt = System.currentTimeMillis()
        )
        val updated = channel.copy(
            versions = (channel.versions.filterNot { it.versionCode == versionCode } + version)
                .sortedByDescending { it.versionCode },
            updatedAt = System.currentTimeMillis()
        )
        mutateState { st -> st.copy(channels = st.channels.map { if (it.id == updated.id) updated else it }) }
        return version
    }

    /** Applies a version that arrived from another device. */
    fun recordIncomingVersion(update: UpdateMeta, file: File) {
        val existing = channel(update.channelId)
        val channel = existing ?: Channel(
            id = update.channelId,
            name = update.channelName,
            updatedAt = System.currentTimeMillis()
        )
        val version = ChannelVersion(
            versionCode = update.versionCode,
            versionName = update.versionName,
            fileName = file.name,
            size = file.length(),
            sha256 = update.sha256,
            changelog = update.changelog,
            path = file.absolutePath,
            createdAt = System.currentTimeMillis()
        )
        val merged = channel.copy(
            versions = (channel.versions.filterNot { it.versionCode == version.versionCode } + version)
                .sortedByDescending { it.versionCode },
            updatedAt = System.currentTimeMillis()
        )
        mutateState { st ->
            st.copy(channels = st.channels.filterNot { it.id == merged.id } + merged)
        }
    }

    // ------------------------------------------------------------- requests

    suspend fun askPermission(request: IncomingRequest, timeoutMs: Long = 120_000): Boolean {
        if (isTrusted(request.peerId) && settings.autoAcceptTrusted) return true
        val deferred = CompletableDeferred<Boolean>()
        pendingDecisions[request.id] = deferred
        _requests.value = _requests.value + request
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        pendingDecisions.remove(request.id)
        _requests.value = _requests.value.filterNot { it.id == request.id }
        return result
    }

    fun answerRequest(id: String, accept: Boolean) {
        pendingDecisions[id]?.complete(accept)
    }

    // ------------------------------------------------------------ transfers

    fun upsertTransfer(item: TransferItem, persist: Boolean = false) {
        val list = _transfers.value.toMutableList()
        val idx = list.indexOfFirst { it.id == item.id }
        if (idx >= 0) list[idx] = item else list.add(0, item)
        _transfers.value = list
        if (persist) {
            val st = _state.value
            _state.value = st.copy(
                history = list.filter { it.isFinished }.take(400)
            )
            schedulePersist()
        }
    }

    fun transferById(id: String): TransferItem? = _transfers.value.firstOrNull { it.id == id }

    fun clearHistory() {
        _transfers.value = _transfers.value.filter { !it.isFinished }
        _state.value = _state.value.copy(history = emptyList())
        persistNow()
    }

    fun sessionOpened(peerId: String) {
        val map = activeSessions.value.toMutableMap()
        map[peerId] = (map[peerId] ?: 0) + 1
        activeSessions.value = map
    }

    fun sessionClosed(peerId: String) {
        val map = activeSessions.value.toMutableMap()
        val left = (map[peerId] ?: 1) - 1
        if (left <= 0) map.remove(peerId) else map[peerId] = left
        activeSessions.value = map
    }

    // -------------------------------------------------------------- sending

    fun sendUris(uris: List<Uri>, targets: List<PeerDevice>, group: Group? = null) {
        if (uris.isEmpty() || targets.isEmpty()) return
        scope.launch {
            val files = uris.mapNotNull { describe(it) }
            if (files.isEmpty()) return@launch
            targets.forEach { peer -> engine.enqueue(peer, files, group) }
        }
    }

    fun sendOutgoing(files: List<OutgoingFile>, targets: List<PeerDevice>, group: Group? = null) {
        if (files.isEmpty() || targets.isEmpty()) return
        scope.launch {
            targets.forEach { peer -> engine.enqueue(peer, files, group) }
        }
    }

    fun sendText(text: String, targets: List<PeerDevice>) {
        if (text.isBlank() || targets.isEmpty()) return
        scope.launch { targets.forEach { engine.enqueueText(it, text) } }
    }

    fun sendChannelVersion(channelId: String, targets: List<PeerDevice>) {
        val channel = channel(channelId) ?: return
        val version = channel.latest ?: return
        val file = File(version.path)
        if (!file.exists()) return
        scope.launch {
            targets.forEach { peer -> engine.enqueueUpdate(peer, channel, version, file) }
        }
    }

    fun describe(uri: Uri): OutgoingFile? {
        return runCatching {
            var name = "file"
            var size = -1L
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (cursor.moveToFirst()) {
                    if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            if (size <= 0) {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    size = stream.available().toLong()
                }
            }
            if (size <= 0) return null
            OutgoingFile(
                fileId = Crypto.sha256("$name|$size").take(20),
                name = name,
                size = size,
                mime = mime,
                uri = uri.toString()
            )
        }.getOrNull()
    }

    fun displayName(uri: Uri): String? {
        return runCatching {
            var name: String? = null
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) name = cursor.getString(idx)
            }
            name
        }.getOrNull()
    }

    // ---------------------------------------------------------------- paths

    fun incomingDir(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "Ghasedak").apply { mkdirs() }
    }

    fun stagingDir(): File = File(context.filesDir, "staging").apply { mkdirs() }

    fun sanitize(raw: String): String {
        var name = raw.substringAfterLast('/').substringAfterLast('\\')
        name = name.replace(Regex("[\\u0000-\\u001f]"), "")
        name = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (name.isBlank() || name == "." || name == "..") name = "file"
        if (name.length > 120) name = name.take(120)
        return name
    }

    fun uniqueTarget(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while (candidate.exists() && i < 1000) {
            candidate = File(dir, "$base ($i)$ext")
            i++
        }
        return candidate
    }

    fun qrPayload(): QrPayload = QrPayload(
        id = deviceId,
        name = deviceName,
        ip = Net.localIpv4() ?: "0.0.0.0",
        port = port,
        token = _token.value,
        fp = fingerprint,
        versionCode = BuildConfig.VERSION_CODE
    )

    fun parseQr(text: String): QrPayload? =
        runCatching { json.decodeFromString(QrPayload.serializer(), text) }.getOrNull()

    /** Finds the device that owns a six digit pairing code and returns it. */
    suspend fun pairByCode(code: String): PeerDevice? {
        val before = peers.value.keys.toSet()
        discovery.requestByCode(code)
        repeat(20) {
            delay(200)
            val found = peers.value.values.firstOrNull { it.id !in before }
            if (found != null) return found
        }
        return null
    }

    fun peerFromQr(payload: QrPayload): PeerDevice {        val peer = PeerDevice(
            id = payload.id,
            name = payload.name,
            ip = payload.ip,
            port = payload.port,
            versionCode = payload.versionCode,
            fingerprint = payload.fp,
            lastSeen = System.currentTimeMillis()
        )
        runCatching { discovery.inject(peer) }
        peers.value = peers.value + (peer.id to peer)
        return peer
    }

    fun knownPeersInGroup(group: Group): List<PeerDevice> {
        val map = peers.value
        return group.memberIds.mapNotNull { id -> map[id] }
    }

    fun onIncomingComplete(item: TransferItem) {
        upsertTransfer(item, persist = true)
    }

    // ----------------------------------------------------------------- inbox

    fun addInbox(peerId: String, peerName: String, text: String) {
        val message = InboxMessage(
            id = UUID.randomUUID().toString().take(8),
            peerId = peerId,
            peerName = peerName,
            text = text,
            at = System.currentTimeMillis()
        )
        _inbox.value = (listOf(message) + _inbox.value).take(100)
    }

    fun clearInbox() {
        _inbox.value = emptyList()
    }

    fun offerInstall(path: String, versionCode: Int) {
        _pendingInstall.value = InstallOffer(path, versionCode)
    }

    fun clearInstallOffer() {
        _pendingInstall.value = null
    }
}

data class InboxMessage(
    val id: String,
    val peerId: String,
    val peerName: String,
    val text: String,
    val at: Long
)

data class InstallOffer(val path: String, val versionCode: Int)

data class OutgoingFile(
    val fileId: String,
    val name: String,
    val size: Long,
    val mime: String,
    val uri: String? = null,
    val path: String? = null,
    val sha256: String? = null,
    val relativePath: String? = null
)
