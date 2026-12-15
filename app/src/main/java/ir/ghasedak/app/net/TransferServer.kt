package ir.ghasedak.app.net

import ir.ghasedak.app.BuildConfig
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
import ir.ghasedak.app.core.AcceptedFile
import ir.ghasedak.app.core.ChunkHeader
import ir.ghasedak.app.core.ProgressMsg
import ir.ghasedak.app.core.TextMsg
import ir.ghasedak.app.core.Wire
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.IncomingRequest
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.TransferItem
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.transfer.Delta
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Accepts incoming links on the local network.
 *
 * Flow: plaintext HELLO (device id + pairing token or trust) -> HELLO_ACK ->
 * ECDH key exchange -> every following frame is AES-GCM sealed.
 */
class TransferServer(private val core: Core) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val active = ConcurrentHashMap<String, Wire>()

    fun start() {
        var socket: ServerSocket? = null
        for (p in 8787..8807) {
            socket = runCatching { ServerSocket(p) }.getOrNull()
            if (socket != null) {
                core.port = p
                break
            }
        }
        serverSocket = socket ?: return
        acceptJob = scope.launch {
            while (isActive) {
                val client = runCatching { serverSocket?.accept() }.getOrNull() ?: break
                launch { runCatching { handle(client) } }
            }
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        active.values.forEach { it.close() }
        active.clear()
    }

    private suspend fun handle(socket: Socket) {
        var wire: Wire? = null
        var peerId: String? = null
        try {
            socket.soTimeout = 30_000
            socket.tcpNoDelay = true
            socket.receiveBufferSize = 1024 * 1024
            wire = Wire(socket.getInputStream(), socket.getOutputStream())

            val raw = wire.readRaw() ?: return
            val hello = runCatching {
                core.json.decodeFromString(Hello.serializer(), String(raw, Charsets.UTF_8))
            }.getOrNull() ?: return

            if (core.isBlocked(hello.id)) {
                replyHello(wire, HelloAck(ok = false, reason = "blocked"))
                return
            }
            val trusted = core.isTrusted(hello.id)
            if (!trusted && !core.tokenMatches(hello.token)) {
                replyHello(wire, HelloAck(ok = false, reason = "pairing"))
                return
            }

            replyHello(
                wire,
                HelloAck(
                    ok = true,
                    id = core.deviceId,
                    name = core.deviceName,
                    publicKey = core.publicKeyB64,
                    versionCode = BuildConfig.VERSION_CODE
                )
            )

            val peerPublic = Crypto.decodePublic(hello.publicKey)
            val salt = Crypto.sha256(
                listOf(core.deviceId, hello.id).sorted().joinToString("|")
            ).toByteArray(Charsets.UTF_8)
            val key = Crypto.deriveKey(core.keyPair.private, peerPublic, salt)
            wire.setBox(CryptoBox(key))
            socket.soTimeout = 0

            peerId = hello.id
            val peer = PeerDevice(
                id = hello.id,
                name = hello.name,
                ip = socket.inetAddress?.hostAddress ?: "",
                port = socket.port,
                versionCode = hello.versionCode,
                lastSeen = System.currentTimeMillis(),
                trusted = trusted,
                fingerprint = Crypto.fingerprint(hello.publicKey)
            )
            core.peers.value = core.peers.value + (peer.id to peer)
            core.sessionOpened(peer.id)
            active[peer.id] = wire

            if (!trusted) {
                // The pairing token proves the user saw the QR; remember the peer.
                core.trustPeer(peer.id, peer.name, hello.publicKey)
            }

            receiveLoop(wire, peer)
        } catch (_: Exception) {
        } finally {
            runCatching { wire?.close() }
            runCatching { socket.close() }
            peerId?.let {
                active.remove(it)
                core.sessionClosed(it)
            }
        }
    }

    private fun replyHello(wire: Wire, ack: HelloAck) {
        wire.writeRaw(core.json.encodeToString(HelloAck.serializer(), ack).toByteArray(Charsets.UTF_8))
    }

    private suspend fun receiveLoop(wire: Wire, peer: PeerDevice) {
        var context: RxContext? = null
        while (true) {
            val frame = runCatching { wire.receive() }.getOrNull() ?: break
            when (frame.type) {
                Msg.PING -> wire.send(Msg.PONG, "{}")

                Msg.BYE -> break

                Msg.TEXT -> {
                    val msg = runCatching {
                        core.json.decodeFromString(TextMsg.serializer(), frame.header)
                    }.getOrNull() ?: continue
                    core.addInbox(peer.id, peer.name, msg.text)
                    wire.send(Msg.FILE_ACK, core.json.encodeToString(FileAck.serializer(), FileAck("text", true)))
                }

                Msg.OFFER -> {
                    val offer = runCatching {
                        core.json.decodeFromString(Offer.serializer(), frame.header)
                    }.getOrNull() ?: continue
                    context = beginOffer(wire, peer, offer)
                }

                Msg.CHUNK -> {
                    val ctx = context ?: continue
                    val header = runCatching {
                        core.json.decodeFromString(ChunkHeader.serializer(), frame.header)
                    }.getOrNull() ?: continue
                    ctx.write(header, frame.data)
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
    }

    private suspend fun beginOffer(wire: Wire, peer: PeerDevice, offer: Offer): RxContext? {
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
        if (!core.askPermission(request)) {
            wire.send(
                Msg.OFFER_REPLY,
                core.json.encodeToString(
                    OfferReply.serializer(),
                    OfferReply(reason = "declined")
                )
            )
            return null
        }

        // Update channel: if we hold an older build, ask for a delta instead.
        val update = offer.update
        if (update != null) {
            val existing = core.channel(update.channelId)?.latest
            val oldFile = existing?.let { File(it.path) }
            if (existing != null && oldFile != null && oldFile.exists() &&
                existing.versionCode < update.versionCode
            ) {
                val hashes = Delta.blockHashes(oldFile)
                wire.send(
                    Msg.OFFER_REPLY,
                    core.json.encodeToString(
                        OfferReply.serializer(),
                        OfferReply(mode = "delta", oldHashes = hashes)
                    )
                )
                val ctx = RxContext(core, offer, peer, "delta", oldFile.absolutePath)
                ctx.prepare(listOf(AcceptedFile("__patch__", 0L)))
                return ctx
            }
        }

        val accepted = offer.files.map { meta ->
            val part = partFile(meta)
            AcceptedFile(meta.fileId, if (part.exists()) part.length() else 0L)
        }
        wire.send(
            Msg.OFFER_REPLY,
            core.json.encodeToString(
                OfferReply.serializer(),
                OfferReply(accepted = accepted, mode = "full")
            )
        )
        return RxContext(core, offer, peer, "full", null).also { it.prepare(accepted) }
    }

    private fun partFile(meta: FileMeta): File = File(core.stagingDir(), "${meta.fileId}.part")

    /**
     * One in-flight incoming transfer.
     */
    private inner class RxContext(
        private val core: Core,
        private val offer: Offer,
        private val peer: PeerDevice,
        private val mode: String,
        private val oldPath: String?
    ) {
        private val receivers = HashMap<String, Receiver>()
        private val itemIds = HashMap<String, String>()
        private var lastProgressAt = 0L
        private var lastBytes = 0L

        fun prepare(accepted: List<AcceptedFile>) {
            accepted.forEach { acc ->
                val meta = offer.files.firstOrNull { it.fileId == acc.fileId }
                    ?: offer.files.firstOrNull()
                    ?: return@forEach
                val part = if (acc.fileId == "__patch__") {
                    File(core.stagingDir(), "patch-${offer.transferId}.bin")
                } else {
                    partFile(meta)
                }
                val receiver = Receiver(part, acc.fromOffset, meta)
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

        fun write(header: ChunkHeader, data: ByteArray) {
            if (mode == "delta") {
                val patchReceiver = receivers.getOrPut("__patch__") {
                    Receiver(File(core.stagingDir(), "patch-${offer.transferId}.bin"), 0L, null)
                }
                patchReceiver.write(header.offset, data)
                emitProgress("__patch__", patchReceiver.written)
                return
            }
            val receiver = receivers[header.fileId] ?: return
            receiver.write(header.offset, data)
            emitProgress(header.fileId, receiver.written)
        }

        private fun emitProgress(fileId: String, written: Long) {
            val itemId = itemIds[fileId] ?: return
            val now = System.currentTimeMillis()
            val item = core.transferById(itemId) ?: return
            val speed = if (now - lastProgressAt in 1..2000) {
                ((written - lastBytes) * 1000) / (now - lastProgressAt)
            } else item.speed
            if (now - lastProgressAt > 500) {
                lastProgressAt = now
                lastBytes = written
            }
            core.upsertTransfer(item.copy(bytesDone = written, speed = speed, status = TransferStatus.ACTIVE))
        }

        fun finish(end: FileEnd): Result<File> {
            if (mode == "delta") return finishDelta(end)
            val receiver = receivers[end.fileId] ?: return Result.failure(IllegalStateException("unknown file"))
            val meta = receiver.meta ?: return Result.failure(IllegalStateException("missing meta"))
            val digest = receiver.sha()
            val expected = meta.sha256
            if (expected != null && !expected.equals(digest, ignoreCase = true)) {
                val itemId = itemIds[end.fileId]
                if (itemId != null) {
                    core.transferById(itemId)?.let {
                        core.upsertTransfer(
                            it.copy(status = TransferStatus.FAILED, error = "checksum"),
                            persist = true
                        )
                    }
                }
                return Result.failure(IllegalStateException("checksum mismatch"))
            }
            val finalFile = moveToIncoming(receiver.part, meta.name, meta.relativePath)
            val itemId = itemIds[end.fileId]
            if (itemId != null) {
                core.transferById(itemId)?.let {
                    core.upsertTransfer(
                        it.copy(
                            status = TransferStatus.DONE,
                            bytesDone = finalFile.length(),
                            localPath = finalFile.absolutePath,
                            sha256 = digest,
                            finishedAt = System.currentTimeMillis(),
                            speed = 0
                        ),
                        persist = true
                    )
                }
            }
            offer.update?.let { update ->
                core.recordIncomingVersion(update.copy(sha256 = digest), finalFile)
                if (update.isAppUpdate) core.offerInstall(finalFile.absolutePath, update.versionCode)
            }
            return Result.success(finalFile)
        }

        private fun finishDelta(end: FileEnd): Result<File> {
            val patch = receivers["__patch__"]?.part ?: return Result.failure(IllegalStateException("no patch"))
            val update = offer.update ?: return Result.failure(IllegalStateException("no update"))
            val oldFile = oldPath?.let { File(it) } ?: return Result.failure(IllegalStateException("no base"))
            val out = File(core.stagingDir(), "delta-${offer.transferId}.out")
            val applied = runCatching { Delta.applyPatch(oldFile, patch, out) }.getOrDefault(false)
            if (!applied) return Result.failure(IllegalStateException("patch failed"))
            val digest = Crypto.sha256File(out)
            if (update.sha256.isNotBlank() && !digest.equals(update.sha256, ignoreCase = true)) {
                return Result.failure(IllegalStateException("checksum mismatch"))
            }
            val finalFile = moveToIncoming(out, offer.files.firstOrNull()?.name ?: "update.bin", null)
            val itemId = itemIds.values.firstOrNull()
            if (itemId != null) {
                core.transferById(itemId)?.let {
                    core.upsertTransfer(
                        it.copy(
                            status = TransferStatus.DONE,
                            bytesDone = finalFile.length(),
                            size = finalFile.length(),
                            localPath = finalFile.absolutePath,
                            sha256 = digest,
                            finishedAt = System.currentTimeMillis(),
                            speed = 0
                        ),
                        persist = true
                    )
                }
            }
            core.recordIncomingVersion(update.copy(sha256 = digest), finalFile)
            if (update.isAppUpdate) core.offerInstall(finalFile.absolutePath, update.versionCode)
            runCatching { patch.delete() }
            return Result.success(finalFile)
        }

        private fun moveToIncoming(part: File, name: String, relativePath: String?): File {
            val base = core.incomingDir()
            val dir = if (!relativePath.isNullOrBlank()) {
                val segments = relativePath.split('/', '\\')
                    .filter { it.isNotBlank() && it != "." && it != ".." }
                    .dropLast(1)
                    .map { core.sanitize(it) }
                if (segments.isEmpty()) base else File(base, segments.joinToString("/")).apply { mkdirs() }
            } else base
            val target = core.uniqueTarget(dir, core.sanitize(name))
            runCatching { part.renameTo(target) }.onFailure {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            return target
        }
    }

    /** Buffered writer for one incoming file. */
    private class Receiver(
        val part: File,
        fromOffset: Long,
        val meta: FileMeta?
    ) {
        private val raf = RandomAccessFile(part, "rw")
        private var md: MessageDigest = MessageDigest.getInstance("SHA-256")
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

        fun write(offset: Long, data: ByteArray) {
            if (offset != written) dirty = true
            raf.seek(offset)
            raf.write(data)
            if (offset == written) {
                md.update(data)
                written = offset + data.size
            } else {
                written = maxOf(written, offset + data.size)
            }
        }

        fun sha(): String {
            if (!dirty) {
                val copy = md.clone() as MessageDigest
                return copy.digest().joinToString("") { "%02x".format(it) }
            }
            val fresh = MessageDigest.getInstance("SHA-256")
            raf.seek(0)
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = raf.read(buf)
                if (n <= 0) break
                fresh.update(buf, 0, n)
            }
            return fresh.digest().joinToString("") { "%02x".format(it) }
        }

        fun close() {
            runCatching { raf.close() }
        }
    }
}
