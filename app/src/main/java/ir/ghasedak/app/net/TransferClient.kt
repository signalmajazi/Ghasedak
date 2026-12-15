package ir.ghasedak.app.net

import android.net.Uri
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.AcceptedFile
import ir.ghasedak.app.core.ChunkHeader
import ir.ghasedak.app.core.Crypto
import ir.ghasedak.app.core.CryptoBox
import ir.ghasedak.app.core.FileAck
import ir.ghasedak.app.core.FileEnd
import ir.ghasedak.app.core.FileMeta
import ir.ghasedak.app.core.Hello
import ir.ghasedak.app.core.HelloAck
import ir.ghasedak.app.core.Msg
import ir.ghasedak.app.core.Offer
import ir.ghasedak.app.core.OfferReply
import ir.ghasedak.app.core.TextMsg
import ir.ghasedak.app.core.UpdateMeta
import ir.ghasedak.app.core.Wire
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.OutgoingFile
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.transfer.Delta
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import kotlin.math.max

sealed class SendResult {
    object Success : SendResult()
    object Declined : SendResult()
    object Unreachable : SendResult()
    data class Failed(val message: String, val retryable: Boolean = true) : SendResult()
}

class TransferClient(private val core: Core) {

    private val json = core.json

    suspend fun send(
        peer: PeerDevice,
        files: List<OutgoingFile>,
        kind: String,
        update: UpdateMeta?,
        groupId: String?,
        groupName: String?,
        onProgress: (fileId: String, done: Long, speed: Long) -> Unit
    ): SendResult {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.ip.isBlank() || peer.port <= 0) return SendResult.Unreachable
            val s = Socket()
            s.connect(InetSocketAddress(peer.ip, peer.port), CONNECT_TIMEOUT_MS)
            s.tcpNoDelay = true
            s.receiveBufferSize = 1024 * 1024
            s.sendBufferSize = 1024 * 1024
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())

            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = peer.pairToken.ifBlank { core.token.value },
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            val ackRaw = wire.readRaw() ?: return SendResult.Unreachable
            if (ackRaw.size > MAX_ACK_BYTES) return SendResult.Failed("پاسخ نامعتبر")
            val ack = runCatching {
                json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            }.getOrNull() ?: return SendResult.Failed("پاسخ نامعتبر")

            if (!ack.ok) {
                return when (ack.reason) {
                    "blocked" -> SendResult.Failed("دستگاه شما مسدود شده است", retryable = false)
                    "pairing" -> SendResult.Failed("دستگاه مقابل اجازهٔ اتصال نداد", retryable = false)
                    else -> SendResult.Failed("اتصال تأیید نشد", retryable = false)
                }
            }
            if (ack.publicKey.isBlank()) return SendResult.Failed("پاسخ نامعتبر")
            // The peer accepted us, so it is safe to remember it for the
            // return direction too.
            core.trustPeer(ack.id, ack.name, ack.publicKey)

            val peerPublic = Crypto.decodePublic(ack.publicKey)
            val salt = Crypto.sha256(
                listOf(core.deviceId, ack.id).sorted().joinToString("|")
            ).toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, peerPublic, salt)
            wire.setBox(CryptoBox(key))
            s.soTimeout = READ_TIMEOUT_MS

            val metas = files.map {
                FileMeta(it.fileId, it.name, it.size, it.mime, it.sha256, it.relativePath)
            }
            val offer = Offer(
                transferId = java.util.UUID.randomUUID().toString().take(12),
                files = metas,
                kind = kind,
                groupId = groupId,
                groupName = groupName,
                update = update
            )
            wire.send(Msg.OFFER, json.encodeToString(Offer.serializer(), offer))

            val replyFrame = wire.receive() ?: return SendResult.Failed("ارتباط قطع شد")
            val reply = runCatching {
                json.decodeFromString(OfferReply.serializer(), replyFrame.header)
            }.getOrNull() ?: return SendResult.Failed("پاسخ نامعتبر")
            if (reply.mode != "delta" && reply.accepted.isEmpty()) return SendResult.Declined

            return if (reply.mode == "delta" && update != null) {
                sendDelta(wire, files, update, reply.oldHashes, onProgress)
            } else {
                sendFull(wire, files, reply.accepted, onProgress)
            }
        } catch (e: Exception) {
            return if (socket?.isConnected != true) SendResult.Unreachable
            else SendResult.Failed(e.message ?: "خطای شبکه")
        } finally {
            runCatching { wire?.send(Msg.BYE, "{}") }
            runCatching { wire?.close() }
            runCatching { socket?.close() }
        }
    }

    private fun sendFull(
        wire: Wire,
        files: List<OutgoingFile>,
        accepted: List<AcceptedFile>,
        onProgress: (String, Long, Long) -> Unit
    ): SendResult {
        for (acc in accepted) {
            val file = files.firstOrNull { it.fileId == acc.fileId } ?: continue
            val start = acc.fromOffset.coerceIn(0L, file.size)
            val meter = Meter(file.size, onProgress)
            val digest = MessageDigest.getInstance("SHA-256")
            val input = openSource(file) ?: return SendResult.Failed("فایل پیدا نشد: ${file.name}")
            input.use { stream ->
                skipFully(stream, start, digest)
                meter.start(start)
                streamChunks(wire, stream, file.fileId, start, digest) { done ->
                    meter.report(file.fileId, done)
                }
            }
            // The digest covers the whole file, including the part the receiver
            // already had, so a resumed transfer is verified end to end too.
            val sha = Crypto.hexOf(digest.digest())
            wire.send(Msg.FILE_END, json.encodeToString(FileEnd.serializer(), FileEnd(file.fileId, sha)))
            // Only a positive acknowledgement from the receiver counts as sent.
            // A dropped connection before this point used to be reported as
            // success, which left the sender believing the file had arrived.
            val error = awaitFileAck(wire, file.fileId)
            if (error != null) return SendResult.Failed(error)
        }
        return SendResult.Success
    }

    /** Waits for the receiver's FILE_ACK; returns null only when it said ok. */
    private fun awaitFileAck(wire: Wire, fileId: String): String? {
        val ack = try {
            wire.receive()
        } catch (_: Exception) {
            return "ارتباط قطع شد"
        } ?: return "ارتباط پیش از تأیید دریافت قطع شد"
        if (ack.type != Msg.FILE_ACK) return "پاسخ نامعتبر"
        val parsed = runCatching {
            json.decodeFromString(FileAck.serializer(), ack.header)
        }.getOrNull() ?: return "پاسخ نامعتبر"
        if (parsed.fileId != fileId) return "پاسخ نامعتبر"
        if (!parsed.ok) {
            return when (parsed.message) {
                "checksum mismatch" -> "در گوشی مقابل فایل خراب شد"
                "checksum" -> "در گوشی مقابل فایل خراب شد"
                "storage" -> "گوشی مقابل نتوانست فایل را ذخیره کند"
                null -> "دریافت ناقص"
                else -> parsed.message
            }
        }
        return null
    }

    private fun sendDelta(
        wire: Wire,
        files: List<OutgoingFile>,
        update: UpdateMeta,
        oldHashes: List<String>,
        onProgress: (String, Long, Long) -> Unit
    ): SendResult {
        val file = files.firstOrNull() ?: return SendResult.Failed("فایل بروزرسانی نیست")
        val source = File(file.path ?: return SendResult.Failed("مسیر نامعتبر"))
        if (!source.exists()) return SendResult.Failed("فایل نسخه پیدا نشد")
        val patch = File(core.context.cacheDir, "patch-${core.safeId(update.channelId)}.bin")
        onProgress(file.fileId, 0L, 0L)
        runCatching { Delta.buildPatch(source, oldHashes, patch) }
            .onFailure { return SendResult.Failed("ساخت تفاوت ناموفق") }

        val meter = Meter(patch.length(), onProgress)
        FileInputStream(patch).use { input ->
            meter.start(0L)
            streamChunks(wire, input, file.fileId, 0L, null) { done -> meter.report(file.fileId, done) }
        }
        wire.send(Msg.FILE_END, json.encodeToString(FileEnd.serializer(), FileEnd(file.fileId, null)))
        val error = awaitFileAck(wire, file.fileId)
        runCatching { patch.delete() }
        if (error != null) return SendResult.Failed(error)
        return SendResult.Success
    }

    private fun streamChunks(
        wire: Wire,
        input: InputStream,
        fileId: String,
        startOffset: Long,
        digest: MessageDigest?,
        onChunk: (Long) -> Unit
    ) {
        val buffer = ByteArray(Wire.CHUNK_SIZE)
        var offset = startOffset
        while (true) {
            val n = readFully(input, buffer)
            if (n <= 0) break
            digest?.update(buffer, 0, n)
            val header = ChunkHeader(fileId, offset, n)
            wire.send(Msg.CHUNK, json.encodeToString(ChunkHeader.serializer(), header), buffer, 0, n)
            offset += n
            onChunk(offset)
        }
    }

    /**
     * Blocking handshake that only asks "is this token accepted?".
     * The peer answers quietly, so probing every nearby device does not
     * bother anyone with a pairing prompt.
     */
    fun probe(peer: PeerDevice, token: String): Boolean {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.ip.isBlank() || peer.port <= 0) return false
            val s = Socket()
            s.connect(InetSocketAddress(peer.ip, peer.port), PROBE_TIMEOUT_MS)
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())
            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = token,
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE,
                probe = true
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            val ackRaw = wire.readRaw() ?: return false
            if (ackRaw.size > MAX_ACK_BYTES) return false
            val ack = runCatching {
                json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            }.getOrNull() ?: return false
            if (!ack.ok || ack.publicKey.isBlank()) return false
            core.trustPeer(ack.id, ack.name, ack.publicKey)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { wire?.close() }
            runCatching { socket?.close() }
        }
    }

    fun sendText(peer: PeerDevice, text: String): Boolean {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.ip.isBlank() || peer.port <= 0) return false
            val s = Socket()
            s.connect(InetSocketAddress(peer.ip, peer.port), CONNECT_TIMEOUT_MS)
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())
            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = peer.pairToken.ifBlank { core.token.value },
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            val ackRaw = wire.readRaw() ?: return false
            if (ackRaw.size > MAX_ACK_BYTES) return false
            val ack = json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            if (!ack.ok || ack.publicKey.isBlank()) return false
            core.trustPeer(ack.id, ack.name, ack.publicKey)
            val salt = Crypto.sha256(listOf(core.deviceId, ack.id).sorted().joinToString("|"))
                .toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, Crypto.decodePublic(ack.publicKey), salt)
            wire.setBox(CryptoBox(key))
            s.soTimeout = READ_TIMEOUT_MS
            wire.send(
                Msg.TEXT,
                json.encodeToString(TextMsg.serializer(), TextMsg(text, System.currentTimeMillis()))
            )
            runCatching { wire.receive() }
            return true
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { wire?.close() }
            runCatching { socket?.close() }
        }
    }

    private fun openSource(file: OutgoingFile): InputStream? {
        return runCatching {
            if (file.temporary && file.path != null) FileInputStream(File(file.path))
            else if (file.uri != null) core.context.contentResolver.openInputStream(Uri.parse(file.uri))
            else file.path?.let { FileInputStream(File(it)) }
        }.getOrNull()
    }

    private fun skipFully(input: InputStream, count: Long, digest: MessageDigest?) {
        var left = count
        val buf = ByteArray(128 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n <= 0) break
            digest?.update(buf, 0, n)
            left -= n
        }
    }

    private fun readFully(input: InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    /** Turns a monotonically growing byte counter into a live speed figure. */
    private class Meter(
        private val total: Long,
        private val sink: (String, Long, Long) -> Unit
    ) {
        private var lastAt = 0L
        private var lastBytes = 0L
        private var lastEmit = 0L
        private var speed = 0L

        fun start(from: Long) {
            lastAt = System.currentTimeMillis()
            lastEmit = lastAt
            lastBytes = from
        }

        fun report(fileId: String, done: Long) {
            val now = System.currentTimeMillis()
            val dt = now - lastAt
            if (lastAt > 0L && dt >= 300) {
                val delta = max(0L, done - lastBytes)
                speed = (delta * 1000) / dt
                lastAt = now
                lastBytes = done
            }
            // One UI update per ~120 ms is plenty; a chunk per update would
            // rebuild the transfer list dozens of times a second.
            if (now - lastEmit < 120 && done < total) return
            lastEmit = now
            sink(fileId, done.coerceAtMost(if (total > 0) total else done), speed)
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 6000
        private const val PROBE_TIMEOUT_MS = 2500
        private const val READ_TIMEOUT_MS = 120_000
        private const val MAX_ACK_BYTES = 64 * 1024
    }
}
