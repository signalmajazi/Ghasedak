package ir.ghasedak.app.net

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
import ir.ghasedak.app.core.Wire
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.IncomingRequest
import ir.ghasedak.app.data.PairRequest
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.TransferItem
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.transfer.Delta
import ir.ghasedak.app.transfer.TransferService
import ir.ghasedak.app.util.Notify
import ir.ghasedak.app.util.PublicStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

private const val PATCH_ID = "__patch__"
private const val MAX_CONNECTIONS = 6
private const val MAX_FAILURES = 15
private const val BLOCK_MILLIS = 60 * 1000L
private const val HANDSHAKE_TIMEOUT_MS = 20_000
private const val IDLE_TIMEOUT_MS = 120_000
private const val MAX_HELLO_BYTES = 64 * 1024
private const val MAX_TEXT_LENGTH = 20_000
private const val MAX_FILES_PER_OFFER = 2_000
private const val MAX_OBJECT = 64L * 1024 * 1024 * 1024
private const val PROGRESS_INTERVAL_MS = 180L
private const val DECISION_TIMEOUT_MS = 95_000L
private const val DEFAULT_PORT = 8787
private const val SERVER_PORT_FIRST = 8787
private const val SERVER_PORT_LAST = 8807

/**
 * Accepts incoming links on the local network.
 *
 * Flow: plaintext HELLO (device id + pairing token or trust) -> HELLO_ACK ->
 * ECDH key exchange -> every following frame is AES-GCM sealed.
 *
 * Hardening: a trusted id is only accepted together with the public key that
 * was trusted in the first place, pairing attempts are rate limited per
 * address, and the number of simultaneous handshakes is capped.
 */
class TransferServer(private val core: Core) {

    // Background work must never take the app down with it.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> }
    )
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val active = ConcurrentHashMap<String, Wire>()
    private val slots = Semaphore(MAX_CONNECTIONS)

    private class Failures(var count: Int = 0, var blockedUntil: Long = 0L)

    private val failures = ConcurrentHashMap<String, Failures>()

    fun start() {
        if (acceptJob?.isActive == true) return
        // The socket is bound on the IO dispatcher. Binding a ServerSocket on
        // the main thread throws NetworkOnMainThreadException on Android; the
        // old code did exactly that from Application.onCreate and the swallow
        // left the phone not listening at all, so every send failed.
        acceptJob = scope.launch {
            val socket = bindFirstFreePort() ?: return@launch
            serverSocket = socket
            while (isActive) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                if (!slots.tryAcquire()) {
                    runCatching { client.close() }
                    continue
                }
                launch {
                    try {
                        runCatching { handle(client) }
                    } finally {
                        slots.release()
                    }
                }
            }
        }
    }

    private suspend fun bindFirstFreePort(): ServerSocket? {
        while (currentCoroutineContext().isActive) {
            for (p in SERVER_PORT_FIRST..SERVER_PORT_LAST) {
                val s = runCatching {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(p))
                    }
                }.getOrNull()
                if (s != null) {
                    core.port = p
                    return s
                }
            }
            delay(1500)
        }
        return null
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        active.values.forEach { it.close() }
        active.clear()
    }

    private fun addressOf(socket: Socket): String =
        socket.inetAddress?.hostAddress ?: "unknown"

    private fun isBlockedAddress(address: String): Boolean {
        val entry = failures[address] ?: return false
        if (entry.blockedUntil == 0L) return false
        if (System.currentTimeMillis() < entry.blockedUntil) return true
        failures.remove(address)
        return false
    }

    private fun noteFailure(address: String) {
        val entry = failures.getOrPut(address) { Failures() }
        synchronized(entry) {
            entry.count++
            if (entry.count >= MAX_FAILURES) {
                entry.blockedUntil = System.currentTimeMillis() + BLOCK_MILLIS
                entry.count = 0
            }
        }
    }

    private fun clearFailures(address: String) {
        failures.remove(address)
    }

    private suspend fun handle(socket: Socket) {
        var wire: Wire? = null
        var peerId: String? = null
        val address = addressOf(socket)
        try {
            if (isBlockedAddress(address)) return
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            socket.tcpNoDelay = true
            socket.receiveBufferSize = 1024 * 1024
            socket.sendBufferSize = 1024 * 1024
            wire = Wire(socket.getInputStream(), socket.getOutputStream())

            val raw = wire.readRaw() ?: return
            if (raw.size > MAX_HELLO_BYTES) return
            val hello = runCatching {
                core.json.decodeFromString(Hello.serializer(), String(raw, Charsets.UTF_8))
            }.getOrNull() ?: return
            if (hello.id.isBlank() || hello.publicKey.isBlank()) return

            if (core.isBlocked(hello.id)) {
                replyHello(wire, HelloAck(ok = false, reason = "blocked", port = core.port))
                return
            }

            val wasTrusted = core.isTrusted(hello.id, hello.publicKey)
            var trusted = wasTrusted
            if (!trusted && !core.tokenMatches(hello.token)) {
                if (hello.probe) {
                    // A code probe: answer quietly instead of bothering the user.
                    noteFailure(address)
                    replyHello(wire, HelloAck(ok = false, reason = "pairing", port = core.port))
                    return
                }
                // Ask the user instead of refusing outright: tapping a device
                // in the nearby list is enough to pair.
                val pendingBefore = core.isPairingPending(hello.id)
                val approved = core.askPairing(
                    PairRequest(
                        id = UUID.randomUUID().toString().take(8),
                        peerId = hello.id,
                        peerName = hello.name,
                        ip = address,
                        fingerprint = Crypto.fingerprint(hello.publicKey)
                    )
                )
                if (!approved) {
                    // "pending": the prompt is on screen and its answer has
                    // not come yet (the caller keeps waiting). "pairing": the
                    // user tapped decline, so asking again would only nag.
                    // Neither is a brute-force attempt: counting it used to
                    // lock a neighbouring phone out for minutes.
                    replyHello(
                        wire,
                        HelloAck(
                            ok = false,
                            reason = if (pendingBefore) "pending" else "pairing",
                            port = core.port
                        )
                    )
                    return
                }
                trusted = true
            }
            if (!wasTrusted) {
                // Remember the approval (or the valid pairing token) before
                // answering: if this socket is already dead, the next hello
                // from the same phone must not show the prompt all over
                // again just because the user had already tapped "allow".
                core.trustPeer(hello.id, hello.name, hello.publicKey)
                core.rotatePairingCode()
            }
            clearFailures(address)

            replyHello(
                wire,
                HelloAck(
                    ok = true,
                    id = core.deviceId,
                    name = core.deviceName,
                    publicKey = core.publicKeyB64,
                    versionCode = BuildConfig.VERSION_CODE,
                    port = core.port,
                    // Once we accepted this phone, it may call us back
                    // silently with this token (chat in both directions).
                    token = core.token.value
                )
            )

            val peerPublic = Crypto.decodePublic(hello.publicKey)
            val salt = Crypto.sha256(
                listOf(core.deviceId, hello.id).sorted().joinToString("|")
            ).toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, peerPublic, salt)
            wire.setBox(CryptoBox(key))
            socket.soTimeout = IDLE_TIMEOUT_MS

            peerId = hello.id
            // hello.port is the port the sender listens on; socket.port is
            // only this connection's ephemeral source port and would be dead
            // the moment the transfer ends.
            val existing = core.peers.value[hello.id]
            val peerPort = hello.port.takeIf { it in 1024..65535 }
                ?: existing?.port?.takeIf { it in 1024..65535 }
                ?: DEFAULT_PORT
            val peer = PeerDevice(
                id = hello.id,
                name = hello.name,
                ip = address,
                port = peerPort,
                versionCode = hello.versionCode,
                lastSeen = System.currentTimeMillis(),
                trusted = trusted,
                fingerprint = Crypto.fingerprint(hello.publicKey),
                // Remember the caller's own token so we can call it back
                // without a pairing prompt (the missing half of two-way chat).
                pairToken = hello.replyToken.ifBlank { existing?.pairToken.orEmpty() },
                altIps = ((existing?.altIps ?: emptyList()) + listOfNotNull(existing?.ip))
                    .filter { it.isNotBlank() && it != "0.0.0.0" && it != address }
                    .distinct()
                    .take(8)
            )
            core.peers.value = core.peers.value + (peer.id to peer)
            core.sessionOpened(peer.id)
            TransferService.acquire(core.context)
            active[peer.id] = wire

            core.rememberPeerAddress(
                id = hello.id,
                name = hello.name,
                publicKey = hello.publicKey,
                ip = address,
                port = peerPort,
                versionCode = hello.versionCode,
                pairToken = hello.replyToken
            )
            if (hello.pair) {
                // The other phone just scanned this phone's QR code or typed
                // its code: say "connected" on this side too, with the way it
                // connected so the user knows which link is up.
                core.onPeerLinked(peer.id, peer.name, hello.via)
            }

            receiveLoop(wire, peer)
        } catch (_: SocketTimeoutException) {
        } catch (_: Exception) {
        } finally {
            runCatching { wire?.close() }
            runCatching { socket.close() }
            peerId?.let { id ->
                // Only drop the channel if it is still the one this handler
                // owns; a newer connection from the same phone must stay open.
                val owned = active[id]
                if (owned == null || owned === wire) {
                    if (owned === wire) active.remove(id)
                    core.sessionClosed(id)
                    TransferService.release(core.context)
                }
            }
        }
    }

    private fun replyHello(wire: Wire, ack: HelloAck) {
        wire.writeRaw(core.json.encodeToString(HelloAck.serializer(), ack).toByteArray(Charsets.UTF_8))
    }

    private suspend fun receiveLoop(wire: Wire, peer: PeerDevice) {
        var context: RxContext? = null
        try {
            while (true) {
                val frame = runCatching { wire.receive() }.getOrNull() ?: break
                when (frame.type) {
                    Msg.PING -> wire.send(Msg.PONG, "{}")

                    Msg.BYE -> break

                    Msg.TEXT -> {
                        val msg = runCatching {
                            core.json.decodeFromString(TextMsg.serializer(), frame.header)
                        }.getOrNull() ?: continue
                        val text = msg.text.take(MAX_TEXT_LENGTH)
                        core.addInbox(peer.id, peer.name, text)
                        if (msg.groupId.isNotBlank()) {
                            core.onGroupText(peer, msg)
                        } else {
                            core.addChat(
                                peer.id,
                                peer.name,
                                fromMe = false,
                                text = text,
                                remoteId = msg.msgId,
                                senderId = msg.senderId.ifBlank { peer.id },
                                senderName = msg.senderName.ifBlank { peer.name },
                                replyTo = msg.replyTo,
                                replyText = msg.replyText
                            )
                        }
                        wire.send(
                            Msg.FILE_ACK,
                            core.json.encodeToString(FileAck.serializer(), FileAck("text", true))
                        )
                    }

                    Msg.READ -> {
                        // The other side opened our conversation.
                        val read = runCatching {
                            core.json.decodeFromString(ReadMsg.serializer(), frame.header)
                        }.getOrNull()
                        if (read != null && read.groupId.isNotBlank()) {
                            core.markChatRead("g:" + read.groupId)
                        } else {
                            core.markChatRead(peer.id)
                        }
                    }

                    Msg.REQUEST -> {
                        val msg = runCatching {
                            core.json.decodeFromString(RequestMsg.serializer(), frame.header)
                        }.getOrNull() ?: continue
                        core.addFileRequest(peer.id, peer.name, msg.text.take(120))
                        wire.send(
                            Msg.FILE_ACK,
                            core.json.encodeToString(FileAck.serializer(), FileAck("request", true))
                        )
                    }

                    Msg.OFFER -> {
                        val offer = runCatching {
                            core.json.decodeFromString(Offer.serializer(), frame.header)
                        }.getOrNull() ?: continue
                        // A new offer replaces the previous one; never leak its files.
                        context?.close()
                        context = beginOffer(wire, peer, offer)
                    }

                    Msg.CHUNK -> {
                        val ctx = context ?: continue
                        val header = runCatching {
                            core.json.decodeFromString(ChunkHeader.serializer(), frame.header)
                        }.getOrNull() ?: continue
                        ctx.write(header, frame.buffer, frame.offset, frame.length)
                    }

                    Msg.FILE_END -> {
                        val ctx = context ?: continue
                        val end = runCatching {
                            core.json.decodeFromString(FileEnd.serializer(), frame.header)
                        }.getOrNull() ?: continue
                        val result = ctx.finish(end)
                        wire.send(
                            Msg.FILE_ACK,
                            core.json.encodeToString(
                                FileAck.serializer(),
                                FileAck(end.fileId, result.isSuccess, result.exceptionOrNull()?.message)
                            )
                        )
                    }
                }
            }
        } finally {
            context?.close()
        }
    }

    private suspend fun beginOffer(wire: Wire, peer: PeerDevice, offer: Offer): RxContext? {
        if (offer.files.isEmpty() && offer.update == null) return null
        if (offer.files.size > MAX_FILES_PER_OFFER) return null
        if (offer.files.any { it.size < 0 }) return null

        val total = offer.files.sumOf { it.size }
        val request = IncomingRequest(
            id = UUID.randomUUID().toString().take(8),
            peerId = peer.id,
            peerName = peer.name,
            files = offer.files,
            kind = offer.kind,
            update = offer.update,
            totalSize = total,
            groupName = offer.groupName
        )
        // Shorter than the sender's read timeout so it always gets an answer.
        if (!core.askPermission(request, DECISION_TIMEOUT_MS)) {
            wire.send(
                Msg.OFFER_REPLY,
                core.json.encodeToString(OfferReply.serializer(), OfferReply(reason = "declined"))
            )
            return null
        }

        // Update channel: if we hold an older build, ask for a delta instead.
        // When the sender already tried a patch that did not apply, it asks
        // for the whole file (noDelta) so the update still goes through.
        val update = offer.update
        if (update != null && !offer.noDelta) {
            val existing = core.channel(update.channelId)?.latest
            val oldFile = existing?.let { File(it.path) }
            if (existing != null && oldFile != null && oldFile.exists() &&
                existing.versionCode < update.versionCode && update.sha256.isNotBlank()
            ) {
                val hashes = Delta.blockHashes(oldFile)
                wire.send(
                    Msg.OFFER_REPLY,
                    core.json.encodeToString(
                        OfferReply.serializer(),
                        OfferReply(mode = "delta", oldHashes = hashes)
                    )
                )
                val ctx = RxContext(offer, peer, "delta", oldFile.absolutePath)
                ctx.prepare(listOf(AcceptedFile("__patch__", 0L)))
                return ctx
            }
        }

        val accepted = offer.files.map { meta ->
            val part = partFile(meta)
            AcceptedFile(meta.fileId, if (part.exists()) part.length().coerceAtMost(meta.size) else 0L)
        }
        wire.send(
            Msg.OFFER_REPLY,
            core.json.encodeToString(
                OfferReply.serializer(),
                OfferReply(accepted = accepted, mode = "full")
            )
        )
        return RxContext(offer, peer, "full", null).also { it.prepare(accepted) }
    }

    private fun partFile(meta: FileMeta): File =
        File(core.stagingDir(), "${core.safeId(meta.fileId)}.part")

    private class Stored(val location: String, val file: File?, val size: Long)

    /**
     * One in-flight incoming transfer.
     */
    private inner class RxContext(
        private val offer: Offer,
        private val peer: PeerDevice,
        private val mode: String,
        private val oldPath: String?
    ) {
        private val receivers = HashMap<String, Receiver>()
        private val itemIds = HashMap<String, String>()
        private val lastEmit = HashMap<String, Long>()
        private val lastBytes = HashMap<String, Long>()
        private var lastProgressAt = 0L

        fun prepare(accepted: List<AcceptedFile>) {
            accepted.forEach { acc ->
                val isPatch = acc.fileId == PATCH_ID
                val meta = if (isPatch) offer.files.firstOrNull()
                else offer.files.firstOrNull { it.fileId == acc.fileId }
                if (meta == null) return@forEach
                val part = if (isPatch) {
                    File(core.stagingDir(), "patch-${core.safeId(offer.transferId)}.bin")
                } else {
                    partFile(meta)
                }
                val receiver = runCatching { Receiver(part, acc.fromOffset, meta) }.getOrNull()
                    ?: return@forEach
                receivers[acc.fileId] = receiver
                val itemId = UUID.randomUUID().toString().take(10)
                itemIds[acc.fileId] = itemId
                core.upsertTransfer(
                    TransferItem(
                        id = itemId,
                        direction = Direction.IN,
                        fileName = meta.name,
                        size = meta.size,
                        bytesDone = receiver.written,
                        status = TransferStatus.ACTIVE,
                        peerId = peer.id,
                        peerName = peer.name,
                        createdAt = System.currentTimeMillis(),
                        mime = meta.mime,
                        groupId = offer.groupId,
                        groupName = offer.groupName,
                        kind = offer.kind,
                        channelId = offer.update?.channelId
                    )
                )
            }
        }

        fun write(header: ChunkHeader, data: ByteArray, offset: Int, length: Int) {
            if (mode == "delta") {
                val receiver = receivers[PATCH_ID] ?: return
                if (receiver.write(header.offset, data, offset, length)) {
                    emitProgress(PATCH_ID, receiver.written)
                }
                return
            }
            val receiver = receivers[header.fileId] ?: return
            if (receiver.write(header.offset, data, offset, length)) {
                emitProgress(header.fileId, receiver.written)
            }
        }

        private fun emitProgress(fileId: String, written: Long) {
            val itemId = itemIds[fileId] ?: return
            val now = System.currentTimeMillis()
            val previous = lastEmit[fileId] ?: 0L
            // The UI only needs a few updates per second; a chunk per update
            // would rebuild the whole list dozens of times a second.
            if (now - previous < PROGRESS_INTERVAL_MS) return
            lastEmit[fileId] = now
            val item = core.transferById(itemId) ?: return
            val since = now - lastProgressAt
            val speed = if (since in 1..2000) {
                ((written - (lastBytes[fileId] ?: written)) * 1000) / since
            } else item.speed
            lastBytes[fileId] = written
            if (since > 500) lastProgressAt = now
            core.upsertTransfer(
                item.copy(
                    bytesDone = written,
                    speed = speed.coerceAtLeast(0),
                    status = TransferStatus.ACTIVE
                )
            )
        }

        fun finish(end: FileEnd): Result<File> {
            if (mode == "delta") return finishDelta()
            val receiver = receivers[end.fileId]
                ?: return Result.failure(IllegalStateException("unknown file"))
            val meta = receiver.meta ?: return Result.failure(IllegalStateException("missing meta"))
            val digest = runCatching { receiver.digest() }.getOrNull()
            receiver.close()
            receivers.remove(end.fileId)

            val expected = end.sha256 ?: meta.sha256
            if (expected != null && !Crypto.constantTimeEquals(expected, digest)) {
                failItem(end.fileId, "checksum")
                return Result.failure(IllegalStateException("checksum mismatch"))
            }
            val isUpdate = offer.update != null
            val stored = runCatching {
                store(receiver.part, meta.name, meta.relativePath, keepPrivate = isUpdate)
            }.getOrNull() ?: run {
                failItem(end.fileId, "storage")
                return Result.failure(IOException("cannot save file"))
            }

            val itemId = itemIds[end.fileId]
            if (itemId != null) {
                core.transferById(itemId)?.let {
                    core.upsertTransfer(
                        it.copy(
                            status = TransferStatus.DONE,
                            bytesDone = stored.size,
                            size = stored.size,
                            localPath = stored.location,
                            sha256 = digest,
                            finishedAt = System.currentTimeMillis(),
                            speed = 0
                        ),
                        persist = true
                    )
                }
            }
            offer.update?.let { update ->
                stored.file?.let { file ->
                    core.recordIncomingVersion(update.copy(sha256 = digest ?: update.sha256), file)
                }
                if (update.isAppUpdate && stored.file != null) {
                    core.offerInstall(
                        path = stored.file.absolutePath,
                        versionCode = update.versionCode,
                        versionName = update.versionName,
                        packageName = update.packageName,
                        isUpdate = true,
                        sha256 = digest ?: update.sha256
                    )
                }
            }
            if (offer.update == null) {
                val apk = stored.file
                if (apk != null && meta.name.endsWith(".apk", ignoreCase = true)) {
                    core.offerIncomingApk(apk.absolutePath)
                }
                // Tell the user it arrived and where it went; silent receives
                // look like nothing happened.
                if (core.settings.receiveNotifications) {
                    Notify.received(core.context, meta.name, stored.location, meta.mime)
                }
            }
            return Result.success(stored.file ?: receiver.part)
        }

        private fun finishDelta(): Result<File> {
            val receiver = receivers[PATCH_ID]
                ?: return Result.failure(IllegalStateException("no patch"))
            receiver.close()
            val patch = receiver.part
            val update = offer.update ?: return Result.failure(IllegalStateException("no update"))
            val oldFile = oldPath?.let { File(it) }
                ?: return Result.failure(IllegalStateException("no base"))
            val out = File(core.stagingDir(), "delta-${core.safeId(offer.transferId)}.out")
            val applied = runCatching { Delta.applyPatch(oldFile, patch, out) }.getOrDefault(false)
            runCatching { patch.delete() }
            if (!applied) {
                runCatching { out.delete() }
                return Result.failure(IllegalStateException("patch failed"))
            }
            val digest = Crypto.sha256File(out)
            if (update.sha256.isNotBlank() && !Crypto.constantTimeEquals(update.sha256, digest)) {
                runCatching { out.delete() }
                return Result.failure(IllegalStateException("checksum mismatch"))
            }
            val name = offer.files.firstOrNull()?.name ?: "update.bin"
            val stored = runCatching {
                store(out, name, null, keepPrivate = true)
            }.getOrNull() ?: return Result.failure(IOException("cannot save file"))

            val itemId = itemIds.values.firstOrNull()
            if (itemId != null) {
                core.transferById(itemId)?.let {
                    core.upsertTransfer(
                        it.copy(
                            status = TransferStatus.DONE,
                            bytesDone = stored.size,
                            size = stored.size,
                            localPath = stored.location,
                            sha256 = digest,
                            finishedAt = System.currentTimeMillis(),
                            speed = 0
                        ),
                        persist = true
                    )
                }
            }
            stored.file?.let { file ->
                core.recordIncomingVersion(update.copy(sha256 = digest), file)
                if (update.isAppUpdate) {
                    core.offerInstall(
                        path = file.absolutePath,
                        versionCode = update.versionCode,
                        versionName = update.versionName,
                        packageName = update.packageName,
                        isUpdate = true,
                        sha256 = digest
                    )
                }
            }
            return Result.success(stored.file ?: out)
        }

        private fun failItem(fileId: String, reason: String) {
            val itemId = itemIds[fileId] ?: return
            core.transferById(itemId)?.let {
                core.upsertTransfer(
                    it.copy(status = TransferStatus.FAILED, error = reason, speed = 0),
                    persist = true
                )
            }
        }

        /**
         * Moves a finished part file where the user can actually find it.
         * Channel files stay private because the next delta needs them, but a
         * readable copy still lands in Downloads.
         */
        private fun store(part: File, name: String, relativePath: String?, keepPrivate: Boolean): Stored {
            val size = part.length()
            val safeName = core.sanitize(name)
            val subDir = relativePath?.split('/', '\\')
                ?.filter { it.isNotBlank() && it != "." && it != ".." }
                ?.dropLast(1)
                ?.joinToString("/") { core.sanitize(it) }
                ?.takeIf { it.isNotBlank() }

            if (keepPrivate) {
                val dir = privateDir(subDir)
                val target = core.uniqueTarget(dir, safeName)
                move(part, target)
                runCatching {
                    PublicStore.save(core.context, target, target.name, mimeOf(safeName), subDir)
                }
                return Stored(target.absolutePath, target, target.length())
            }

            if (core.settings.saveToMediaStore) {
                val location = PublicStore.save(core.context, part, safeName, mimeOf(safeName), subDir)
                if (location != null) {
                    runCatching { part.delete() }
                    return Stored(location, null, size)
                }
            }
            val dir = privateDir(subDir)
            val target = core.uniqueTarget(dir, safeName)
            move(part, target)
            return Stored(target.absolutePath, target, target.length())
        }

        private fun privateDir(subDir: String?): File {
            val base = core.incomingDir()
            if (subDir.isNullOrBlank()) return base
            return File(base, subDir).apply { mkdirs() }
        }

        private fun move(from: File, to: File) {
            if (to.exists()) to.delete()
            if (from.renameTo(to)) return
            from.copyTo(to, overwrite = true)
            from.delete()
        }

        private fun mimeOf(name: String): String =
            android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"

        fun close() {
            receivers.values.forEach { it.close() }
            receivers.clear()
        }
    }

    /** Buffered writer for one incoming file. */
    private class Receiver(
        val part: File,
        fromOffset: Long,
        val meta: FileMeta?
    ) {
        private val raf = RandomAccessFile(part, "rw")
        private val md: MessageDigest = MessageDigest.getInstance("SHA-256")
        private var dirty = false
        var written: Long = 0L
            private set

        init {
            val available = part.length()
            val start = fromOffset.coerceIn(0L, available)
            raf.setLength(start)
            if (start > 0) {
                raf.seek(0)
                val buf = ByteArray(256 * 1024)
                var left = start
                while (left > 0) {
                    val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n <= 0) break
                    md.update(buf, 0, n)
                    left -= n
                }
            }
            raf.seek(start)
            written = start
        }

        /** Returns true when the chunk continued the stream (not a retransmit). */
        fun write(offset: Long, data: ByteArray, off: Int, len: Int): Boolean {
            if (len <= 0) return false
            if (offset < 0 || offset + len > MAX_OBJECT) return false
            raf.seek(offset)
            raf.write(data, off, len)
            return if (offset == written) {
                md.update(data, off, len)
                written = offset + len
                true
            } else {
                dirty = true
                written = maxOf(written, offset + len)
                false
            }
        }

        fun digest(): String {
            if (!dirty) {
                val copy = md.clone() as MessageDigest
                return Crypto.hexOf(copy.digest())
            }
            val fresh = MessageDigest.getInstance("SHA-256")
            raf.seek(0)
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = raf.read(buf)
                if (n <= 0) break
                fresh.update(buf, 0, n)
            }
            return Crypto.hexOf(fresh.digest())
        }

        fun close() {
            runCatching { raf.close() }
        }
    }

}
