package ir.ghasedak.app.net

import android.content.Context
import android.net.wifi.WifiManager
import ir.ghasedak.app.data.PeerDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

@Serializable
data class DiscoveryPacket(
    val id: String,
    val name: String,
    val port: Int,
    val fp: String = "",
    val vc: Int = 0,
    val hidden: Boolean = false
)

/**
 * Zero-configuration peer discovery on the local network.
 *
 * Every device periodically broadcasts a small UDP packet on the discovery
 * port and listens for the same packets from others. No internet, no router
 * configuration, no DNS.
 */
class Discovery(
    private val context: Context,
    private val localId: String,
    private val packetProvider: () -> DiscoveryPacket,
    private val codeProvider: () -> String = { "" },
    private val port: Int = DISCOVERY_PORT
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _peers = MutableStateFlow<Map<String, PeerDevice>>(emptyMap())
    val peers: StateFlow<Map<String, PeerDevice>> = _peers

    var onPeerAppeared: ((PeerDevice) -> Unit)? = null
    var onPeerDisappeared: ((String) -> Unit)? = null

    private var socket: DatagramSocket? = null
    private var receiveJob: Job? = null
    private var announceJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun start(scope: CoroutineScope) {
        if (socket != null) return
        try {
            val lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createMulticastLock("ghasedak-discovery")
            lock?.setReferenceCounted(false)
            lock?.acquire()
            multicastLock = lock

            val s = DatagramSocket(null)
            s.reuseAddress = true
            s.broadcast = true
            s.bind(InetSocketAddress(port))
            s.soTimeout = 2000
            socket = s
        } catch (e: Exception) {
            socket = null
            return
        }

        receiveJob = scope.launch(Dispatchers.IO) {
            val buffer = ByteArray(2048)
            while (isActive) {
                val s = socket ?: break
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    s.receive(packet)
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    handlePacket(text, packet.address.hostAddress ?: continue)
                } catch (_: SocketTimeoutException) {
                } catch (_: Exception) {
                    delay(200)
                }
            }
        }

        announceJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                announce()
                delay(2500)
                prune()
            }
        }
    }

    private fun handlePacket(text: String, ip: String) {
        if (text.startsWith(CODE_PREFIX)) {
            val wanted = text.removePrefix(CODE_PREFIX).trim()
            if (wanted.isNotEmpty() && wanted == codeProvider()) {
                // Answer directly to the asker so the pairing code alone is enough.
                val s = socket ?: return
                val payload = runCatching {
                    json.encodeToString(DiscoveryPacket.serializer(), packetProvider())
                        .toByteArray(Charsets.UTF_8)
                }.getOrNull() ?: return
                runCatching {
                    s.send(DatagramPacket(payload, payload.size, java.net.InetAddress.getByName(ip), port))
                }
            }
            return
        }
        val pkt = runCatching { json.decodeFromString(DiscoveryPacket.serializer(), text) }.getOrNull() ?: return
        if (pkt.id == localId) return
        if (pkt.hidden) return
        val now = System.currentTimeMillis()
        val existing = _peers.value[pkt.id]
        val peer = PeerDevice(
            id = pkt.id,
            name = pkt.name,
            ip = ip,
            port = pkt.port,
            versionCode = pkt.vc,
            lastSeen = now,
            fingerprint = pkt.fp
        )
        val map = _peers.value.toMutableMap()
        map[pkt.id] = peer
        _peers.value = map
        if (existing == null) onPeerAppeared?.invoke(peer)
    }

    private fun announce() {
        val s = socket ?: return
        val payload = runCatching {
            json.encodeToString(DiscoveryPacket.serializer(), packetProvider()).toByteArray(Charsets.UTF_8)
        }.getOrNull() ?: return
        for (target in Net.broadcastTargets()) {
            runCatching {
                s.send(DatagramPacket(payload, payload.size, target, port))
            }
        }
    }

    private fun prune() {
        val cutoff = System.currentTimeMillis() - 12000
        val current = _peers.value
        val stale = current.filterValues { it.lastSeen < cutoff }
        if (stale.isEmpty()) return
        _peers.value = current - stale.keys
        stale.keys.forEach { onPeerDisappeared?.invoke(it) }
    }

    /** Register a peer that we learned about through a QR code or manual IP. */
    fun inject(peer: PeerDevice) {
        val map = _peers.value.toMutableMap()
        map[peer.id] = peer.copy(lastSeen = System.currentTimeMillis())
        _peers.value = map
    }

    /** Ask the whole network "who owns this pairing code?" */
    fun requestByCode(code: String) {
        val s = socket ?: return
        val payload = (CODE_PREFIX + code).toByteArray(Charsets.UTF_8)
        for (target in Net.broadcastTargets()) {
            runCatching { s.send(DatagramPacket(payload, payload.size, target, port)) }
        }
    }

    fun stop() {
        receiveJob?.cancel()
        announceJob?.cancel()
        receiveJob = null
        announceJob = null
        runCatching { socket?.close() }
        socket = null
        runCatching { multicastLock?.release() }
        multicastLock = null
        _peers.value = emptyMap()
    }

    companion object {
        const val DISCOVERY_PORT = 8788
        private const val CODE_PREFIX = "GHASEDAK-CODE:"
    }
}
