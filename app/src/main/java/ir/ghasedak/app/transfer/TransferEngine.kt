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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Outgoing transfer queue.
 *
 * One link per peer at a time (a phone Wi-Fi radio does not get faster with
 * parallel sockets), unlimited queued peers. Files whose peer is not on the
 * network wait for it and resume automatically when it appears.
 */
class TransferEngine(private val core: Core) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = TransferClient(core)
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val waiting = Collections.synchronizedList(mutableListOf<Job>())
    private var wakeLock: PowerManager.WakeLock? = null

    private data class Job(
        val peer: PeerDevice,
        val files: List<OutgoingFile>,
        val kind: String,
        val update: UpdateMeta?,
        val groupId: String?,
        val groupName: String?,
        val itemIds: List<String>
    )

    fun start() = Unit

    fun stop() {
        releaseWake()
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
            fileId = version.sha256.take(20).ifBlank { id },
            name = version.fileName,
            size = version.size,
            mime = "application/vnd.android.package-archive",
            path = file.absolutePath,
            sha256 = version.sha256
        )
        val job = Job(peer, listOf(outgoing), "update", update, null, null, listOf(id))
        scope.launch { runJob(job) }
    }

    fun enqueueText(peer: PeerDevice, text: String) {
        scope.launch {
            val ok = client.sendText(peer, text)
            if (ok) {
                core.addInbox(core.deviceId, "شما", text)
            }
        }
    }

    fun onPeerAvailable(peer: PeerDevice) {
        val ready = synchronized(waiting) {
            val matches = waiting.filter { it.peer.id == peer.id }
            waiting.removeAll(matches)
            matches.toList()
        }
        ready.forEach { job ->
            val updated = job.copy(peer = peer)
            markStatus(job.itemIds, TransferStatus.QUEUED, null)
            scope.launch { runJob(updated) }
        }
    }

    fun retry(itemId: String) {
        val item = core.transferById(itemId) ?: return
        val peer = core.peers.value[item.peerId] ?: return
        if (item.direction != Direction.OUT) return
        val path = item.localPath
        val uri = item.contentUri
        val file = OutgoingFile(
            fileId = UUID.randomUUID().toString().take(12),
            name = item.fileName,
            size = item.size,
            mime = item.mime,
            uri = uri,
            path = path,
            sha256 = item.sha256
        )
        core.upsertTransfer(item.copy(status = TransferStatus.QUEUED, bytesDone = 0, error = null))
        scope.launch {
            runJob(
                Job(
                    peer = peer,
                    files = listOf(file),
                    kind = if (item.kind == "update") "update" else "file",
                    update = null,
                    groupId = item.groupId,
                    groupName = item.groupName,
                    itemIds = listOf(item.id)
                )
            )
        }
    }

    private suspend fun runJob(job: Job) {
        val lock = locks.getOrPut(job.peer.id) { Mutex() }
        lock.withLock {
            acquireWake()
            try {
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
                    is SendResult.Success -> markStatus(job.itemIds, TransferStatus.DONE, null, done = true)
                    is SendResult.Declined -> markStatus(
                        job.itemIds, TransferStatus.DECLINED, "دریافت‌کننده رد کرد", done = true
                    )
                    is SendResult.Unreachable -> {
                        markStatus(job.itemIds, TransferStatus.WAITING_PEER, null)
                        synchronized(waiting) {
                            if (waiting.none { it.itemIds == job.itemIds }) waiting.add(job)
                        }
                    }
                    is SendResult.Failed -> markStatus(
                        job.itemIds, TransferStatus.FAILED, result.message, done = true
                    )
                }
            } catch (e: Exception) {
                markStatus(job.itemIds, TransferStatus.FAILED, e.message ?: "خطا", done = true)
            } finally {
                releaseWake()
            }
        }
    }

    private fun onProgress(job: Job, fileId: String, done: Long, speed: Long) {
        val index = job.files.indexOfFirst { it.fileId == fileId }
        if (index < 0) return
        val itemId = job.itemIds.getOrNull(index) ?: return
        val item = core.transferById(itemId) ?: return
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
}
