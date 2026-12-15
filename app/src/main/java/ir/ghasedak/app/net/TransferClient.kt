package ir.ghasedak.app.net

import android.net.Uri
import ir.ghasedak.app.BuildConfig
import ir.ghasedak.app.core.AcceptedFile
import ir.ghasedak.app.core.ChunkHeader
import ir.ghasedak.app.core.Crypto
import ir.ghasedak.app.core.CryptoBox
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
import kotlin.math.max

sealed class SendResult {
    object Success : SendResult()
    object Declined : SendResult()
    object Unreachable : SendResult()
    data class Failed(val message: String) : SendResult()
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
            val s = Socket()
            s.connect(InetSocketAddress(peer.ip, peer.port), 6000)
            s.tcpNoDelay = true
            s.receiveBufferSize = 1024 * 1024
            s.sendBufferSize = 1024 * 1024
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())

            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = core.token.value,
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            val ackRaw = wire.readRaw() ?: return SendResult.Unreachable
            val ack = runCatching {
                json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            }.getOrNull() ?: return SendResult.Failed("پاسخ نامعتبر")

            if (!ack.ok) {
                return if (ack.reason == "blocked") SendResult.Failed("دستگاه شما مسدود شده است")
                else SendResult.Failed("اتصال تأیید نشد")
            }

            val peerPublic = Crypto.decodePublic(ack.publicKey)
            val salt = Crypto.sha256(
                listOf(core.deviceId, ack.id).sorted().joinToString("|")
            ).toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, peerPublic, salt)
            wire.setBox(CryptoBox(key))
            s.soTimeout = 90_000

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
            if (reply.accepted.isEmpty() && reply.mode != "delta") return SendResult.Declined

            return if (reply.mode == "delta" && update != null) {
                sendDelta(wire, peer, files, update, reply.oldHashes, onProgress)
            } else {
                sendFull(wire, peer, files, reply.accepted, onProgress)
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
        peer: PeerDevice,
        files: List<OutgoingFile>,
        accepted: List<AcceptedFile>,
        onProgress: (String, Long, Long) -> Unit
    ): SendResult {
        for (acc in accepted) {
            val file = files.firstOrNull { it.fileId == acc.fileId } ?: continue
            val meter = Meter(file.size, onProgress)
            openSource(file)?.use { input ->
                skipFully(input, acc.fromOffset)
                meter.start(acc.fromOffset)
                streamChunks(wire, input, file.fileId, acc.fromOffset) { done ->
                    meter.report(file.fileId, done)
                }
            } ?: return SendResult.Failed("فایل پیدا نشد: ${file.name}")

            wire.send(
                Msg.FILE_END,
                json.encodeToString(FileEnd.serializer(), FileEnd(file.fileId, file.sha256))
            )
            val ack = runCatching { wire.receive() }.getOrNull()
            if (ack != null && ack.type == Msg.FILE_ACK) {
                val parsed = runCatching {
                    json.decodeFromString(ir.ghasedak.app.core.FileAck.serializer(), ack.header)
                }.getOrNull()
                if (parsed != null && !parsed.ok) {
                    return SendResult.Failed(parsed.message ?: "دریافت ناقص")
                }
            }
        }
        return SendResult.Success
    }

    private fun sendDelta(
        wire: Wire,
        peer: PeerDevice,
        files: List<OutgoingFile>,
        update: UpdateMeta,
        oldHashes: List<String>,
        onProgress: (String, Long, Long) -> Unit
    ): SendResult {
        val file = files.firstOrNull() ?: return SendResult.Failed("فایل بروزرسانی نیست")
        val source = File(file.path ?: return SendResult.Failed("مسیر نامعتبر"))
        if (!source.exists()) return SendResult.Failed("فایل نسخه پیدا نشد")
        val patch = File(core.context.cacheDir, "patch-${update.channelId}.bin")
        onProgress(file.fileId, 0L, 0L)
        runCatching { Delta.buildPatch(source, oldHashes, patch) }
            .onFailure { return SendResult.Failed("ساخت تفاوت ناموفق") }

        val meter = Meter(patch.length(), onProgress)
        FileInputStream(patch).use { input ->
            meter.start(0L)
            streamChunks(wire, input, file.fileId, 0L) { done -> meter.report(file.fileId, done) }
        }
        wire.send(Msg.FILE_END, json.encodeToString(FileEnd.serializer(), FileEnd(file.fileId, null)))
        runCatching { patch.delete() }
        return SendResult.Success
    }

    private fun streamChunks(
        wire: Wire,
        input: InputStream,
        fileId: String,
        startOffset: Long,
        onChunk: (Long) -> Unit
    ) {
        val buffer = ByteArray(Wire.CHUNK_SIZE)
        var offset = startOffset
        while (true) {
            val n = readFully(input, buffer)
            if (n <= 0) break
            val payload = if (n == buffer.size) buffer else buffer.copyOf(n)
            val header = ChunkHeader(fileId, offset, n)
            wire.send(Msg.CHUNK, json.encodeToString(ChunkHeader.serializer(), header), payload)
            offset += n
            onChunk(offset)
        }
    }

    fun sendText(peer: PeerDevice, text: String): Boolean {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            val s = Socket()
            s.connect(InetSocketAddress(peer.ip, peer.port), 6000)
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())
            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = core.token.value,
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            val ackRaw = wire.readRaw() ?: return false
            val ack = json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            if (!ack.ok) return false
            val salt = Crypto.sha256(listOf(core.deviceId, ack.id).sorted().joinToString("|"))
                .toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, Crypto.decodePublic(ack.publicKey), salt)
            wire.setBox(CryptoBox(key))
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
            if (file.uri != null) core.context.contentResolver.openInputStream(Uri.parse(file.uri))
            else file.path?.let { FileInputStream(File(it)) }
        }.getOrNull()
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (n <= 0) break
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
        private var speed = 0L

        fun start(from: Long) {
            lastAt = System.currentTimeMillis()
            lastBytes = from
        }

        fun report(fileId: String, done: Long) {
            val now = System.currentTimeMillis()
            val dt = now - lastAt
            if (dt >= 400) {
                val delta = max(0L, done - lastBytes)
                speed = (delta * 1000) / dt
                lastAt = now
                lastBytes = done
            }
            sink(fileId, done.coerceAtMost(if (total > 0) total else done), speed)
        }
    }
}
