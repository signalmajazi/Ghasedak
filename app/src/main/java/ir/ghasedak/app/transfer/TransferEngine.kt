package ir.ghasedak.app.transfer

import android.content.Context
import android.os.PowerManager
import ir.ghasedak.app.core.UpdateMeta
import ir.ghasedak.app.data.Channel
import ir.ghasedak.app.data.ChannelVersion
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.data.Direction
import ir.ghasedak.app.data.Group
import ir.ghasedak.app.data.OutgoingFile
import ir.ghasedak.app.data.PeerDevice
import ir.ghasedak.app.data.TransferItem
import ir.ghasedak.app.data.TransferStatus
import ir.ghasedak.app.net.SendResult
import ir.ghasedak.app.net.TransferClient
import ir.ghasedak.app.net.TextSendResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Outgoing transfer queue.
 *
 * One link per peer at a time (a phone Wi-Fi radio does not get faster with
 * parallel sockets), unlimited queued peers. Files whose peer is not on the
 * network wait for it and resume automatically when it appears.
 */
class TransferEngine(private val core: Core) {

    // Any exception that escapes a background job is swallowed here instead
    // of reaching the default handler, which on Android kills the whole app.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> }
    )
    private val client = TransferClient(core)
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val waiting = mutableListOf<Job>()
    private val waitingLock = Any()
    private val activeJobs = AtomicInteger(0)
    private var wakeLock: PowerManager.WakeLock? = null
    private var ticker: kotlinx.coroutines.Job? = null

    private data class Job(
        val peer: PeerDevice,
        val files: List<OutgoingFile>,
        val kind: String,
        val update: UpdateMeta?,
        val groupId: String?,
        val groupName: String?,
        val itemIds: List<String>,
        @Volatile var lastTry: Long = 0L,
        val attempts: Int = 0
    )

    fun start() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                delay(RETRY_TICK_MS)
                runCatching { retryWaiting() }
            }
        }
    }

    fun stop() {
        ticker?.cancel()
        ticker = null
        releaseWake()
        TransferService.release(core.context)
    }

    fun enqueue(peer: PeerDevice, files: List<OutgoingFile>, group: Group?) {
        if (files.isEmpty()) return
        val ids = files.map { file ->
            val id = UUID.randomUUID().toString().take(10)
            core.upsertTransfer(
                TransferItem(
                    id = id,
                    direction = Direction.OUT,
                    fileName = file.name,
                    size = file.size,
                    status = TransferStatus.QUEUED,
                    peerId = peer.id,
                    peerName = peer.name,
                    createdAt = System.currentTimeMillis(),
                    mime = file.mime,
                    contentUri = file.uri,
                    localPath = file.path,
                    groupId = group?.id,
                    groupName = group?.name
                )
            )
            id
        }
        val job = Job(peer, files, "file", null, group?.id, group?.name, ids)
        scope.launch { runJob(job) }
    }

    fun enqueueUpdate(peer: PeerDevice, channel: Channel, version: ChannelVersion, file: File) {
        // A phone that already has this build (or a newer one) does not need
        // it again. Version 0 means unknown, so it is still tried.
        if (peer.versionCode > 0 && peer.versionCode >= version.versionCode) return
        val id = UUID.randomUUID().toString().take(10)
        val isSelf = channel.packageName.isNotBlank() &&
            channel.packageName == core.context.packageName
        core.upsertTransfer(
            TransferItem(
                id = id,
                direction = Direction.OUT,
                fileName = version.fileName,
                size = version.size,
                status = TransferStatus.QUEUED,
                peerId = peer.id,
                peerName = peer.name,
                createdAt = System.currentTimeMillis(),
                mime = "application/vnd.android.package-archive",
                localPath = file.absolutePath,
                kind = "update",
                channelId = channel.id,
                sha256 = version.sha256
            )
        )
        val update = UpdateMeta(
            channelId = channel.id,
            channelName = channel.name,
            versionCode = version.versionCode,
            versionName = version.versionName,
            changelog = version.changelog,
            packageName = channel.packageName,
            isAppUpdate = isSelf,
            sha256 = version.sha256
        )
        val outgoing = OutgoingFile(
            fileId = version.sha256.take(24).ifBlank { id },
            name = version.fileName,
            size = version.size,
            mime = "application/vnd.android.package-archive",
            path = file.absolutePath,
            sha256 = version.sha256
        )
        val job = Job(peer, listOf(outgoing), "update", update, null, null, listOf(id))
        scope.launch { runJob(job) }
    }

    /** Blocking handshake used to find which device owns a pairing code. */
    fun probe(peer: PeerDevice, code: String): PeerDevice? = client.probe(peer, code)

    /** Blocking "I scanned your code" handshake; returns the reachable peer or null. */
    fun handshake(peer: PeerDevice, token: String, via: String = "qr"): PeerDevice? =
        client.handshake(peer, token, via)

    /** Wi-Fi Direct: calls the group owner and returns it as a peer, or null. */
    fun registerAt(ownerIp: String, token: String = "", onDeclined: () -> Unit = {}): PeerDevice? =
        client.register(ownerIp, core.port, token, onDeclined)

    /** Sends a read receipt when the user opens a conversation. */
    fun sendReadNotice(peer: PeerDevice) {
        scope.launch { client.sendRead(peer) }
    }

    /** Asks a device to send us a particular file. */
    fun enqueueRequest(peer: PeerDevice, text: String) {
        scope.launch { client.sendRequest(peer, text) }
    }

    fun enqueueText(peer: PeerDevice, text: String) {
        scope.launch {
            var result = client.sendText(peer, text)
            if (result == TextSendResult.FAILED) {
                // The device may have moved to another of its addresses; try
                // once more with what Core knows right now before giving up.
                val fresh = core.peers.value[peer.id]
                if (fresh != null && fresh != peer) result = client.sendText(fresh, text)
            }
            // A failed line stays visible as «ارسال نشد» instead of vanishing.
            core.addChat(
                peer.id,
                peer.name,
                fromMe = true,
                text = text,
                failed = result == TextSendResult.FAILED,
                read = result == TextSendResult.READ
            )
        }
    }

    fun onPeerAvailable(peer: PeerDevice) {
        val ready = synchronized(waitingLock) {
            val matches = waiting.filter { it.peer.id == peer.id }
            waiting.removeAll(matches)
            matches.toList()
        }
        ready.forEach { job ->
            job.lastTry = System.currentTimeMillis()
            markStatus(job.itemIds, TransferStatus.QUEUED, null)
            scope.launch { runJob(job.copy(peer = peer)) }
        }
    }

    /**
     * Peers stay visible in the list for a while, so a job that failed once
     * would otherwise wait for a disappear/reappear cycle. This retries quietly
     * in the background instead.
     */
    private fun retryWaiting() {
        val now = System.currentTimeMillis()
        val visible = core.peers.value
        val ready = synchronized(waitingLock) {
            val due = waiting.filter {
                visible.containsKey(it.peer.id) && now - it.lastTry > RETRY_DELAY_MS
            }
            due.forEach { it.lastTry = now }
            due.toList()
        }
        ready.forEach { job ->
            val fresh = visible[job.peer.id] ?: return@forEach
            scope.launch { runJob(job.copy(peer = fresh)) }
        }
    }

    fun retry(itemId: String) {
        val item = core.transferById(itemId) ?: return
        val peer = core.peers.value[item.peerId] ?: return
        if (item.direction != Direction.OUT) return
        val isUpdate = item.kind == "update"
        val file = OutgoingFile(
            // Same id as the history entry, so a retry resumes the partial
            // file that is already on the receiver.
            fileId = if (isUpdate) (item.sha256 ?: "").take(24).ifBlank { item.id } else item.id,
            name = item.fileName,
            size = item.size,
            mime = item.mime,
            uri = item.contentUri,
            path = item.localPath,
            sha256 = item.sha256
        )
        core.upsertTransfer(item.copy(status = TransferStatus.QUEUED, bytesDone = 0, error = null))
        scope.launch {
            runJob(
                Job(
                    peer = peer,
                    files = listOf(file),
                    kind = if (isUpdate) "update" else "file",
                    // A retried update must stay an update on the receiver too,
                    // otherwise it lands as a plain file and never installs.
                    update = if (isUpdate) updateFor(item) else null,
                    groupId = item.groupId,
                    groupName = item.groupName,
                    itemIds = listOf(item.id)
                )
            )
        }
    }

    /** Rebuilds the channel metadata for an update that is being retried. */
    private fun updateFor(item: TransferItem): UpdateMeta? {
        val channelId = item.channelId ?: return null
        val channel = core.channel(channelId) ?: return null
        val version = channel.versions.firstOrNull { it.sha256 == item.sha256 }
            ?: channel.versions.firstOrNull { it.fileName == item.fileName }
            ?: return null
        return UpdateMeta(
            channelId = channel.id,
            channelName = channel.name,
            versionCode = version.versionCode,
            versionName = version.versionName,
            changelog = version.changelog,
            packageName = channel.packageName,
            isAppUpdate = channel.packageName.isNotBlank() &&
                channel.packageName == core.context.packageName,
            sha256 = version.sha256
        )
    }

    private suspend fun runJob(job: Job) {
        val lock = locks.getOrPut(job.peer.id) { Mutex() }
        lock.withLock {
            var begun = false
            job.lastTry = System.currentTimeMillis()
            try {
                begun = true
                beginWork()
                markStatus(job.itemIds, TransferStatus.ACTIVE, null)
                val result = client.send(
                    peer = job.peer,
                    files = job.files,
                    kind = job.kind,
                    update = job.update,
                    groupId = job.groupId,
                    groupName = job.groupName
                ) { fileId, done, speed ->
                    onProgress(job, fileId, done, speed)
                }
                when (result) {
                    is SendResult.Success -> {
                        markStatus(job.itemIds, TransferStatus.DONE, null, done = true)
                        synchronized(waitingLock) { waiting.removeAll { it === job || it.itemIds == job.itemIds } }
                    }
                    is SendResult.Declined -> {
                        markStatus(job.itemIds, TransferStatus.DECLINED, "دریافت‌کننده رد کرد", done = true)
                        synchronized(waitingLock) { waiting.removeAll { it.itemIds == job.itemIds } }
                    }
                    is SendResult.Unreachable -> {
                        markStatus(job.itemIds, TransferStatus.WAITING_PEER, null)
                        synchronized(waitingLock) {
                            if (waiting.none { it.itemIds == job.itemIds }) waiting.add(job)
                        }
                    }
                    is SendResult.Failed -> {
                        if (result.retryable && job.attempts < MAX_AUTO_RETRIES) {
                            // Transient network trouble: try again shortly,
                            // picking up from the bytes the receiver already has.
                            markStatus(job.itemIds, TransferStatus.QUEUED, null)
                            val next = job.copy(attempts = job.attempts + 1)
                            scope.launch {
                                delay(RETRY_BACKOFF_MS * (job.attempts + 1))
                                runJob(next)
                            }
                        } else {
                            markStatus(job.itemIds, TransferStatus.FAILED, result.message, done = true)
                            synchronized(waitingLock) { waiting.removeAll { it.itemIds == job.itemIds } }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                runCatching {
                    markStatus(job.itemIds, TransferStatus.FAILED, e.message ?: "خطا", done = true)
                }
            } finally {
                runCatching { endWork() }
            }
        }
    }

    private fun beginWork() {
        if (activeJobs.incrementAndGet() == 1) {
            runCatching { acquireWake() }
            runCatching { TransferService.acquire(core.context) }
        }
    }

    private fun endWork() {
        if (activeJobs.decrementAndGet() <= 0) {
            activeJobs.set(0)
            runCatching { releaseWake() }
            runCatching { TransferService.release(core.context) }
        }
    }

    private fun onProgress(job: Job, fileId: String, done: Long, speed: Long) {
        val index = job.files.indexOfFirst { it.fileId == fileId }
        if (index < 0) return
        val itemId = job.itemIds.getOrNull(index) ?: return
        val item = core.transferById(itemId) ?: return
        if (item.status == TransferStatus.DONE || item.status == TransferStatus.FAILED) return
        core.upsertTransfer(
            item.copy(bytesDone = done, speed = speed, status = TransferStatus.ACTIVE)
        )
    }

    private fun markStatus(
        ids: List<String>,
        status: TransferStatus,
        error: String?,
        done: Boolean = false
    ) {
        ids.forEach { id ->
            val item = core.transferById(id) ?: return@forEach
            core.upsertTransfer(
                item.copy(
                    status = status,
                    error = error,
                    bytesDone = if (done && status == TransferStatus.DONE) item.size else item.bytesDone,
                    speed = if (done) 0 else item.speed,
                    finishedAt = if (done) System.currentTimeMillis() else item.finishedAt
                ),
                persist = done
            )
        }
    }

    private fun acquireWake() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = core.context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ghasedak:transfer")
            lock.setReferenceCounted(false)
            lock.acquire(30 * 60 * 1000L)
            wakeLock = lock
        }
    }

    private fun releaseWake() {
        runCatching { wakeLock?.release() }
        wakeLock = null
    }

    companion object {
        private const val RETRY_TICK_MS = 5000L
        private const val RETRY_DELAY_MS = 8000L
        private const val MAX_AUTO_RETRIES = 2
        private const val RETRY_BACKOFF_MS = 2500L
    }
}
