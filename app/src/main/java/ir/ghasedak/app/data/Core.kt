package ir.ghasedak.app.data

import android.content.Context
import android.net.Network
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.Crypto
import ir.ghasedak.app.core.FileMeta
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.core.GroupInvite
import ir.ghasedak.app.core.QrPayload
import ir.ghasedak.app.core.TextMsg
import ir.ghasedak.app.core.UpdateMeta
import ir.ghasedak.app.net.Discovery
import ir.ghasedak.app.net.DiscoveryPacket
import ir.ghasedak.app.net.Hotspot
import ir.ghasedak.app.net.Net
import ir.ghasedak.app.net.TransferServer
import ir.ghasedak.app.net.WifiDirect
import ir.ghasedak.app.net.WifiDirectPeer
import ir.ghasedak.app.security.AppLock
import ir.ghasedak.app.transfer.TransferEngine
import ir.ghasedak.app.util.Notify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyPair
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A completed "connected" moment shown on both phones. */
data class LinkEvent(
    val id: Long,
    val peerId: String,
    val peerName: String,
    val incoming: Boolean,
    val at: Long = System.currentTimeMillis(),
    /** How the link was made: "qr", "code", "p2p", "hotspot" or "wifi". */
    val method: String = ""
)

/** Outcome of a QR scan, so the screen can react (ask for Wi-Fi, ask for permission…). */
sealed class QrConnectResult {
    data class Connected(val peer: PeerDevice) : QrConnectResult()
    object NeedWifi : QrConnectResult()
    object NeedPermission : QrConnectResult()
    data class Failed(val message: String) : QrConnectResult()
}

/** Someone on the network asks to be paired; the user decides. */
data class PairRequest(
    val id: String,
    val peerId: String,
    val peerName: String,
    val ip: String,
    val fingerprint: String
)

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
        private const val TOKEN_TTL_MS = 10 * 60 * 1000L
        private const val TOKEN_ROTATE_MS = 5 * 60 * 1000L
        private const val P2P_OWNER_IP = "192.168.49.1"
        private const val P2P_LINK_TIMEOUT_MS = 45_000L
        /** A tap in the nearby list waits for the other phone's "allow"? dialog. */
        private const val P2P_NEARBY_LINK_TIMEOUT_MS = 110_000L
        private const val CONNECTED_KEEP_MS = 15 * 60 * 1000L

        /** Fixed id of the built-in channel that carries قاصدک's own updates. */
        const val APP_CHANNEL_ID = "ghasedak-app"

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

    /** App lock: PIN hash and fingerprint preference (stored outside the state file). */
    val lock = AppLock(context)

    // Background work must never take the app down with it.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> }
    )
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

    /** Tokens handed out recently stay valid for a short while, then expire. */
    private val recentTokens = ConcurrentHashMap<String, Long>()

    val peers = MutableStateFlow<Map<String, PeerDevice>>(emptyMap())
    val activeSessions = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Wi-Fi Direct devices seen around us (no router needed). */
    private val _p2pNearby = MutableStateFlow<List<WifiDirectPeer>>(emptyList())
    val p2pNearby: StateFlow<List<WifiDirectPeer>> = _p2pNearby.asStateFlow()

    private val _transfers = MutableStateFlow<List<TransferItem>>(emptyList())
    val transfers: StateFlow<List<TransferItem>> = _transfers.asStateFlow()

    private val _requests = MutableStateFlow<List<IncomingRequest>>(emptyList())
    val requests: StateFlow<List<IncomingRequest>> = _requests.asStateFlow()

    private val _inbox = MutableStateFlow<List<InboxMessage>>(emptyList())
    val inbox: StateFlow<List<InboxMessage>> = _inbox.asStateFlow()

    /** Chat conversation: text messages, merged with files in the chat screen. */
    private val _chat = MutableStateFlow<List<ChatMessage>>(emptyList())
    val chat: StateFlow<List<ChatMessage>> = _chat.asStateFlow()

    /** File requests peers sent us, shown in the matching chat. */
    private val _fileRequests = MutableStateFlow<List<FileRequest>>(emptyList())
    val fileRequests: StateFlow<List<FileRequest>> = _fileRequests.asStateFlow()

    fun addFileRequest(peerId: String, peerName: String, text: String) {
        if (peerId.isBlank()) return
        val request = FileRequest(
            id = UUID.randomUUID().toString().take(8),
            peerId = peerId,
            peerName = peerName,
            text = text.ifBlank { "یک فایل" }
        )
        _fileRequests.value = (listOf(request) + _fileRequests.value).take(30)
    }

    fun dismissFileRequest(id: String) {
        _fileRequests.value = _fileRequests.value.filterNot { it.id == id }
    }

    /**
     * Peer that sent the last chat message the user has not seen yet. The
     * bottom bar shows a small dot while this is not blank and the chat tab
     * clears it once that conversation is on screen.
     */
    private val _unreadChatPeer = MutableStateFlow("")
    val unreadChatPeer: StateFlow<String> = _unreadChatPeer.asStateFlow()

    /** Unread incoming messages per conversation key (peer id or "g:<groupId>"). */
    private val _unreadChatCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val unreadChatCounts: StateFlow<Map<String, Int>> = _unreadChatCounts.asStateFlow()
    private var chatVisiblePeer: String = ""

    /** How each connected peer is reachable ("wifi", "qr", "code", "p2p", "hotspot"). */
    private val _linkMethods = MutableStateFlow<Map<String, String>>(emptyMap())
    val linkMethods: StateFlow<Map<String, String>> = _linkMethods.asStateFlow()

    /** Path of an APK that arrived over the update channel and waits to be installed. */
    private val _pendingInstall = MutableStateFlow<InstallOffer?>(null)
    val pendingInstall: StateFlow<InstallOffer?> = _pendingInstall.asStateFlow()

    private val pendingDecisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val pairDecisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    private val _sendDraft = MutableStateFlow(SendDraft())
    val sendDraft: StateFlow<SendDraft> = _sendDraft.asStateFlow()

    private val _pairRequests = MutableStateFlow<List<PairRequest>>(emptyList())
    val pairRequests: StateFlow<List<PairRequest>> = _pairRequests.asStateFlow()

    /** Last "connected" event; both phones show it as a message. */
    private val _lastLink = MutableStateFlow<LinkEvent?>(null)
    val lastLink: StateFlow<LinkEvent?> = _lastLink.asStateFlow()

    /** Peers this phone is currently linked with (id -> time of the link). */
    private val _connectedPeers = MutableStateFlow<Map<String, Long>>(emptyMap())
    val connectedPeers: StateFlow<Map<String, Long>> = _connectedPeers.asStateFlow()

    /** Which tab the transfers screen should open on (-1 = no request). */
    private val _transfersFocus = MutableStateFlow(-1)
    val transfersFocus: StateFlow<Int> = _transfersFocus.asStateFlow()

    @Volatile
    private var pendingP2pLink: CompletableDeferred<PeerDevice?>? = null
    /** True while [connectFromQr] is running, so background discovery stays out of the way. */
    @Volatile
    private var qrConnecting: Boolean = false

    @Volatile
    private var pendingP2pToken: String = ""

    /** Temporary hotspot (backup link): receiver side uses [hotspot]. */
    val hotspot: Hotspot by lazy {
        Hotspot(context).also { h -> h.onJoinLost = { clearHotspotNetwork() } }
    }

    /** Network of the hotspot this phone (sender) joined, kept for sending. */
    @Volatile
    private var hotspotNetwork: Network? = null

    /** Single-flight guard for the receiver-side direct link setup. */
    @Volatile
    private var directSetupJob: Job? = null
    @Volatile
    private var directSetupEndedAt: Long = 0L
    // When a vendor forms the group but hides its Wi-Fi name/passphrase,
    // rebuilding the group every few seconds would only cut the link. The
    // phone stays discoverable by Wi-Fi Direct instead for a while.
    private var groupNameMissingAt: Long = 0L

    @Volatile
    private var hotspotGateway: String = ""

    private var persistJob: Job? = null

    @Volatile
    var port: Int = 8787

    lateinit var discovery: Discovery
    lateinit var server: TransferServer
    lateinit var engine: TransferEngine
    val wifiDirect: WifiDirect by lazy { WifiDirect(context).also { it.start() } }
    private var started = false

    init {
        Net.appContext = context.applicationContext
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
        _chat.value = working.chat.sortedBy { it.at }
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
            history = _transfers.value.filter { it.isFinished }.take(400),
            chat = _chat.value.takeLast(400)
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

    /** Saves a custom name for a known device and applies it right away. */
    fun setNickname(peerId: String, nickname: String) {
        val clean = nickname.trim().take(30)
        updateSettings { s ->
            val map = if (clean.isEmpty()) s.nicknames - peerId else s.nicknames + (peerId to clean)
            s.copy(nicknames = map)
        }
        val nick = settings.nicknames
        peers.value = peers.value.mapValues { (id, peer) ->
            val wanted = nick[id]?.takeIf { it.isNotBlank() } ?: return@mapValues peer
            if (peer.name == wanted) peer else peer.copy(name = wanted)
        }
    }

    private fun nicknamed(peer: PeerDevice): PeerDevice {
        val wanted = _state.value.settings.nicknames[peer.id]?.takeIf { it.isNotBlank() } ?: return peer
        return if (peer.name == wanted) peer else peer.copy(name = wanted)
    }

    fun setDeviceName(name: String) {
        val clean = name.trim().take(30)
        if (clean.isEmpty()) return
        updateSettings { it.copy(deviceName = clean) }
    }

    /** Files and targets picked on the send screen survive a trip to scan. */
    fun saveSendDraft(draft: SendDraft) {
        _sendDraft.value = draft
    }

    fun clearSendDraft() {
        _sendDraft.value = SendDraft()
    }

    // ------------------------------------------------------------ lifecycle

    fun start() {
        if (started) return
        started = true
        // One broken subsystem must never take the whole app down at launch.
        runCatching { startInternal() }
    }

    private fun startInternal() {
        // The updates section belongs to قاصدک itself: its channel always
        // exists so a new build can be published from here in one tap.
        runCatching { ensureAppChannel() }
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
            }
        )
        server = TransferServer(this)
        engine = TransferEngine(this)
        engine.start()

        // Socket binds happen on background threads. Binding a ServerSocket or
        // DatagramSocket on the main thread throws NetworkOnMainThreadException
        // on Android, so the old code bound them inside Application.onCreate
        // and the swallows left the phone not listening and not discoverable.
        scope.launch(Dispatchers.IO) {
            // Bind to the local Wi-Fi / Wi-Fi Direct / hotspot network before
            // the sockets are created, so SIM internet cannot take them over.
            runCatching { Net.syncLocalNetwork(context) }
            runCatching { server.start() }
            runCatching { discovery.start(scope) }
        }

        // Wi-Fi Direct is kept ready from launch. Once a group forms, the
        // non-owner calls the owner so both sides learn each other's address
        // and port; from then on sending works in both directions.
        // Set before any group can form: this used to race with the first
        // connection and the scan silently failed to register.
        wifiDirect.onGroupFormed = { info, _ ->
            // Off the main thread: reading the interface list and changing
            // the process network binding are socket-level operations.
            scope.launch(Dispatchers.IO) { runCatching { Net.bindProcessToLocalNetwork(context) } }
            if (!info.isGroupOwner) {
                val ownerIp = info.groupOwnerAddress?.hostAddress ?: P2P_OWNER_IP
                scope.launch { registerWithGroupOwner(ownerIp) }
            } else {
                scope.launch(Dispatchers.IO) { runCatching { discovery.announceNow() } }
            }
        }
        wifiDirect.onGroupLost = {
            wifiDirect.setMessage(null)
            val link = pendingP2pLink
            pendingP2pLink = null
            link?.complete(null)
            Net.bindProcessToLocalNetwork(context)
        }
        // Keep the nearby Wi-Fi Direct list fresh while the radio is usable:
        // every phone with Ghasedak open shows up around us without a router.
        scope.launch {
            wifiDirect.state.collect { st ->
                _p2pNearby.value = st.peers
                // Kept in Net too: while a group is up the process must not
                // stay pinned to another Wi-Fi network or the SIM.
                Net.p2pGroupActive = st.groupFormed
            }
        }
        scope.launch {
            while (true) {
                delay(4000)
                runCatching {
                    // Keep the app on the local Wi-Fi / Wi-Fi Direct / hotspot
                    // network even when SIM internet is on and the Wi-Fi has no
                    // internet: Android would otherwise move traffic to the SIM
                    // and drop the local Wi-Fi as "useless".
                    Net.syncLocalNetwork(context)
                    if (!Net.wifiEnabled(context)) return@runCatching
                    if (!WifiDirect.hasPermission(context)) return@runCatching
                    if (Build.VERSION.SDK_INT < 33 && !Net.locationEnabled(context)) return@runCatching
                    val st = wifiDirect.state.value
                    if (!st.supported) return@runCatching
                    // Never disturb a live link or an ongoing QR connection.
                    // The QR screen prepares its own link (local hotspot first)
                    // while it is open.
                    if (st.groupFormed) return@runCatching
                    if (pendingP2pLink != null || directSetupJob?.isActive == true || qrConnecting) {
                        return@runCatching
                    }
                    if (activeSessions.value.isNotEmpty()) return@runCatching
                    if (runCatching { hotspot.state.value.active }.getOrDefault(false)) return@runCatching
                    if (!settings.autoDirectLink) return@runCatching
                    // No group is created on purpose: Android 10+ hides this
                    // phone's P2P MAC address, so a Wi-Fi Direct group owner
                    // cannot be joined by a scanned code. Staying discoverable
                    // lets the other phone find and connect to us instead.
                    withContext(Dispatchers.Main) {
                        runCatching { wifiDirect.refresh() }
                        runCatching { wifiDirect.discover() }
                    }
                }
            }
        }

        discovery.onPeerAppeared = { peer ->
            engine.onPeerAvailable(peer)
            maybeAutoReconnect(peer)
        }
        scope.launch { cleanStagedCopies() }
        scope.launch { pruneOldHistory() }

        scope.launch {
            discovery.peers.collect { map ->
                val merged = peers.value.toMutableMap()
                map.forEach { (id, fresh) ->
                    // A UDP announcement only says "I am here". The address
                    // and port learned from a real connection (QR, code,
                    // hotspot, Wi-Fi Direct) stay first and every other
                    // address is kept as a fallback, so a broadcast coming
                    // from another interface can never break the way back.
                    merged[id] = mergePeer(merged[id], fresh)
                }
                peers.value = merged
            }
        }
        scope.launch {
            while (true) {
                delay(6000)
                val now = System.currentTimeMillis()
                val cutoff = now - 15000
                val keepTrustedUntil = now - 10 * 60 * 1000
                val p2pUp = runCatching { wifiDirect.state.value.groupFormed }.getOrDefault(false)
                if (p2pUp) {
                    // While a Wi-Fi Direct group is up, everyone on its subnet
                    // is reachable; keep them fresh instead of letting the
                    // idle timeout drop them from the device list.
                    var touched = false
                    val refreshed = peers.value.mapValues { (_, p) ->
                        if (Net.isP2pAddress(p.ip)) {
                            touched = true
                            p.copy(lastSeen = now)
                        } else p
                    }
                    if (touched) peers.value = refreshed
                }
                val alive = peers.value.filterValues {
                    it.lastSeen > cutoff ||
                        activeSessions.value.containsKey(it.id) ||
                        (p2pUp && Net.isP2pAddress(it.ip) && it.lastSeen > keepTrustedUntil) ||
                        ((it.trusted || it.pairToken.isNotBlank()) && it.lastSeen > keepTrustedUntil)
                }
                if (alive.size != peers.value.size) peers.value = alive
                val links = _connectedPeers.value
                val freshLinks = links.filterValues { it >= now - CONNECTED_KEEP_MS }
                if (freshLinks.size != links.size) _connectedPeers.value = freshLinks
            }
        }
        scope.launch {
            while (true) {
                delay(TOKEN_ROTATE_MS)
                rotateSessionToken()
            }
        }
        scope.launch {
            // Remember who we have met so a group send can queue a file for a
            // member who is offline right now.
            peers.collect { map ->
                if (map.isEmpty()) return@collect
                val known = _state.value.knownPeers.associateBy { it.id }.toMutableMap()
                var changed = false
                map.forEach { (id, peer) ->
                    val old = known[id]
                    if (old == null || old.name != peer.name || old.ip != peer.ip || old.port != peer.port) {
                        // A pairing token is a short lived secret; keep it in
                        // memory only, never in the saved state file.
                        known[id] = peer.copy(pairToken = "")
                        changed = true
                    }
                }
                if (changed) {
                    val trimmed = known.values.toList().takeLast(60)
                    mutateState { it.copy(knownPeers = trimmed) }
                }
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { Net.releaseLocalWifi() }
        runCatching { Net.boundNetwork = null }
        runCatching { discovery.stop() }
        runCatching { server.stop() }
        runCatching { engine.stop() }
        persistNow()
    }

    /** Removes cache copies staged for providers that hide a file's size. */
    private fun cleanStagedCopies() {
        runCatching {
            val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
            context.cacheDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("out-") && file.name.endsWith(".bin") &&
                    file.lastModified() < cutoff
                ) {
                    file.delete()
                }
            }
        }
    }

    /** Drops old history entries when the user asked for automatic cleanup. */
    private fun pruneOldHistory() {
        val days = settings.autoClearDays
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days * 24L * 60 * 60 * 1000
        val kept = _transfers.value.filterNot { it.isFinished && it.createdAt in 1 until cutoff }
        if (kept.size != _transfers.value.size) {
            _transfers.value = kept
            schedulePersist()
        }
        val keptChat = _chat.value.filterNot { it.at in 1 until cutoff }
        if (keptChat.size != _chat.value.size) _chat.value = keptChat
    }

    fun rotateToken() {
        rotateSessionToken()
        _code.value = Crypto.numericCode()
    }

    /**
     * Renews the per-session secret in the QR only. The six digit code stays
     * the same until someone uses it or the user asks for a new one, so it
     * does not change while the other person is typing it.
     */
    private fun rotateSessionToken() {
        val previous = _token.value
        val now = System.currentTimeMillis()
        recentTokens[previous] = now
        recentTokens.entries.removeAll { now - it.value > TOKEN_TTL_MS }
        _token.value = Crypto.randomToken()
    }

    /** The numeric code is single use: a successful pairing retires it. */
    fun rotatePairingCode() {
        _code.value = Crypto.numericCode()
    }

    // --------------------------------------------------------------- access

    /**
     * A trusted id only counts together with the key it was trusted with,
     * otherwise any device on the network could claim a known id.
     */
    fun isTrusted(id: String, publicKey: String? = null): Boolean {
        val entry = _state.value.trusted.firstOrNull { it.id == id } ?: return false
        if (publicKey.isNullOrBlank()) return true
        return Crypto.constantTimeEquals(entry.publicKey, publicKey)
    }

    fun isBlocked(id: String): Boolean = _state.value.blocked.contains(id)

    fun trustPeer(id: String, name: String, publicKey: String) {
        peers.value[id]?.let { if (!it.trusted) peers.value = peers.value + (id to it.copy(trusted = true)) }
        val existing = _state.value.trusted.firstOrNull { it.id == id }
        if (existing != null && Crypto.constantTimeEquals(existing.publicKey, publicKey)) return
        mutateState {
            it.copy(
                trusted = it.trusted.filterNot { peer -> peer.id == id } +
                    TrustedPeer(id, name, publicKey, System.currentTimeMillis())
            )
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
        if (Crypto.constantTimeEquals(candidate, _token.value)) return true
        if (Crypto.constantTimeEquals(candidate, _code.value)) return true
        val issued = recentTokens[candidate] ?: return false
        return System.currentTimeMillis() - issued <= TOKEN_TTL_MS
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

    /** QR invitation text for a group, carrying its id, name and owner. */
    fun groupInvite(group: Group): GroupInvite = GroupInvite(
        id = group.id,
        name = group.name,
        memberIds = group.memberIds,
        ownerId = deviceId,
        ownerName = deviceName
    )

    fun groupInviteText(group: Group): String =
        json.encodeToString(GroupInvite.serializer(), groupInvite(group))

    fun parseGroupInvite(text: String): GroupInvite? =
        runCatching { json.decodeFromString(GroupInvite.serializer(), text) }
            .getOrNull()
            ?.takeIf { it.id.isNotBlank() && it.name.isNotBlank() }

    /** Joins the group carried by a scanned QR code; reuses it if already known. */
    fun joinGroupByInvite(invite: GroupInvite): Group {
        // The QR carries everyone the group owner knows about, so the new
        // member can message the whole group (and receive from all of them).
        val ids = (invite.memberIds + listOf(invite.ownerId))
            .filter { it.isNotBlank() && it != deviceId }
            .distinct()
        val existing = _state.value.groups.firstOrNull { it.id == invite.id }
        if (existing != null) {
            val merged = existing.copy(
                name = existing.name.ifBlank { invite.name },
                memberIds = (existing.memberIds + ids).distinct()
            )
            updateGroup(merged)
            return merged
        }
        val group = Group(
            id = invite.id,
            name = invite.name.trim(),
            memberIds = ids,
            createdAt = System.currentTimeMillis()
        )
        mutateState { it.copy(groups = it.groups + group) }
        return group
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

    /** Built-in channel that carries قاصدک's own updates; created once, never deleted. */
    fun ensureAppChannel(): Channel {
        val existing = channel(APP_CHANNEL_ID)
        if (existing != null) {
            if (existing.packageName == context.packageName && existing.name.isNotBlank()) return existing
            val fixed = existing.copy(
                name = existing.name.ifBlank { "قاصدک" },
                packageName = context.packageName,
                updatedAt = System.currentTimeMillis()
            )
            mutateState { st ->
                st.copy(channels = st.channels.map { if (it.id == fixed.id) fixed else it })
            }
            return fixed
        }
        val channel = Channel(
            id = APP_CHANNEL_ID,
            name = "قاصدک",
            description = "بروزرسانی خود برنامهٔ قاصدک؛ فقط تغییرات نسخهٔ جدید منتقل می‌شود.",
            packageName = context.packageName,
            updatedAt = System.currentTimeMillis()
        )
        mutateState { it.copy(channels = listOf(channel) + it.channels) }
        return channel
    }

    fun deleteChannel(id: String) {
        // The app's own update channel is part of the updates section.
        if (id == APP_CHANNEL_ID) return
        mutateState { st -> st.copy(channels = st.channels.filterNot { it.id == id }) }
        runCatching { channelDir(id).deleteRecursively() }
    }

    /**
     * Publishes the APK that is running right now on the app channel, so the
     * other phones receive only the blocks that changed since their version.
     */
    fun publishInstalledApp(): ChannelVersion? {
        val ch = ensureAppChannel()
        val already = ch.versions.firstOrNull {
            it.versionCode == BuildConfig.VERSION_CODE && File(it.path).exists()
        }
        if (already != null) return already
        val apk = selfApk() ?: return null
        val copy = importFromPath(ch.id, apk) ?: return null
        return publishVersion(
            ch.id,
            copy,
            BuildConfig.VERSION_CODE,
            BuildConfig.VERSION_NAME,
            "نسخهٔ نصب‌شده روی این گوشی"
        )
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
        val appUpdate = update.isAppUpdate || update.packageName == context.packageName ||
            update.channelId == APP_CHANNEL_ID
        val channel = existing ?: Channel(
            id = update.channelId,
            name = update.channelName,
            packageName = if (appUpdate) context.packageName else update.packageName,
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
            packageName = when {
                appUpdate -> context.packageName
                channel.packageName.isNotBlank() -> channel.packageName
                else -> update.packageName
            },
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
        // If the app is not on screen the dialog cannot be seen, so say it in
        // the notification shade as well.
        if (settings.receiveNotifications) {
            Notify.incomingRequest(context, request.id, request.peerName, request.title)
        }
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        pendingDecisions.remove(request.id)
        _requests.value = _requests.value.filterNot { it.id == request.id }
        Notify.cancelIncomingRequest(context, request.id)
        return result
    }

    fun answerRequest(id: String, accept: Boolean) {
        pendingDecisions[id]?.complete(accept)
    }

    /**
     * True while the "allow this phone to connect?" prompt for [peerId] is
     * still on screen. A second hello from the same phone in that window is
     * not a refusal by the user; it only has to wait for the same answer.
     */
    fun isPairingPending(peerId: String): Boolean =
        _pairRequests.value.any { it.peerId == peerId }

    /**
     * Asked when a device without a valid token wants to connect. Tapping a
     * device in the list is enough then; no QR needs to change hands.
     */
    suspend fun askPairing(request: PairRequest, timeoutMs: Long = 90_000): Boolean {
        if (_pairRequests.value.any { it.peerId == request.peerId }) return false
        val deferred = CompletableDeferred<Boolean>()
        pairDecisions[request.id] = deferred
        _pairRequests.value = _pairRequests.value + request
        // When the app is in the background or behind the lock screen the
        // dialog is hidden, so the notification shade has to say it too.
        Notify.incomingPairing(context, request.id, request.peerName)
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        pairDecisions.remove(request.id)
        _pairRequests.value = _pairRequests.value.filterNot { it.id == request.id }
        Notify.cancelIncomingPairing(context, request.id)
        return result
    }

    fun answerPairing(id: String, accept: Boolean) {
        pairDecisions[id]?.complete(accept)
    }

    // ------------------------------------------------------------ transfers

    fun upsertTransfer(item: TransferItem, persist: Boolean = false) {
        val list = _transfers.value.toMutableList()
        val idx = list.indexOfFirst { it.id == item.id }
        if (idx >= 0) list[idx] = item else list.add(0, item)
        _transfers.value = list
        if (item.status == TransferStatus.ACTIVE || item.status == TransferStatus.PAUSED) {
            Notify.transferProgress(
                context = context,
                id = item.id,
                name = item.fileName,
                done = item.bytesDone,
                total = item.size,
                incoming = item.direction == Direction.IN,
                speedText = if (item.speed > 0) Fmt.speed(item.speed) else ""
            )
        } else if (item.isFinished) {
            Notify.cancelProgress(context, item.id)
        }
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
        // Any real connection from this phone counts as being linked, so the
        // chat does not fall back to «آفلاین» between two messages.
        if (peerId.isNotBlank()) {
            _connectedPeers.value = _connectedPeers.value + (peerId to System.currentTimeMillis())
        }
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

    /**
     * Sends a chat message to one device. The bubble appears right away as
     * «در حال ارسال…» and switches to «ارسال شد / خوانده شد / ارسال نشد» as
     * soon as the other phone confirms it (or all retries fail).
     */
    fun sendChat(
        peer: PeerDevice,
        text: String,
        replyTo: String = "",
        replyText: String = ""
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val id = addChat(
            peer.id,
            peer.name,
            fromMe = true,
            text = clean,
            sending = true,
            replyTo = replyTo,
            replyText = replyText
        )
        engine.enqueueText(
            peer = peer,
            text = clean,
            msgId = id,
            senderId = deviceId,
            senderName = deviceName,
            originId = deviceId,
            replyTo = replyTo,
            replyText = replyText
        )
    }

    /** Conversation key for a group chat. */
    fun groupKey(groupId: String): String = "g:$groupId"

    /**
     * Sends a chat message to every member of a group. It is stored in the
     * group conversation and also relayed by members that know each other,
     * so every phone in the group can read and reply.
     */
    fun sendGroupChat(
        group: Group,
        text: String,
        replyTo: String = "",
        replyText: String = ""
    ) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val key = groupKey(group.id)
        val id = addChat(
            peerId = key,
            peerName = group.name,
            fromMe = true,
            text = clean,
            sending = true,
            groupId = group.id,
            senderId = deviceId,
            senderName = deviceName,
            replyTo = replyTo,
            replyText = replyText
        )
        val members = group.memberIds.filter { it != deviceId }
        val targets = members.mapNotNull { resolvePeer(it) }.filter { it.id != deviceId }
        if (targets.isEmpty()) {
            updateChat(id, failed = true, sending = false)
            return
        }
        engine.enqueueGroupText(group, targets, clean, id, replyTo = replyTo, replyText = replyText)
    }

    /** Sends files to every member of a group (each one keeps its own progress). */
    fun sendGroupFiles(group: Group, files: List<OutgoingFile>) {
        if (files.isEmpty()) return
        val targets = group.memberIds
            .filter { it != deviceId }
            .mapNotNull { resolvePeer(it) }
            .distinctBy { it.id }
        if (targets.isEmpty()) return
        scope.launch {
            targets.forEach { peer -> engine.enqueue(peer, files, group) }
        }
    }

    /**
     * A group text arrived from [peer]. Stores it in the group conversation
     * (creating the group if this phone joined via the message), then relays
     * the original copy once to members that are known and reachable so a
     * star-shaped group still reaches everyone.
     */
    fun onGroupText(peer: PeerDevice, msg: TextMsg) {
        val gid = msg.groupId
        if (gid.isBlank()) return
        val existing = _state.value.groups.firstOrNull { it.id == gid }
        val memberSet = LinkedHashSet<String>()
        existing?.memberIds?.let { memberSet.addAll(it) }
        memberSet.addAll(msg.members)
        memberSet.add(peer.id)
        memberSet.add(deviceId)
        if (existing == null) {
            val group = Group(
                id = gid,
                name = msg.groupName.ifBlank { "گروه" },
                memberIds = memberSet.toList(),
                createdAt = System.currentTimeMillis()
            )
            mutateState { it.copy(groups = it.groups + group) }
        } else if (!memberSet.containsAll(existing.memberIds)) {
            updateGroup(existing.copy(memberIds = memberSet.toList()))
        }
        val sender = msg.senderName.ifBlank { peer.name }
        val added = addChat(
            peerId = groupKey(gid),
            peerName = msg.groupName.ifBlank { existing?.name ?: "گروه" },
            fromMe = false,
            text = msg.text.take(4000),
            groupId = gid,
            senderId = msg.senderId.ifBlank { peer.id },
            senderName = sender,
            remoteId = msg.msgId.ifBlank { msg.senderId + ":" + msg.sentAt },
            replyTo = msg.replyTo,
            replyText = msg.replyText
        )
        // Already seen (arrived twice over the mesh): never store or relay again.
        if (added.isBlank()) return
        // Relay only the original message (originId == the phone that sent it
        // to us). A relayed copy has a different originId, which stops loops.
        val origin = msg.originId.ifBlank { peer.id }
        if (origin != peer.id) return
        val group = _state.value.groups.firstOrNull { it.id == gid } ?: return
        val targets = group.memberIds
            .filter { it != deviceId && it != peer.id }
            .mapNotNull { id -> peers.value[id] }
            .filter { it.id != deviceId && it.id != peer.id }
        if (targets.isNotEmpty()) {
            engine.relayGroupText(msg.copy(originId = origin), targets)
        }
    }

    /** Re-sends a failed message from the chat screen. */
    fun resendChat(message: ChatMessage) {
        if (!message.failed || !message.fromMe) return
        updateChat(message.id, failed = false, sending = true)
        if (message.groupId.isNotBlank()) {
            val group = _state.value.groups.firstOrNull { it.id == message.groupId } ?: return
            val targets = group.memberIds.filter { it != deviceId }.mapNotNull { resolvePeer(it) }
            if (targets.isEmpty()) {
                updateChat(message.id, failed = true, sending = false)
            } else {
                engine.enqueueGroupText(
                    group, targets, message.text, message.id,
                    replyTo = message.replyTo, replyText = message.replyText
                )
            }
        } else {
            val target = resolvePeer(message.peerId)
            if (target != null) {
                engine.enqueueText(
                    target, message.text, msgId = message.id,
                    senderId = deviceId, senderName = deviceName, originId = deviceId,
                    replyTo = message.replyTo, replyText = message.replyText
                )
            } else updateChat(message.id, failed = true, sending = false)
        }
    }

    /** Re-sends a failed direct message to the currently selected device. */
    fun resendChatTo(message: ChatMessage, peer: PeerDevice) {
        if (!message.failed || !message.fromMe) return
        updateChat(message.id, failed = false, sending = true)
        engine.enqueueText(
            peer, message.text, msgId = message.id,
            senderId = deviceId, senderName = deviceName, originId = deviceId,
            replyTo = message.replyTo, replyText = message.replyText
        )
    }

    fun sendFileRequest(peer: PeerDevice, text: String) {
        if (text.isBlank()) return
        engine.enqueueRequest(peer, text.trim())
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
                size = runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
                        ?: -1L
                }.getOrDefault(-1L)
            }
            var path: String? = null
            if (size <= 0) {
                // Some providers refuse to report a size; stage a copy so the
                // file can still be streamed instead of silently disappearing.
                val cached = File(context.cacheDir, "out-${UUID.randomUUID()}.bin")
                val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                    cached.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
                    true
                } ?: false
                if (!copied) return null
                size = cached.length()
                path = cached.absolutePath
            }
            if (size <= 0) return null
            OutgoingFile(
                // A unique id per picked file: two files can share a name and a
                // size, and a shared id would resume one into the other.
                fileId = UUID.randomUUID().toString().replace("-", "").take(24),
                name = name,
                size = size,
                mime = mime,
                uri = uri.toString(),
                path = path,
                temporary = path != null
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

    /** Makes an id from the wire safe to use as part of a file name. */
    fun safeId(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9._-]"), "").take(48)
        return cleaned.ifBlank { "x" }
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

    fun qrPayload(): QrPayload {
        val wd = runCatching { wifiDirect.state.value }.getOrNull()
        val hs = runCatching { hotspot.state.value }.getOrNull()
        val p2pReady = wd != null && wd.groupFormed && wd.groupOwner
        val p2pSupported = wd != null && wd.supported && WifiDirect.hasPermission(context)
        val hsReady = hs != null && hs.active
        // The Wi-Fi Direct group works as a normal Wi-Fi access point for the
        // scanner (SSID + passphrase read from the group). This replaces the
        // local-only hotspot, which on Samsung makes the system ask the user
        // to turn off Wi-Fi and Wi-Fi Direct before it can start.
        val groupSsid = wd?.groupSsid.orEmpty().trim()
        val groupPass = wd?.groupPass.orEmpty().trim()
        val groupReady = p2pReady && groupSsid.isNotBlank()
        // Android 10+ hides this phone's own P2P MAC (02:00:00:00:00:00) from
        // apps, so the code must never carry that placeholder as an address.
        // The phone is still joinable by Wi-Fi Direct discovery (the scanner
        // learns the real address from the system).
        val p2pAddress = wd?.selfAddress?.takeIf { WifiDirect.isUsableAddress(it) }.orEmpty()
        // The P2P device name is filled in as soon as the nearby permission is
        // granted, before any group exists. Putting it in the code lets the
        // scanner find this phone by Wi-Fi Direct discovery.
        val p2pName = wd?.selfName.orEmpty()
        // The link this phone is actually offering. A group owner publishes
        // its Wi-Fi name/passphrase (joined like a normal Wi-Fi, link "group");
        // a temporary hotspot is only the fallback for phones without Wi-Fi
        // Direct; otherwise the phone stays discoverable by its P2P name.
        val link = when {
            groupReady -> "group"
            hsReady -> "hs"
            p2pReady && (p2pAddress.isNotBlank() || p2pName.isNotBlank()) -> "p2p"
            p2pSupported && p2pName.isNotBlank() -> "p2p"
            else -> ""
        }
        val offeredSsid = when {
            groupReady -> groupSsid
            hsReady -> hs?.ssid.orEmpty()
            else -> ""
        }
        val offeredPass = when {
            groupReady -> groupPass
            hsReady -> hs?.passphrase.orEmpty()
            else -> ""
        }
        val offeredSecurity = when {
            groupReady -> if (groupPass.isBlank()) "open" else "wpa2"
            hsReady -> hs?.security.orEmpty()
            else -> ""
        }
        val extras = if (p2pReady) {
            listOf(wd?.ownerIp?.takeIf { it.isNotBlank() } ?: P2P_OWNER_IP)
        } else {
            emptyList()
        }
        val ips = (Net.localIpv4s(context) + extras)
            .filter { it.isNotBlank() && it != "0.0.0.0" }
            .distinct()
        return QrPayload(
            id = deviceId,
            name = deviceName,
            ip = ips.firstOrNull() ?: "0.0.0.0",
            port = port,
            token = _token.value,
            fp = fingerprint,
            versionCode = BuildConfig.VERSION_CODE,
            ips = ips,
            p2p = if (p2pReady) p2pAddress else "",
            pn = p2pName,
            hs = offeredSsid,
            hp = offeredPass,
            hz = offeredSecurity,
            link = link
        )
    }

    fun parseQr(text: String): QrPayload? =
        runCatching { json.decodeFromString(QrPayload.serializer(), text) }.getOrNull()

    /**
     * Finds the device that owns a six digit pairing code.
     *
     * The code is never broadcast: we probe each nearby device over its own
     * connection and only the one holding that code answers. Someone listening
     * on the network therefore learns nothing.
     *
     * Broadcast discovery alone is not enough: many routers (and phone
     * hotspots) drop broadcast packets, which made this tab report "not
     * found" although both phones were on the same Wi-Fi. So the search also
     * sweeps the local subnet with direct queries and finally tries the app's
     * usual ports, and keeps trying for a few seconds instead of giving up
     * after the first look.
     */
    suspend fun pairByCode(code: String): PeerDevice? {
        val clean = code.filter { it.isDigit() }
        if (clean.length != 6) return null
        return withContext(Dispatchers.IO) {
            val startAt = System.currentTimeMillis()
            val deadline = startAt + 18_000
            var lastSweep = 0L
            var lastTcpSweep = 0L
            val checked = HashMap<String, Long>()
            val triedP2p = HashSet<String>()
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now - lastSweep > 1200) {
                    lastSweep = now
                    runCatching { discovery.sweep() }
                    runCatching { discovery.announceNow() }
                }
                val candidates = LinkedHashMap<String, PeerDevice>()
                peers.value.values.forEach { p ->
                    if (p.ip.isNotBlank() && p.port > 0) candidates[p.ip + ":" + p.port] = p
                }
                state.value.knownPeers.forEach { p ->
                    if (p.ip.isNotBlank() && p.port > 0) {
                        candidates.putIfAbsent(p.ip + ":" + p.port, p)
                    }
                }
                for (peer in candidates.values) {
                    val key = peer.ip + ":" + peer.port
                    val last = checked[key] ?: 0L
                    if (now - last < 4000) continue
                    checked[key] = now
                    val found = runCatching { engine.probe(peer, clean) }.getOrNull()
                    if (found != null) {
                        val linked = found.copy(pairToken = clean)
                        markLinked(linked, "code")
                        return@withContext linked
                    }
                }
                // UDP may be blocked completely. Try the app's usual ports on
                // every host of the local subnet a couple of times.
                if (now - lastTcpSweep > 4000) {
                    lastTcpSweep = now
                    val found = probeSubnetForCode(clean)
                    if (found != null) {
                        markLinked(found, "code")
                        return@withContext found
                    }
                }
                // No router around? Join the phone that holds this code over
                // Wi-Fi Direct, exactly like scanning its QR code would, and
                // send the code as the pairing token.
                if (now - startAt > 3500 &&
                    WifiDirect.hasPermission(context) &&
                    pendingP2pLink == null
                ) {
                    val wd = runCatching { wifiDirect.state.value }.getOrNull()
                    if (wd != null && wd.supported) {
                        // We may be hosting our own group from app start; the
                        // phone holding the code must be the host instead.
                        if (wd.groupFormed && wd.groupOwner) {
                            withContext(Dispatchers.Main) { runCatching { wifiDirect.removeGroup() } }
                            delay(900)
                        }
                        val target = wd.peers.firstOrNull {
                            it.available && it.address.isNotBlank() && it.address !in triedP2p
                        }
                        if (target != null) {
                            triedP2p.add(target.address)
                            val left = (deadline - System.currentTimeMillis()).coerceAtLeast(3000)
                            val joined = withTimeoutOrNull(left) {
                                connectP2pDevice(target.address, target.name, clean)
                            }
                            if (joined != null) {
                                markLinked(joined, "p2p")
                                return@withContext joined
                            }
                        }
                    }
                }
                delay(350)
            }
            null
        }
    }

    /**
     * Tries the first few listening ports on every address of the local /24.
     * Every socket is short-lived and they run with bounded parallelism so
     * the phone stays responsive while the search runs.
     */
    private suspend fun probeSubnetForCode(code: String): PeerDevice? {
        val hosts = runCatching { Net.sweepTargets(context) }.getOrDefault(emptyList())
        if (hosts.isEmpty()) return null
        val ports = listOf(8787, 8788, 8789)
        val result = java.util.concurrent.atomic.AtomicReference<PeerDevice?>(null)
        kotlinx.coroutines.coroutineScope {
            val sem = kotlinx.coroutines.sync.Semaphore(64)
            outer@ for (host in hosts) {
                if (result.get() != null) break@outer
                val ip = host.hostAddress ?: continue
                for (p in ports) {
                    launch(Dispatchers.IO) {
                        sem.withPermit {
                            if (result.get() != null) return@withPermit
                            val probe = PeerDevice(id = "", name = "", ip = ip, port = p)
                            val found = runCatching { engine.probe(probe, code) }.getOrNull()
                            if (found != null) result.compareAndSet(null, found.copy(pairToken = code))
                        }
                    }
                }
            }
        }
        return result.get()?.copy(pairToken = code)
    }

    fun peerFromQr(payload: QrPayload): PeerDevice {
        val candidates = (listOf(payload.ip) + payload.ips)
            .filter { it.isNotBlank() && it != "0.0.0.0" }
            .distinct()
        val primary = candidates.firstOrNull() ?: payload.ip
        val peer = PeerDevice(
            id = payload.id,
            name = payload.name,
            ip = primary,
            port = payload.port,
            versionCode = payload.versionCode,
            fingerprint = payload.fp,
            lastSeen = System.currentTimeMillis(),
            pairToken = payload.token,
            altIps = candidates.drop(1)
        )
        runCatching { discovery.inject(peer) }
        peers.value = peers.value + (peer.id to mergePeer(peers.value[peer.id], peer))
        return peer
    }

    /**
     * Combines what we knew about a device with a fresh sighting of it.
     * Nothing reachable is ever thrown away: the address proven by a real
     * connection stays first, every other address (QR, discovery on another
     * interface, the previous one) stays as a fallback, and trust/pairing
     * secrets survive repeated announcements.
     */
    private fun mergePeer(existing: PeerDevice?, incoming: PeerDevice): PeerDevice {
        if (existing == null) return nicknamed(incoming)
        val incomingIp = incoming.ip.takeIf { it.isNotBlank() && it != "0.0.0.0" }
        val existingIp = existing.ip.takeIf { it.isNotBlank() && it != "0.0.0.0" }
        // An address that just answered on a real connection wins; otherwise
        // keep the last verified one and treat the new sighting as fallback.
        val primary = when {
            incoming.trusted && incomingIp != null -> incomingIp
            existing.trusted && existingIp != null -> existingIp
            else -> incomingIp ?: existing.ip
        }
        val others = (listOfNotNull(incomingIp, existingIp) + existing.altIps + incoming.altIps)
            .filter { it.isNotBlank() && it != "0.0.0.0" && it != primary }
            .distinct()
            .take(8)
        val port = when {
            incoming.port in 1024..65535 -> incoming.port
            else -> existing.port
        }
        return nicknamed(incoming.copy(
            ip = primary,
            port = port,
            altIps = others,
            trusted = incoming.trusted || existing.trusted,
            pairToken = incoming.pairToken.ifBlank { existing.pairToken },
            fingerprint = incoming.fingerprint.ifBlank { existing.fingerprint },
            versionCode = maxOf(incoming.versionCode, existing.versionCode),
            lastSeen = maxOf(incoming.lastSeen, existing.lastSeen)
        ))
    }

    /**
     * Remembers the address and listening port a peer just proved it answers
     * on. Without this the receiver would keep the sender's temporary source
     * port and could never call back.
     */
    fun rememberPeerAddress(
        id: String,
        name: String,
        publicKey: String,
        ip: String,
        port: Int,
        versionCode: Int = 0,
        pairToken: String? = null
    ) {
        if (id.isBlank() || ip.isBlank() || port !in 1024..65535) return
        trustPeer(id, name, publicKey)
        val current = peers.value[id]
        val fp = current?.fingerprint?.takeIf { it.isNotBlank() } ?: Crypto.fingerprint(publicKey)
        val known = _state.value.knownPeers.firstOrNull { it.id == id }
        val base = (current ?: PeerDevice(id = id, name = name, ip = ip, port = port)).copy(
            name = name.ifBlank { current?.name ?: name },
            ip = ip,
            port = port,
            lastSeen = System.currentTimeMillis(),
            trusted = true,
            fingerprint = fp,
            versionCode = versionCode.takeIf { it > 0 } ?: current?.versionCode ?: known?.versionCode ?: 0
        )
        val updated = base.copy(
            altIps = (listOfNotNull(current?.ip) + (current?.altIps ?: emptyList()))
                .filter { it.isNotBlank() && it != "0.0.0.0" && it != ip }
                .distinct()
                .take(8),
            // A fresh token from the handshake wins; otherwise keep the one
            // we already had so silent call-backs keep working.
            pairToken = pairToken?.takeIf { it.isNotBlank() } ?: current?.pairToken.orEmpty()
        )
        peers.value = peers.value + (id to updated)
        _connectedPeers.value = _connectedPeers.value + (id to System.currentTimeMillis())
        runCatching { discovery.inject(updated) }
        // Keep the known-device list's version in sync so the chat/updates
        // screens can tell when the other phone runs an older build.
        val knownList = _state.value.knownPeers
        val existingKnown = knownList.firstOrNull { it.id == id }
        val mergedKnown = (existingKnown ?: PeerDevice(id = id, name = name, ip = ip, port = port)).copy(
            name = updated.name,
            ip = ip,
            port = port,
            versionCode = updated.versionCode,
            lastSeen = updated.lastSeen,
            trusted = true,
            fingerprint = fp
        )
        if (existingKnown == null || existingKnown.versionCode != updated.versionCode) {
            mutateState { st ->
                st.copy(knownPeers = (st.knownPeers.filterNot { it.id == id } + mergedKnown).takeLast(100))
            }
        }
    }

    /**
     * Wi-Fi Direct: after the group forms, the non-owner calls the owner.
     * Retries for a while so a phone whose app is just being opened still
     * gets found. When the group came from a QR scan the token from the code
     * is sent along, so the owner accepts without asking anything.
     */
    private suspend fun registerWithGroupOwner(ownerIp: String) {
        // Must happen before the first socket: while a group is up the
        // process has to be off any other network binding. Otherwise packets
        // for 192.168.49.1 leave through the SIM or the old Wi-Fi and the
        // owner never hears the hello - the "found the phone, could not
        // connect" bug.
        withContext(Dispatchers.IO) { runCatching { Net.bindProcessToLocalNetwork(context) } }
        val token = pendingP2pToken
        repeat(24) {
            if (!wifiDirect.state.value.groupFormed) return
            var declined = false
            val owner = withContext(Dispatchers.IO) {
                runCatching { engine.registerAt(ownerIp, token) { declined = true } }.getOrNull()
            }
            if (owner != null) {
                pendingP2pToken = ""
                val fresh = mergePeer(
                    peers.value[owner.id],
                    owner.copy(lastSeen = System.currentTimeMillis(), trusted = true)
                )
                peers.value = peers.value + (fresh.id to fresh)
                runCatching { discovery.inject(fresh) }
                wifiDirect.markRegistered()
                val link = pendingP2pLink
                pendingP2pLink = null
                if (link != null) {
                    link.complete(fresh)
                } else {
                    // A QR scan announces in connectFromQr; the manual Direct
                    // tab path has nobody else to announce for it.
                    announceLink(fresh.id, fresh.name, incoming = false)
                }
                return
            }
            // No token (a tap in the nearby list): the other phone's user
            // just tapped "decline" in the "allow?" dialog. Asking again right
            // away would only nag, so this attempt ends here.
            if (declined) {
                pendingP2pToken = ""
                wifiDirect.setMessage("گوشی مقابل اجازه نداد؛ اگر پنجره‌ای باز شد «اجازه بده» را بزن و دوباره امتحان کن")
                pendingP2pLink?.complete(null)
                return
            }
            delay(1000)
        }
        pendingP2pToken = ""
        if (wifiDirect.state.value.groupFormed) {
            wifiDirect.setMessage("به گوشی مقابل وصل نشد؛ برنامهٔ قاصدک را روی آن باز کن و دوباره امتحان کن")
            pendingP2pLink?.complete(null)
        }
    }

    /**
     * Called from the QR screen: makes this phone joinable the SHAREit/Zapya
     * way, with no router and no temporary hotspot:
     *
     * 1) This phone becomes the owner of a Wi-Fi Direct group. The group's
     *    Wi-Fi name and passphrase go into the QR code (link "group") and
     *    the scanner joins as a Wi-Fi Direct client. Starting the system
     *    local-only hotspot made Samsung ask to turn off Wi-Fi/Wi-Fi Direct,
     *    which killed the link, so it is not used while Wi-Fi Direct exists.
     * 2) If the vendor hides the group name or the phone has no Wi-Fi Direct,
     *    the phone stays discoverable and the code is marked "p2p" so the
     *    scanner finds it by Wi-Fi Direct discovery; the hotspot ("hs") is
     *    only the last resort for phones without Wi-Fi Direct at all.
     */
    fun prepareDirectLink() {
        runCatching {
            if (!Net.wifiEnabled(context)) return@runCatching
            val hs = runCatching { hotspot.state.value }.getOrNull()
            if (hs?.active == true) return@runCatching
            val job = directSetupJob
            if (job?.isActive == true) return@runCatching
            if (System.currentTimeMillis() - directSetupEndedAt < 4000) return@runCatching
            directSetupJob = scope.launch { runDirectLinkSetup() }
        }
    }

    private suspend fun runDirectLinkSetup() {
        try {
            if (!Net.wifiEnabled(context)) return
            val hs = runCatching { hotspot.state.value }.getOrNull()
            if (hs?.active == true) return
            val wd = runCatching { wifiDirect.state.value }.getOrNull()
            // SHAREit way, without the system hotspot: this phone becomes the
            // owner of a Wi-Fi Direct group and its Wi-Fi name/passphrase go
            // into the QR code. The scanner joins that Wi-Fi like any other
            // network. Starting the local-only hotspot instead made Samsung
            // ask "Turn off STA, Wi-Fi Direct?" and turning that off killed
            // Wi-Fi, so it is never used while Wi-Fi Direct exists.
            if (wd != null && wd.supported && WifiDirect.hasPermission(context) &&
                System.currentTimeMillis() - groupNameMissingAt > 30_000
            ) {
                withContext(Dispatchers.Main) { runCatching { wifiDirect.ensureGroup() } }
                repeat(14) {
                    val st = runCatching { wifiDirect.state.value }.getOrNull()
                    if (st != null && st.groupFormed && st.groupOwner && st.groupSsid.isNotBlank()) return
                    if (!Net.wifiEnabled(context)) return
                    if (it % 3 == 2) {
                        withContext(Dispatchers.Main) {
                            runCatching { wifiDirect.requestGroup() }
                            runCatching { wifiDirect.refresh() }
                            runCatching { wifiDirect.ensureGroup() }
                        }
                    }
                    delay(500)
                }
                val st = runCatching { wifiDirect.state.value }.getOrNull()
                if (st != null && st.groupFormed && st.groupOwner && st.groupSsid.isBlank()) {
                    // The group formed but this vendor does not expose its
                    // name/passphrase. Leave the group so the phone is
                    // discoverable again and the scanner can find it by
                    // Wi-Fi Direct discovery, and do not rebuild it in a loop.
                    groupNameMissingAt = System.currentTimeMillis()
                    withContext(Dispatchers.Main) {
                        runCatching { wifiDirect.removeGroup() }
                    }
                    delay(500)
                }
                if (Net.wifiEnabled(context)) {
                    withContext(Dispatchers.Main) {
                        runCatching { wifiDirect.refresh() }
                        runCatching { wifiDirect.discover() }
                    }
                }
                return
            }
            // Only phones without Wi-Fi Direct at all use the old temporary
            // hotspot as the last resort.
            withContext(Dispatchers.Main) { runCatching { hotspot.start() } }
            repeat(12) {
                if (hotspot.state.value.active) return
                if (!Net.wifiEnabled(context)) return
                delay(500)
            }
        } finally {
            directSetupEndedAt = System.currentTimeMillis()
        }
    }

    /** Closing the QR screen: stop preparing a link and free the hotspot. */
    fun stopDirectLink() {
        runCatching { directSetupJob?.cancel() }
        directSetupJob = null
        stopHotspot()
    }

    /**
     * Called when the QR screen is closed: frees the temporary hotspot unless
     * someone already joined it (the OS keeps routing while we hold the
     * network). The Wi-Fi Direct group is left as is; the system reuses it.
     */
    fun stopHotspot() {
        // Keep the hotspot alive while the other phone is linked over it, so
        // leaving the QR screen does not cut an active transfer.
        val link = _lastLink.value
        val recent = link != null && link.incoming &&
            System.currentTimeMillis() - link.at < 120_000
        if (!recent) runCatching { hotspot.stop() }
    }

    private fun clearHotspotNetwork() {
        val old = hotspotNetwork
        hotspotNetwork = null
        hotspotGateway = ""
        if (old != null && Net.boundNetwork === old) Net.boundNetwork = null
        Net.bindProcessToLocalNetwork(context)
    }

    /**
     * Joins the hotspot published in the QR code (sender side). The system
     * shows one confirmation; returns the network and the receiver's address
     * on it, or null when the user declined / it timed out.
     */
    private suspend fun joinHotspot(
        ssid: String,
        passphrase: String,
        security: String
    ): Pair<Network, String>? {
        if (ssid.isBlank()) return null
        if (!WifiDirect.hasPermission(context)) return null
        val deferred = CompletableDeferred<Pair<Network, String>?>()
        withContext(Dispatchers.Main) {
            runCatching {
                hotspot.join(ssid, passphrase, security) { net, gateway ->
                    deferred.complete(if (net != null && !gateway.isNullOrBlank()) net to gateway else null)
                }
            }.onFailure { deferred.complete(null) }
        }
        // The system prompt ("connect to this network") waits for the user.
        val joined = withTimeoutOrNull(60_000L) { deferred.await() }
        if (joined == null) releaseHotspotJoin()
        return joined
    }

    /** Sender side: stops holding the joined hotspot and its bound network. */
    fun releaseHotspotJoin() {
        runCatching { hotspot.releaseJoin() }
        clearHotspotNetwork()
    }

    /**
     * SHAREit/Zapya-style connect right after a QR scan:
     * 1) both phones already on the same Wi-Fi network -> direct hello;
     * 2) the other phone offers a temporary hotspot -> join it (Android asks
     *    once) and say hello over that private network. This is the primary
     *    QR link because it works on every vendor and Android version;
     * 3) Wi-Fi Direct -> only when the code says the other phone is waiting
     *    for discovery (a real P2P address is never carried on Android 10+,
     *    the system hides it).
     *
     * The code says which link the other phone is actually offering, so only
     * that path is used. Wi-Fi being off is reported straight away instead of
     * waiting for a timeout, so the screen can ask the user to turn it on and
     * then continue by itself. Returns the connected peer (address and port
     * verified).
     */
    suspend fun connectFromQr(payload: QrPayload): QrConnectResult {
        if (!Net.wifiEnabled(context)) return QrConnectResult.NeedWifi
        qrConnecting = true
        try {
            return connectFromQrInternal(payload)
        } finally {
            qrConnecting = false
        }
    }

    private suspend fun connectFromQrInternal(payload: QrPayload): QrConnectResult {
        val peer = peerFromQr(payload)
        clearStaleHotspotLink()

        // 1) Already on the same Wi-Fi network. Only tried when one of the
        //    addresses in the code is on a subnet this phone is on too.
        val mine = Net.localIpv4s(context)
        val reachable = peer.addresses().filter { ip -> mine.any { Net.isSameSubnet(ip, it) } }
        if (reachable.isNotEmpty()) {
            val direct = withContext(Dispatchers.IO) {
                runCatching { engine.handshake(peer, payload.token) }.getOrNull()
            }
            if (direct != null) {
                markLinked(direct, "wifi")
                return QrConnectResult.Connected(direct)
            }
        }

        // 2) What this code offers. The QR phone is the owner of a Wi-Fi
        //    Direct group ("group", SHAREit style) and this phone joins it as
        //    a client by Wi-Fi Direct. A temporary local hotspot ("hs") is
        //    only for phones without Wi-Fi Direct; "p2p" means the other
        //    phone is discoverable and waits for us to find it.
        val groupOffered = payload.link == "group"
        val hotspotOffered = payload.hs.isNotBlank() && !groupOffered
        val p2pOffered = groupOffered ||
            WifiDirect.isUsableAddress(payload.p2p) ||
            payload.link == "p2p" ||
            (payload.link.isBlank() && payload.pn.isNotBlank())
        if ((hotspotOffered || p2pOffered) && !WifiDirect.hasPermission(context)) {
            return QrConnectResult.NeedPermission
        }
        // WifiNetworkSpecifier needs location services on Android 10-12.
        if (hotspotOffered &&
            Build.VERSION.SDK_INT in Build.VERSION_CODES.Q until Build.VERSION_CODES.TIRAMISU &&
            !Net.locationEnabled(context)
        ) {
            return QrConnectResult.Failed(
                "برای اتصال به شبکهٔ موقت، سرویس موقعیت مکانی (Location) را روشن کن و دوباره اسکن کن."
            )
        }

        // 3) Primary: join the temporary hotspot of the other phone. Android
        //    asks the user once; then both phones are on a private local
        //    network with no internet and no router.
        var triedHotspot = false
        if (hotspotOffered) {
            triedHotspot = true
            val overHotspot = tryHotspot(payload)
            if (overHotspot != null) {
                markLinked(overHotspot, "hotspot")
                return QrConnectResult.Connected(overHotspot)
            }
        }

        // 4) Fallback: Wi-Fi Direct. The address from the code is used when
        //    it is a real one; otherwise discovery finds the QR phone (its
        //    real address is reported by the system, never the masked one).
        var triedP2p = false
        if (p2pOffered) {
            if (triedHotspot) delay(500)
            triedP2p = true
            val connected = tryP2p(payload)
            if (connected != null) {
                markLinked(connected, "p2p")
                return QrConnectResult.Connected(connected)
            }
        }

        val groupUp = runCatching { wifiDirect.state.value.groupFormed }.getOrDefault(false)
        return QrConnectResult.Failed(
            when {
                !p2pOffered && !hotspotOffered && payload.link == "group" ->
                    "گوشی مقابل هنوز شبکهٔ مستقیمش را آماده نکرده. چند لحظه صبر کن و دوباره اسکن کن."
                !p2pOffered && !hotspotOffered && payload.link == "hs" ->
                    "گوشی مقابل هنوز شبکهٔ موقتش را آماده نکرده. چند لحظه صبر کن و دوباره اسکن کن."
                !p2pOffered && !hotspotOffered && payload.link == "p2p" ->
                    "گوشی مقابل هنوز وای‌فای دایرکتش را آماده نکرده. چند لحظه صبر کن و دوباره اسکن کن."
                groupUp ->
                    "به گوشی مقابل وصل شدی، ولی قاصدک آن جواب نداد. برنامهٔ قاصدک را روی گوشی مقابل باز کن و دوباره اسکن کن."
                groupOffered ->
                    "به وای‌فای مستقیم گوشی مقابل وصل نشدی. صفحهٔ «بارکد من» روی گوشی مقابل باز باشد، وای‌فای هر دو روشن باشد و دوباره اسکن کن."
                triedHotspot && triedP2p ->
                    "به شبکهٔ مستقیم گوشی مقابل وصل نشدی. صفحهٔ «بارکد من» روی گوشی مقابل باز باشد، وای‌فای هر دو روشن باشد و دوباره اسکن کن."
                triedHotspot ->
                    "به شبکهٔ مستقیم گوشی مقابل وصل نشدی. در پنجره‌ای که اندروید باز می‌کند «اتصال» را بزن و دوباره اسکن کن."
                triedP2p ->
                    "به وای‌فای دایرکت گوشی مقابل وصل نشد. روی هر دو گوشی وای‌فای روشن باشد، صفحهٔ «بارکد من» روی گوشی مقابل باز باشد و دوباره اسکن کن."
                else ->
                    "گوشی مقابل هنوز آمادهٔ اتصال مستقیم نشده. صفحهٔ «بارکد من» را روی آن باز کن، چند لحظه صبر کن و دوباره اسکن کن."
            }
        )
    }

    /**
     * Wi-Fi Direct join: the other phone is the group owner (192.168.49.1),
     * this phone joins as a client. Once the group is up, registerWithGroupOwner
     * runs from onGroupFormed and completes [pendingP2pLink].
     */
    private suspend fun tryP2p(payload: QrPayload): PeerDevice? {
        // A hotspot binding from an earlier attempt would pin sockets away
        // from the Wi-Fi Direct link.
        releaseHotspotJoin()
        val link = CompletableDeferred<PeerDevice?>()
        pendingP2pLink = link
        pendingP2pToken = payload.token
        withContext(Dispatchers.Main) {
            runCatching {
                wifiDirect.joinGroup(payload.p2p, payload.pn) { ok -> if (!ok) link.complete(null) }
            }.onFailure { link.complete(null) }
        }
        var connected: PeerDevice? = null
        try {
            connected = withTimeoutOrNull(P2P_LINK_TIMEOUT_MS) { link.await() }
        } finally {
            withContext(NonCancellable) {
                if (pendingP2pLink === link) pendingP2pLink = null
                if (connected == null) {
                    val up = runCatching { wifiDirect.state.value.groupFormed }.getOrDefault(false)
                    withContext(Dispatchers.Main) {
                        if (!up) runCatching { wifiDirect.cancelConnect() }
                        else runCatching { wifiDirect.removeGroup() }
                    }
                }
            }
        }
        return connected
    }

    /**
     * Connects straight to a Wi-Fi Direct device found around us (Nearby /
     * Direct tabs), no QR needed. The device owner gets one pairing prompt,
     * or nothing at all when the two phones already trust each other.
     */
    suspend fun connectP2pDevice(address: String, name: String, token: String = ""): PeerDevice? {
        if (!Net.wifiEnabled(context)) return null
        if (!WifiDirect.hasPermission(context)) return null
        releaseHotspotJoin()
        val link = CompletableDeferred<PeerDevice?>()
        pendingP2pLink = link
        // Empty token: the other phone asks its user once, or accepts silently
        // when we are already trusted. A typed pairing code goes along as the
        // token so the group owner accepts without any prompt.
        pendingP2pToken = token
        withContext(Dispatchers.Main) {
            runCatching {
                wifiDirect.joinGroup(address, name) { ok -> if (!ok) link.complete(null) }
            }.onFailure { link.complete(null) }
        }
        var connected: PeerDevice? = null
        try {
            // Without a token the other phone waits for its user to tap
            // "allow", so the window has to cover that dialog too.
            val waitMs = if (token.isBlank()) P2P_NEARBY_LINK_TIMEOUT_MS else P2P_LINK_TIMEOUT_MS
            connected = withTimeoutOrNull(waitMs) { link.await() }
        } finally {
            withContext(NonCancellable) {
                if (pendingP2pLink === link) pendingP2pLink = null
                if (connected == null) {
                    val up = runCatching { wifiDirect.state.value.groupFormed }.getOrDefault(false)
                    withContext(Dispatchers.Main) {
                        if (!up) runCatching { wifiDirect.cancelConnect() }
                        else runCatching { wifiDirect.removeGroup() }
                    }
                }
            }
        }
        return connected
    }

    private suspend fun tryHotspot(payload: QrPayload): PeerDevice? {
        if (payload.hs.isBlank()) return null
        if (!WifiDirect.hasPermission(context)) return null
        // A Wi-Fi Direct group left over on this phone (older builds created
        // one at launch) fights with joining the hotspot: free the radio.
        val wd = runCatching { wifiDirect.state.value }.getOrNull()
        if (wd != null && wd.groupFormed) {
            withContext(Dispatchers.Main) { runCatching { wifiDirect.removeGroup() } }
            delay(600)
        }
        val joined = try {
            joinHotspot(payload.hs, payload.hp, payload.hz)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            releaseHotspotJoin()
            throw ce
        } ?: return null
        val (network, gateway) = joined
        hotspotNetwork = network
        hotspotGateway = gateway
        Net.boundNetwork = network
        Net.bindProcessToLocalNetwork(context)
        // The gateway is the phone that opened the hotspot; the addresses in
        // the code are tried as well because some phones report a different
        // gateway address.
        val candidates = (listOf(gateway) + payload.ips + listOf(payload.ip))
            .filter { it.isNotBlank() && it != "0.0.0.0" }
            .distinct()
        var linked: PeerDevice? = null
        try {
            for (ip in candidates) {
                val viaHotspot = PeerDevice(
                    id = payload.id,
                    name = payload.name,
                    ip = ip,
                    port = payload.port,
                    versionCode = payload.versionCode,
                    fingerprint = payload.fp,
                    lastSeen = System.currentTimeMillis(),
                    pairToken = payload.token,
                    altIps = listOf(ip)
                )
                linked = withContext(Dispatchers.IO) {
                    runCatching { engine.handshake(viaHotspot, payload.token) }.getOrNull()
                }
                if (linked != null) break
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            releaseHotspotJoin()
            throw ce
        }
        // Keep the network pinned while linked so files go over the hotspot,
        // otherwise let the phone go back to its normal Wi-Fi.
        if (linked == null) releaseHotspotJoin()
        return linked
    }

    /** Drops a hotspot binding left over from an earlier session (not a live link). */
    private fun clearStaleHotspotLink() {
        if (hotspotNetwork == null) return
        val now = System.currentTimeMillis()
        val linked = _connectedPeers.value.values.any { now - it < 60_000 }
        if (!linked && activeSessions.value.isEmpty()) releaseHotspotJoin()
    }

    private fun markLinked(peer: PeerDevice, method: String = "qr") {
        val fresh = mergePeer(
            peers.value[peer.id],
            peer.copy(lastSeen = System.currentTimeMillis(), trusted = true)
        )
        peers.value = peers.value + (fresh.id to fresh)
        runCatching { discovery.inject(fresh) }
        Net.bindProcessToLocalNetwork(context)
        announceLink(fresh.id, fresh.name, incoming = false, method = method)
    }

    private val reconnectTriedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * The last device we were linked with just showed up again: reconnect by
     * itself (trusted peers need no prompt) so the user can keep sending.
     */
    private fun maybeAutoReconnect(peer: PeerDevice) {
        if (peer.id.isBlank() || peer.id != settings.lastPeerId) return
        val now = System.currentTimeMillis()
        val linked = _connectedPeers.value[peer.id]
        if (linked != null && now - linked < 90_000) return
        if (activeSessions.value.containsKey(peer.id)) return
        if (pendingP2pLink != null || directSetupJob?.isActive == true) return
        val lastTry = reconnectTriedAt[peer.id] ?: 0L
        if (now - lastTry < 15_000) return
        reconnectTriedAt[peer.id] = now
        scope.launch(Dispatchers.IO) {
            val via = _linkMethods.value[peer.id]?.takeIf { it.isNotBlank() } ?: "wifi"
            val token = peer.pairToken.ifBlank { _token.value }
            val fresh = runCatching { engine.handshake(peer, token, via) }.getOrNull() ?: return@launch
            if (fresh.id.isNotBlank()) {
                markLinked(fresh, via)
            }
        }
    }

    /** The other phone just scanned our QR code or typed our code; tell the user. */
    fun onPeerLinked(peerId: String, peerName: String, method: String = "wifi") {
        announceLink(peerId, peerName, incoming = true, method = method)
    }

    fun announceLink(
        peerId: String,
        peerName: String,
        incoming: Boolean,
        method: String = "wifi"
    ) {
        _lastLink.value = LinkEvent(
            id = System.nanoTime(),
            peerId = peerId,
            peerName = peerName,
            incoming = incoming,
            method = method.ifBlank { "wifi" }
        )
        _connectedPeers.value = _connectedPeers.value + (peerId to System.currentTimeMillis())
        _linkMethods.value = _linkMethods.value + (peerId to method.ifBlank { "wifi" })
        if (settings.lastPeerId != peerId) {
            runCatching {
                mutateState { it.copy(settings = it.settings.copy(lastPeerId = peerId)) }
            }
        }
    }

    fun focusTransfers(tab: Int) {
        _transfersFocus.value = tab
    }

    fun consumeTransfersFocus() {
        _transfersFocus.value = -1
    }

    /** A live peer if it is online, otherwise the last known address of it. */
    fun resolvePeer(id: String): PeerDevice? {
        peers.value[id]?.let { return it }
        val known = _state.value.knownPeers.firstOrNull { it.id == id } ?: return null
        // The device is not broadcasting right now, but its last address and
        // port may still answer (e.g. right after the chat was opened). Put it
        // back in the live list so sending can try; if it does not answer the
        // message is retried and finally marked «ارسال نشد».
        val restored = known.copy(trusted = true, lastSeen = System.currentTimeMillis())
        if (restored.ip.isNotBlank() && restored.port in 1024..65535) {
            peers.value = peers.value + (id to restored)
        }
        return restored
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

    // ------------------------------------------------------------------ chat

    /** Tells Core which chat conversation is on screen, so the tab dot clears there. */
    fun setChatVisible(peerId: String) {
        chatVisiblePeer = peerId
        if (peerId.isNotBlank()) {
            if (_unreadChatCounts.value.containsKey(peerId)) {
                _unreadChatCounts.value = _unreadChatCounts.value - peerId
            }
            if (_unreadChatPeer.value == peerId) {
                _unreadChatPeer.value = _unreadChatCounts.value.keys.lastOrNull().orEmpty()
            }
        }
    }

    /**
     * Stores one chat message and returns its local id. Incoming relayed
     * copies with the same [remoteId] are dropped so an already seen group
     * message never appears twice.
     */
    fun addChat(
        peerId: String,
        peerName: String,
        fromMe: Boolean,
        text: String,
        failed: Boolean = false,
        read: Boolean = false,
        sending: Boolean = false,
        groupId: String = "",
        senderId: String = "",
        senderName: String = "",
        remoteId: String = "",
        replyTo: String = "",
        replyText: String = ""
    ): String {
        val clean = text.trim()
        if (clean.isEmpty() || peerId.isBlank()) return ""
        if (remoteId.isNotBlank() && _chat.value.any { it.remoteId == remoteId }) return ""
        val message = ChatMessage(
            id = UUID.randomUUID().toString().take(10),
            peerId = peerId,
            peerName = peerName,
            fromMe = fromMe,
            text = clean,
            at = System.currentTimeMillis(),
            failed = failed,
            read = read,
            sending = sending,
            groupId = groupId,
            senderId = senderId,
            senderName = senderName,
            remoteId = remoteId,
            replyTo = replyTo,
            replyText = replyText
        )
        _chat.value = (_chat.value + message).takeLast(500)
        // Incoming chat no longer interrupts with a popup; the «چت» tab gets
        // a small badge instead, unless this exact conversation is open.
        if (!fromMe && chatVisiblePeer != peerId) {
            _unreadChatPeer.value = peerId
            _unreadChatCounts.value = _unreadChatCounts.value + (peerId to ((_unreadChatCounts.value[peerId] ?: 0) + 1))
        }
        schedulePersist()
        return message.id
    }

    /** Updates the delivery state of a message we sent. */
    fun updateChat(
        id: String,
        failed: Boolean? = null,
        read: Boolean? = null,
        sending: Boolean? = null
    ) {
        if (id.isBlank()) return
        val list = _chat.value
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val current = list[idx]
        val next = current.copy(
            failed = failed ?: current.failed,
            read = read ?: current.read,
            sending = sending ?: current.sending
        )
        if (next == current) return
        _chat.value = list.toMutableList().also { it[idx] = next }
        schedulePersist()
    }

    /** Tells [peer] that this conversation is on screen (read receipt). */
    fun notifyChatRead(peer: PeerDevice?, groupId: String = "") {
        if (peer == null) return
        engine.sendReadNotice(peer, groupId)
    }

    /** Tells every reachable member of [group] that we saw the group chat. */
    fun notifyGroupChatRead(group: Group) {
        group.memberIds
            .filter { it != deviceId }
            .mapNotNull { resolvePeer(it) }
            .forEach { peer -> engine.sendReadNotice(peer, group.id) }
    }

    /** Marks all our outgoing messages to [peerId] as read (read receipt). */
    fun markChatRead(peerId: String) {
        if (peerId.isBlank()) return
        val list = _chat.value
        if (list.none { it.peerId == peerId && it.fromMe && !it.read && !it.failed }) return
        _chat.value = list.map {
            if (it.peerId == peerId && it.fromMe && !it.failed) it.copy(read = true) else it
        }
        schedulePersist()
    }

    /** Unread count of one conversation (0 when there is nothing new). */
    fun unreadCount(peerId: String): Int = _unreadChatCounts.value[peerId] ?: 0

    /** Deletes one message from the local conversation. */
    fun deleteChat(messageId: String) {
        _chat.value = _chat.value.filterNot { it.id == messageId }
        schedulePersist()
    }

    fun clearChat(peerId: String) {
        _chat.value = _chat.value.filterNot { it.peerId == peerId }
        if (_unreadChatPeer.value == peerId) _unreadChatPeer.value = ""
        if (_unreadChatCounts.value.containsKey(peerId)) {
            _unreadChatCounts.value = _unreadChatCounts.value - peerId
        }
        schedulePersist()
    }

    fun clearAllChat() {
        _chat.value = emptyList()
        _unreadChatCounts.value = emptyMap()
        _unreadChatPeer.value = ""
        schedulePersist()
    }

    /** Replaces the six digit pairing code with a fresh one right away. */
    fun renewPairingCode() {
        rotateSessionToken()
        _code.value = Crypto.numericCode()
    }

    /** Removes temporary/staged copies without touching received files. */
    fun clearTempFiles() {
        runCatching {
            stagingDir().listFiles()?.forEach { it.deleteRecursively() }
            context.cacheDir.listFiles()?.forEach { file ->
                if (file.name.startsWith("out-") || file.name.startsWith("delta-")) {
                    file.deleteRecursively()
                }
            }
        }
    }

    fun offerInstall(
        path: String,
        versionCode: Int,
        versionName: String = "",
        packageName: String = "",
        isUpdate: Boolean = false,
        sha256: String? = null
    ) {
        _pendingInstall.value = InstallOffer(path, versionCode, versionName, packageName, isUpdate, sha256)
    }

    /**
     * A plain .apk arrived (sent as a file, not through the app's own update
     * channel). Look inside it: if that app is already installed on this phone
     * with an older version, say "بروزرسانی کنید" instead of silently doing
     * nothing.
     */
    fun offerIncomingApk(path: String) {
        val file = File(path)
        if (!file.exists()) return
        runCatching {
            val pm = context.packageManager
            val info = pm.getPackageArchiveInfo(path, 0) ?: return
            val pkg = info.packageName ?: return
            val newCode = if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                info.versionCode
            }
            val newName = info.versionName.orEmpty()
            val installed = runCatching {
                val pi = pm.getPackageInfo(pkg, 0)
                if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt()
                else {
                    @Suppress("DEPRECATION")
                    pi.versionCode
                }
            }.getOrNull()
            val isOwn = pkg == context.packageName
            if (installed == null || newCode > installed || (isOwn && newCode != installed)) {
                offerInstall(
                    path = path,
                    versionCode = newCode,
                    versionName = newName,
                    packageName = pkg,
                    isUpdate = installed != null,
                    sha256 = Crypto.sha256File(file)
                )
            }
        }
    }

    fun clearInstallOffer() {
        _pendingInstall.value = null
    }

    // Files/text handed over from Android's own Share menu (ACTION_SEND).
    private val _sharedUris = MutableStateFlow<List<String>>(emptyList())
    val sharedUris: StateFlow<List<String>> = _sharedUris.asStateFlow()
    private val _sharedText = MutableStateFlow("")
    val sharedText: StateFlow<String> = _sharedText.asStateFlow()

    fun offerSharedUris(uris: List<String>) {
        if (uris.isEmpty()) return
        _sharedUris.value = (_sharedUris.value + uris).distinct()
    }

    fun consumeSharedUris() {
        _sharedUris.value = emptyList()
    }

    fun offerSharedText(text: String) {
        if (text.isNotBlank()) _sharedText.value = text
    }

    fun consumeSharedText() {
        _sharedText.value = ""
    }
}

data class InboxMessage(
    val id: String,
    val peerId: String,
    val peerName: String,
    val text: String,
    val at: Long
)

data class InstallOffer(
    val path: String,
    val versionCode: Int,
    val versionName: String = "",
    val packageName: String = "",
    val isUpdate: Boolean = false,
    val sha256: String? = null
)

data class OutgoingFile(
    val fileId: String,
    val name: String,
    val size: Long,
    val mime: String,
    val uri: String? = null,
    val path: String? = null,
    val sha256: String? = null,
    val relativePath: String? = null,
    /** True when [path] is a cache copy that should be removed after sending. */
    val temporary: Boolean = false
)

/** Selected files and targets on the send screen. */
data class SendDraft(
    val files: List<OutgoingFile> = emptyList(),
    val peerIds: List<String> = emptyList(),
    val groupId: String? = null
)
