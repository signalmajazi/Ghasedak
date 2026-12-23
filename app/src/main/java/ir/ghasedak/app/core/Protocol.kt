package ir.ghasedak.app.core

import kotlinx.serialization.Serializable

object Msg {
    const val HELLO = 1
    const val HELLO_ACK = 2
    const val OFFER = 3
    const val OFFER_REPLY = 4
    const val CHUNK = 5
    const val FILE_END = 6
    const val FILE_ACK = 7
    const val TEXT = 8
    const val PING = 9
    const val PONG = 10
    const val BYE = 11
    const val PROGRESS = 12
    /** The other side opened the chat: mark our outgoing messages as read. */
    const val READ = 13
    /** The other side asks us to send a specific file. */
    const val REQUEST = 14
}

@Serializable
data class ReadMsg(val at: Long = 0L, val groupId: String = "")

@Serializable
data class RequestMsg(val text: String = "", val at: Long = 0L)

/** Group invitation encoded inside a QR code. */
@Serializable
data class GroupInvite(
    val id: String,
    val name: String,
    val memberIds: List<String> = emptyList(),
    val ownerId: String = "",
    val ownerName: String = ""
)

@Serializable
data class Hello(
    val v: Int = 1,
    val id: String,
    val name: String,
    val token: String? = null,
    val publicKey: String,
    val versionCode: Int = 0,
    val platform: String = "android",
    val trusted: Boolean = false,
    /** A code probe: never prompt the user, just say yes or no. */
    val probe: Boolean = false,
    /** Port this device listens on, so the other side can call back. */
    val port: Int = 0,
    /** True when this is the "I scanned your code" handshake. */
    val pair: Boolean = false,
    /** How the link was made: "qr", "code", "p2p", "hotspot" or "wifi". */
    val via: String = "",
    /**
     * This device's own short-lived pairing token. The other side stores it
     * after accepting us, so it can call back silently (chat, files) instead
     * of showing a pairing prompt every time. Only trusted after acceptance.
     */
    val replyToken: String = ""
)

@Serializable
data class HelloAck(
    val ok: Boolean,
    val id: String = "",
    val name: String = "",
    val publicKey: String = "",
    val reason: String? = null,
    val versionCode: Int = 0,
    /** Port the answering device listens on. */
    val port: Int = 0,
    /**
     * The answering device's current pairing token, handed over only after it
     * accepted the caller (valid token, trusted key or a tap on "allow").
     */
    val token: String = ""
)

@Serializable
data class FileMeta(
    val fileId: String,
    val name: String,
    val size: Long,
    val mime: String = "",
    val sha256: String? = null,
    val relativePath: String? = null
)

@Serializable
data class UpdateMeta(
    val channelId: String,
    val channelName: String,
    val versionCode: Int,
    val versionName: String,
    val changelog: String = "",
    val packageName: String = "",
    val blockSize: Int = 32768,
    val isAppUpdate: Boolean = false,
    val sha256: String = ""
)

@Serializable
data class Offer(
    val transferId: String,
    val files: List<FileMeta>,
    val kind: String = "file",
    val groupId: String? = null,
    val groupName: String? = null,
    val update: UpdateMeta? = null,
    /** The sender could not use a delta patch and asks for the whole file. */
    val noDelta: Boolean = false
)

@Serializable
data class AcceptedFile(val fileId: String, val fromOffset: Long = 0L)

@Serializable
data class OfferReply(
    val accepted: List<AcceptedFile> = emptyList(),
    val mode: String = "full",
    val oldHashes: List<String> = emptyList(),
    val reason: String? = null
)

@Serializable
data class ChunkHeader(val fileId: String, val offset: Long, val length: Int)

@Serializable
data class FileEnd(val fileId: String, val sha256: String? = null)

@Serializable
data class FileAck(val fileId: String, val ok: Boolean, val message: String? = null)

@Serializable
data class TextMsg(
    val text: String,
    val sentAt: Long = 0L,
    /** Non-blank when this message belongs to a group conversation. */
    val groupId: String = "",
    val groupName: String = "",
    /** Id of the original sender (same as the sending device for direct chats). */
    val senderId: String = "",
    val senderName: String = "",
    /** Id of the device that first sent it, used to stop forwarding loops. */
    val originId: String = "",
    /** Group member ids the sender knows about, so every member can reply to all. */
    val members: List<String> = emptyList(),
    /** Unique message id shared by every copy (receiver de-duplicates with it). */
    val msgId: String = "",
    /** Id of the message this one answers (quote/reply). */
    val replyTo: String = "",
    /** Short preview of the quoted message shown above the reply. */
    val replyText: String = ""
)

@Serializable
data class Bye(val reason: String = "")

@Serializable
data class ProgressMsg(val fileId: String, val bytesDone: Long)

/** Payload encoded inside a QR code. */
@Serializable
data class QrPayload(
    val v: Int = 1,
    val id: String,
    val name: String,
    val ip: String,
    val port: Int,
    val token: String,
    val fp: String = "",
    val versionCode: Int = 0,
    /** Every address this device can be reached at, best first. */
    val ips: List<String> = emptyList(),
    /** Wi-Fi Direct device address, so a phone on mobile data can join directly. */
    val p2p: String = "",
    /** Wi-Fi Direct device name, used when the address is randomised by the system. */
    val pn: String = "",
    /** Temporary hotspot (backup link) name and password. */
    val hs: String = "",
    val hp: String = "",
    /** Hotspot security: "wpa2", "wpa3" or "open". */
    val hz: String = "",
    /** Which direct link the other phone is actually offering: "p2p" or "hs". */
    val link: String = ""
)
