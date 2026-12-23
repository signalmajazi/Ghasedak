package ir.ghasedak.app.data

import kotlinx.serialization.Serializable

@Serializable
enum class Direction { OUT, IN }

@Serializable
enum class TransferStatus { QUEUED, WAITING_PEER, ACTIVE, DONE, FAILED, PAUSED, DECLINED }

@Serializable
data class TransferItem(
    val id: String,
    val direction: Direction,
    val fileName: String,
    val size: Long,
    val bytesDone: Long = 0L,
    val status: TransferStatus = TransferStatus.QUEUED,
    val peerId: String = "",
    val peerName: String = "",
    val speed: Long = 0L,
    val createdAt: Long = 0L,
    val finishedAt: Long = 0L,
    val error: String? = null,
    val localPath: String? = null,
    val contentUri: String? = null,
    val groupId: String? = null,
    val groupName: String? = null,
    val mime: String = "",
    val sha256: String? = null,
    val kind: String = "file",
    val channelId: String? = null
) {
    val progress: Float
        get() = if (size <= 0) 0f else (bytesDone.toFloat() / size).coerceIn(0f, 1f)

    val isFinished: Boolean
        get() = status == TransferStatus.DONE || status == TransferStatus.FAILED ||
            status == TransferStatus.DECLINED
}

@Serializable
data class PeerDevice(
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val versionCode: Int = 0,
    val hidden: Boolean = false,
    val lastSeen: Long = 0L,
    val trusted: Boolean = false,
    val fingerprint: String = "",
    val platform: String = "android",
    /** Secret learned from a scanned QR or a typed pairing code. */
    val pairToken: String = "",
    /** Other addresses this device may answer on (QR carries several). */
    val altIps: List<String> = emptyList()
) {
    /** Every address to try, primary first. */
    fun addresses(): List<String> =
        (listOf(ip) + altIps).filter { it.isNotBlank() && it != "0.0.0.0" }.distinct()
}

/** A device asked us for a file (shown in its chat with a pick button). */
data class FileRequest(
    val id: String,
    val peerId: String,
    val peerName: String,
    val text: String,
    val at: Long = System.currentTimeMillis()
)

@Serializable
data class Group(
    val id: String,
    val name: String,
    val memberIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
    val accent: Int = 0
)

@Serializable
data class ChannelVersion(
    val versionCode: Int,
    val versionName: String,
    val fileName: String,
    val size: Long,
    val sha256: String,
    val changelog: String = "",
    val path: String,
    val createdAt: Long = 0L
)

@Serializable
data class Channel(
    val id: String,
    val name: String,
    val description: String = "",
    val packageName: String = "",
    val versions: List<ChannelVersion> = emptyList(),
    val updatedAt: Long = 0L
) {
    val latest: ChannelVersion? get() = versions.maxByOrNull { it.versionCode }
}

@Serializable
data class TrustedPeer(
    val id: String,
    val name: String,
    val publicKey: String,
    val addedAt: Long = 0L
)

@Serializable
data class AppSettings(
    val deviceName: String = "",
    val privateMode: Boolean = false,
    val autoAcceptTrusted: Boolean = true,
    val themeMode: Int = 0, // 0 system, 1 light, 2 dark
    val fontScale: Float = 1f,
    val saveFolderUri: String? = null,
    val autoClearDays: Int = 0,
    val port: Int = 8787,
    val receiveNotifications: Boolean = true,
    val saveToMediaStore: Boolean = true,
    /** Keep Wi-Fi Direct discovery running while the app is open (no group is created). */
    val autoDirectLink: Boolean = true,
    /** User-chosen nicknames for known devices (peer id -> name). */
    val nicknames: Map<String, String> = emptyMap(),
    /** Last device we were linked with, used to reconnect automatically. */
    val lastPeerId: String = ""
)

@Serializable
data class ChatMessage(
    val id: String,
    val peerId: String,
    val peerName: String = "",
    val fromMe: Boolean = false,
    val text: String = "",
    val at: Long = 0L,
    /** Outgoing text that could not be delivered (shown as "ارسال نشد"). */
    val failed: Boolean = false,
    /** The other side confirmed it saw this outgoing message. */
    val read: Boolean = false,
    /** Outgoing text that is still on its way (shown as "در حال ارسال…"). */
    val sending: Boolean = false,
    /** Group chat: the group this message belongs to. Empty for direct chats. */
    val groupId: String = "",
    /** Group chat: who wrote it (for incoming bubbles). */
    val senderId: String = "",
    val senderName: String = "",
    /** Receiver-side id of the same message, used to drop relayed duplicates. */
    val remoteId: String = "",
    /** Id of the message this one answers (quote/reply). */
    val replyTo: String = "",
    /** Short preview of the quoted message shown above the reply. */
    val replyText: String = ""
)

@Serializable
data class PersistedState(
    val groups: List<Group> = emptyList(),
    val channels: List<Channel> = emptyList(),
    val trusted: List<TrustedPeer> = emptyList(),
    val knownPeers: List<PeerDevice> = emptyList(),
    val blocked: List<String> = emptyList(),
    val history: List<TransferItem> = emptyList(),
    val chat: List<ChatMessage> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val deviceId: String = "",
    val deviceName: String = "",
    val privateKey: String = "",
    val publicKey: String = ""
)
