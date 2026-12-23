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
import ir.ghasedak.app.core.ReadMsg
import ir.ghasedak.app.core.RequestMsg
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
import java.net.SocketTimeoutException
import java.security.MessageDigest
import kotlin.math.max

/** Outcome of sending one chat text: never swallowed, always reported. */
enum class TextSendResult { FAILED, SENT, READ }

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
        val first = sendOnce(peer, files, kind, update, groupId, groupName, onProgress, allowDelta = true)
        // The receiver asked for just the changed blocks, but the patch did
        // not apply (its saved older version was replaced or damaged). Send
        // the whole file once so the update still arrives and installs.
        if (update != null && first is SendResult.Failed && first.message == PATCH_FAILED) {
            return sendOnce(peer, files, kind, update, groupId, groupName, onProgress, allowDelta = false)
        }
        return first
    }

    private suspend fun sendOnce(
        peer: PeerDevice,
        files: List<OutgoingFile>,
        kind: String,
        update: UpdateMeta?,
        groupId: String?,
        groupName: String?,
        onProgress: (fileId: String, done: Long, speed: Long) -> Unit,
        allowDelta: Boolean
    ): SendResult {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.addresses().isEmpty() || peer.port <= 0) return SendResult.Unreachable
            val s = openSocket(peer, CONNECT_TIMEOUT_MS) ?: return SendResult.Unreachable
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())

            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = peer.pairToken.ifBlank { core.token.value },
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE,
                port = core.port,
                replyToken = core.token.value
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            // The other person may need to tap "allow" before answering.
            s.soTimeout = PAIRING_TIMEOUT_MS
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
            // The peer accepted us, so remember its real address and server
            // port: that is what makes sending back to us work later.
            core.rememberPeerAddress(
                id = ack.id,
                name = ack.name,
                publicKey = ack.publicKey,
                ip = s.inetAddress?.hostAddress ?: peer.ip,
                port = ack.port.takeIf { it in 1024..65535 } ?: peer.port,
                versionCode = ack.versionCode,
                pairToken = ack.token
            )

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
                update = update,
                noDelta = !allowDelta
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
            else when (e) {
                is SocketTimeoutException -> SendResult.Failed(
                    "دستگاه مقابل پاسخ نداد؛ برنامهٔ قاصدک را روی آن باز کن و دوباره بفرست"
                )
                else -> SendResult.Failed(e.message ?: "خطای شبکه")
            }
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
     * Tries every known address of the peer and returns the first socket that
     * connects. A scanned QR may carry several addresses (Wi-Fi, hotspot,
     * Wi-Fi Direct); only one of them is reachable from here.
     */
    private fun openSocket(peer: PeerDevice, timeoutMs: Int): Socket? {
        for (address in peer.addresses()) {
            val candidate = Net.newSocket(address)
            try {
                candidate.connect(InetSocketAddress(address, peer.port), timeoutMs)
                candidate.tcpNoDelay = true
                candidate.receiveBufferSize = 1024 * 1024
                candidate.sendBufferSize = 1024 * 1024
                return candidate
            } catch (_: Exception) {
                runCatching { candidate.close() }
            }
        }
        return null
    }

    /**
     * Called right after a Wi-Fi Direct group forms, when this phone is the
     * client (not the group owner). Walks the ports Ghasedak listens on at the
     * group owner's address, says hello with our own listening port, and
     * returns the owner as a peer. The owner gets a normal pairing prompt
     * (or answers silently when the two phones already trust each other).
     */
    fun register(ownerIp: String, myPort: Int, token: String = "", onDeclined: () -> Unit = {}): PeerDevice? {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (ownerIp.isBlank()) return null
            var opened: Socket? = null
            var connectedPort = 0
            for (p in SERVER_PORT_FIRST..SERVER_PORT_LAST) {
                val candidate = Net.newSocket(ownerIp)
                try {
                    candidate.connect(InetSocketAddress(ownerIp, p), REGISTER_CONNECT_TIMEOUT_MS)
                    opened = candidate
                    connectedPort = p
                    break
                } catch (_: Exception) {
                    runCatching { candidate.close() }
                }
            }
            val s = opened ?: return null
            socket = s
            s.tcpNoDelay = true
            s.receiveBufferSize = 1024 * 1024
            s.sendBufferSize = 1024 * 1024
            wire = Wire(s.getInputStream(), s.getOutputStream())

            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                // Only the token from the scanned code (the owner's) can skip
                // its prompt. Sending our own token here was meaningless and
                // could even match a third phone by accident.
                token = token,
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE,
                port = myPort,
                pair = true,
                via = "p2p",
                replyToken = core.token.value
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            s.soTimeout = PAIRING_TIMEOUT_MS
            val ackRaw = wire.readRaw() ?: return null
            if (ackRaw.size > MAX_ACK_BYTES) return null
            val ack = runCatching {
                json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            }.getOrNull() ?: return null
            if (!ack.ok) {
                // The other phone answered no (its user declined the prompt):
                // tell the caller so it stops retrying instead of nagging.
                // "pending" only means the prompt is still open: keep waiting.
                if (ack.reason == "pairing") runCatching { onDeclined() }
                return null
            }
            if (ack.publicKey.isBlank() || ack.id.isBlank()) return null

            val serverPort = ack.port.takeIf { it in 1024..65535 } ?: connectedPort
            val salt = Crypto.sha256(
                listOf(core.deviceId, ack.id).sorted().joinToString("|")
            ).toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(
                core.keyPair.private,
                Crypto.decodePublic(ack.publicKey),
                salt
            )
            wire.setBox(CryptoBox(key))
            runCatching { wire.send(Msg.BYE, "{}") }
            core.rememberPeerAddress(
                id = ack.id,
                name = ack.name,
                publicKey = ack.publicKey,
                ip = ownerIp,
                port = serverPort,
                versionCode = ack.versionCode,
                pairToken = ack.token
            )
            return PeerDevice(
                id = ack.id,
                name = ack.name,
                ip = ownerIp,
                port = serverPort,
                versionCode = ack.versionCode,
                lastSeen = System.currentTimeMillis(),
                trusted = true,
                fingerprint = Crypto.fingerprint(ack.publicKey),
                pairToken = ack.token.ifBlank { token }
            )
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { wire?.close() }
            runCatching { socket?.close() }
        }
    }

    /**
     * The "I scanned your QR code" connection. Calls the scanned device on its
     * advertised addresses and completes the encrypted hello with the token
     * that was inside the QR code, so the other phone recognises the scan and
     * shows "connected" without asking anything. Returns the peer with the
     * address/port it really answered on, or null when unreachable.
     */
    fun handshake(peer: PeerDevice, token: String, via: String = "qr"): PeerDevice? {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.addresses().isEmpty() || peer.port <= 0) return null
            val s = openSocket(peer, CONNECT_TIMEOUT_MS) ?: return null
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())
            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = token.ifBlank { peer.pairToken.ifBlank { core.token.value } },
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE,
                port = core.port,
                pair = true,
                via = via,
                replyToken = core.token.value
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            s.soTimeout = PAIRING_TIMEOUT_MS
            val ackRaw = wire.readRaw() ?: return null
            if (ackRaw.size > MAX_ACK_BYTES) return null
            val ack = runCatching {
                json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            }.getOrNull() ?: return null
            if (!ack.ok || ack.publicKey.isBlank() || ack.id.isBlank()) return null

            val serverPort = ack.port.takeIf { it in 1024..65535 } ?: peer.port
            val ip = s.inetAddress?.hostAddress ?: peer.ip
            val salt = Crypto.sha256(
                listOf(core.deviceId, ack.id).sorted().joinToString("|")
            ).toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(
                core.keyPair.private,
                Crypto.decodePublic(ack.publicKey),
                salt
            )
            wire.setBox(CryptoBox(key))
            runCatching { wire.send(Msg.BYE, "{}") }
            core.rememberPeerAddress(
                id = ack.id,
                name = ack.name,
                publicKey = ack.publicKey,
                ip = ip,
                port = serverPort,
                versionCode = ack.versionCode,
                pairToken = ack.token
            )
            return PeerDevice(
                id = ack.id,
                name = ack.name,
                ip = ip,
                port = serverPort,
                versionCode = ack.versionCode,
                lastSeen = System.currentTimeMillis(),
                trusted = true,
                fingerprint = Crypto.fingerprint(ack.publicKey),
                pairToken = ack.token.ifBlank { token.ifBlank { peer.pairToken } },
                altIps = (peer.altIps + listOfNotNull(peer.ip))
                    .filter { it.isNotBlank() && it != "0.0.0.0" && it != ip }
                    .distinct()
            )
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { wire?.close() }
            runCatching { socket?.close() }
        }
    }

    /**
     * Blocking handshake that asks "is this code yours?". The peer answers
     * quietly, so trying every nearby device does not bother anyone with a
     * pairing prompt. Returns the answering device (with the address and
     * port it really answered on) or null.
     */
    fun probe(peer: PeerDevice, token: String): PeerDevice? {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.addresses().isEmpty() || peer.port <= 0) return null
            // Address-only probes come from the subnet sweep: hundreds of hosts
            // are tried, so each one must fail fast.
            val quick = peer.id.isBlank()
            val s = openSocket(peer, if (quick) QUICK_PROBE_CONNECT_MS else PROBE_TIMEOUT_MS) ?: return null
            socket = s
            s.soTimeout = if (quick) QUICK_PROBE_READ_MS else PROBE_TIMEOUT_MS
            wire = Wire(s.getInputStream(), s.getOutputStream())
            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = token,
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE,
                probe = true,
                port = core.port,
                pair = true,
                via = "code",
                replyToken = core.token.value
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            val ackRaw = wire.readRaw() ?: return null
            if (ackRaw.size > MAX_ACK_BYTES) return null
            val ack = runCatching {
                json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            }.getOrNull() ?: return null
            if (!ack.ok || ack.publicKey.isBlank() || ack.id.isBlank()) return null
            val ip = s.inetAddress?.hostAddress ?: peer.ip
            val serverPort = ack.port.takeIf { it in 1024..65535 } ?: peer.port
            core.rememberPeerAddress(
                id = ack.id,
                name = ack.name,
                publicKey = ack.publicKey,
                ip = ip,
                port = serverPort,
                versionCode = ack.versionCode,
                pairToken = ack.token
            )
            return PeerDevice(
                id = ack.id,
                name = ack.name,
                ip = ip,
                port = serverPort,
                versionCode = ack.versionCode,
                lastSeen = System.currentTimeMillis(),
                trusted = true,
                fingerprint = Crypto.fingerprint(ack.publicKey),
                pairToken = ack.token.ifBlank { token }
            )
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { wire?.close() }
            runCatching { socket?.close() }
        }
    }

    /** Opens the paired, encrypted channel used for short control messages. */
    private fun connectBoxed(peer: PeerDevice): Pair<Socket, Wire>? {
        var socket: Socket? = null
        var wire: Wire? = null
        try {
            if (peer.addresses().isEmpty() || peer.port <= 0) return null
            val s = openSocket(peer, CONNECT_TIMEOUT_MS) ?: return null
            socket = s
            wire = Wire(s.getInputStream(), s.getOutputStream())
            val hello = Hello(
                id = core.deviceId,
                name = core.deviceName,
                token = peer.pairToken.ifBlank { core.token.value },
                publicKey = core.publicKeyB64,
                versionCode = BuildConfig.VERSION_CODE,
                port = core.port,
                replyToken = core.token.value
            )
            wire.writeRaw(json.encodeToString(Hello.serializer(), hello).toByteArray(Charsets.UTF_8))
            s.soTimeout = PAIRING_TIMEOUT_MS
            val ackRaw = wire.readRaw() ?: return null
            if (ackRaw.size > MAX_ACK_BYTES) return null
            val ack = json.decodeFromString(HelloAck.serializer(), String(ackRaw, Charsets.UTF_8))
            if (!ack.ok || ack.publicKey.isBlank()) return null
            core.rememberPeerAddress(
                id = ack.id,
                name = ack.name,
                publicKey = ack.publicKey,
                ip = s.inetAddress?.hostAddress ?: peer.ip,
                port = ack.port.takeIf { it in 1024..65535 } ?: peer.port,
                versionCode = ack.versionCode,
                pairToken = ack.token
            )
            val salt = Crypto.sha256(listOf(core.deviceId, ack.id).sorted().joinToString("|"))
                .toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, Crypto.decodePublic(ack.publicKey), salt)
            wire.setBox(CryptoBox(key))
            s.soTimeout = READ_TIMEOUT_MS
            return s to wire
        } catch (_: Exception) {
            runCatching { wire?.close() }
            runCatching { socket?.close() }
            return null
        }
    }

    fun sendText(
        peer: PeerDevice,
        text: String,
        groupId: String = "",
        groupName: String = "",
        senderId: String = "",
        senderName: String = "",
        originId: String = "",
        members: List<String> = emptyList(),
        msgId: String = "",
        replyTo: String = "",
        replyText: String = ""
    ): TextSendResult {
        val opened = connectBoxed(peer) ?: return TextSendResult.FAILED
        val (s, wire) = opened
        return try {
            wire.send(
                Msg.TEXT,
                json.encodeToString(
                    TextMsg.serializer(),
                    TextMsg(
                        text = text,
                        sentAt = System.currentTimeMillis(),
                        groupId = groupId,
                        groupName = groupName,
                        senderId = senderId.ifBlank { core.deviceId },
                        senderName = senderName.ifBlank { core.deviceName },
                        originId = originId,
                        members = members,
                        msgId = msgId,
                        replyTo = replyTo,
                        replyText = replyText
                    )
                )
            )
            // Only the receiver's positive acknowledgement counts as sent.
            val reply = runCatching { wire.receive() }.getOrNull() ?: return TextSendResult.FAILED
            if (reply.type != Msg.FILE_ACK) return TextSendResult.FAILED
            val ackText = runCatching {
                json.decodeFromString(FileAck.serializer(), reply.header)
            }.getOrNull() ?: return TextSendResult.FAILED
            if (ackText.ok) TextSendResult.SENT else TextSendResult.FAILED
        } catch (_: Exception) {
            TextSendResult.FAILED
        } finally {
            runCatching { wire.close() }
            runCatching { s.close() }
        }
    }

    /** Tells [peer] that we opened the conversation and saw its messages. */
    fun sendRead(peer: PeerDevice, groupId: String = ""): Boolean {
        val opened = connectBoxed(peer) ?: return false
        val (s, wire) = opened
        return try {
            wire.send(
                Msg.READ,
                json.encodeToString(
                    ReadMsg.serializer(),
                    ReadMsg(System.currentTimeMillis(), groupId)
                )
            )
            true
        } catch (_: Exception) {
            false
        } finally {
            runCatching { wire.close() }
            runCatching { s.close() }
        }
    }

    /** Asks [peer] to send a file; returns true when it was delivered. */
    fun sendRequest(peer: PeerDevice, text: String): Boolean {
        val opened = connectBoxed(peer) ?: return false
        val (s, wire) = opened
        return try {
            wire.send(
                Msg.REQUEST,
                json.encodeToString(RequestMsg.serializer(), RequestMsg(text.take(120), System.currentTimeMillis()))
            )
            val reply = runCatching { wire.receive() }.getOrNull() ?: return false
            if (reply.type != Msg.FILE_ACK) return false
            val ack = runCatching {
                json.decodeFromString(FileAck.serializer(), reply.header)
            }.getOrNull() ?: return false
            ack.ok
        } catch (_: Exception) {
            false
        } finally {
            runCatching { wire.close() }
            runCatching { s.close() }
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
        private const val CONNECT_TIMEOUT_MS = 2500
        private const val PROBE_TIMEOUT_MS = 1500
        private const val QUICK_PROBE_CONNECT_MS = 300
        private const val QUICK_PROBE_READ_MS = 900
        private const val REGISTER_CONNECT_TIMEOUT_MS = 1200
        private const val SERVER_PORT_FIRST = 8787
        private const val SERVER_PORT_LAST = 8807
        private const val PAIRING_TIMEOUT_MS = 95_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val READ_RECEIPT_TIMEOUT_MS = 4_000
        private const val MAX_ACK_BYTES = 64 * 1024

        /** Server's FILE_ACK message when the delta patch did not apply. */
        private const val PATCH_FAILED = "patch failed"
    }
}
