package com.xfergo.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class RemoteTransferFileSource(
    val name: String,
    val size: Long,
    val open: () -> InputStream
)

internal data class RemoteSavedTransferSummary(
    val transferId: String,
    val fileNames: List<String>,
    val totalBytes: Long,
    val createdAtMillis: Long
)

/**
 * Bridges Android file streams to the validated WebRTC transfer protocol.
 * Firebase is used only by RemoteSessionCoordinator for temporary signaling.
 */
internal class RemoteTransferFileBridge(
    context: Context,
    signaling: FirebaseRemoteSignaling,
    private val callbacks: Callbacks
) : AutoCloseable {
    interface Callbacks {
        fun onPairingReady(payload: String)
        fun onConnectionChanged(connected: Boolean)
        fun onIdentityAuthenticated() {}
        fun onSavedTransfersChanged(transfers: List<RemoteSavedTransferSummary>) {}
        fun onIncomingRequest(files: List<RemoteTransferManifest.FileEntry>)
        fun onProgress(sentOrReceived: Long, total: Long)
        fun onCompleted(receivedFiles: List<File>)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val senderStreamingStarted = AtomicBoolean(false)
    private val stager = SourceStager(appContext.filesDir)
    private val senderResumeStore = RemoteSenderResumeStore(
        File(appContext.filesDir, "remote-sender-resume"),
        File(appContext.filesDir, "xfergo-staging")
    )
    @Volatile private var persistedSenderTransferId: String? = null
    private val receivedDirectory = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "Received")
    private val remoteCheckpointStore = RemoteDurableCheckpointStore(
        File(receivedDirectory, ".xfergo-remote-checkpoints")
    )
    private val stagedSources = mutableListOf<SourceStager.StagedSource>()
    @Volatile private var coordinator: RemoteSessionCoordinator? = null
    @Volatile private var remotePeerFingerprint: String? = null
    @Volatile private var remoteDtlsFingerprint: String? = null
    @Volatile private var dataChannelOpen = false
    @Volatile private var identityHandshake: RemoteIdentityHandshake? = null
    @Volatile private var protocol: RemoteTransferProtocolController? = null
    @Volatile private var currentManifest: RemoteTransferManifest.Manifest? = null
    @Volatile private var receiveCheckpoint: RemoteDurableCheckpointStore.Snapshot? = null
    @Volatile private var receiving = false
    @Volatile private var receiveCompleted = false

    init {
        require(receivedDirectory.exists() || receivedDirectory.mkdirs()) {
            "Could not create XferGo received-files directory"
        }
        // Finalization copies are disposable; the durable checkpoint remains the recovery source.
        receivedDirectory.listFiles()?.filter { file ->
            file.isFile && file.name.matches(Regex("""\.xfergo-final-[0-9a-f-]{36}-[0-9]+\.tmp"""))
        }?.forEach { runCatching { it.delete() } }
        remoteCheckpointStore.cleanupExpired()
        coordinator = RemoteSessionCoordinator(appContext, signaling, object : RemoteSessionCoordinator.Callbacks {
            override fun onHostSessionReady(credentials: RemoteSessionSecurity.Credentials) {
                if (!closed.get()) callbacks.onPairingReady(RemotePairingQr.payload(credentials))
            }

            override fun onConnectionState(state: org.webrtc.PeerConnection.IceConnectionState) {
                callbacks.onConnectionChanged(
                    state == org.webrtc.PeerConnection.IceConnectionState.CONNECTED ||
                        state == org.webrtc.PeerConnection.IceConnectionState.COMPLETED
                )
            }

            override fun onDataChannelState(state: org.webrtc.DataChannel.State) {
                dataChannelOpen = state == org.webrtc.DataChannel.State.OPEN
                callbacks.onConnectionChanged(dataChannelOpen)
                if (dataChannelOpen) {
                    runCatching { identityHandshake?.start() }
                        .onFailure { reportError(it.message ?: "Could not start stable device identity verification") }
                } else if (state == org.webrtc.DataChannel.State.CLOSED &&
                    protocol?.currentState() in setOf(
                        RemoteTransferProtocolController.State.APPROVED,
                        RemoteTransferProtocolController.State.WAITING_FOR_APPROVAL,
                        RemoteTransferProtocolController.State.WAITING_FOR_RESUME,
                        RemoteTransferProtocolController.State.TRANSFERRING,
                        RemoteTransferProtocolController.State.FINALIZING
                    )
                ) {
                    reportError("Remote connection closed. Incomplete transfer data is retained for a fresh QR pairing.")
                }
            }

            override fun onRemotePeerFingerprint(fingerprint: String) {
                // DTLS fingerprint authenticates only this PeerConnection, never a saved device identity.
                remoteDtlsFingerprint = RemoteSdpFingerprint.normalizeSha256(fingerprint)
            }

            override fun onDataFrame(bytes: ByteArray) {
                if (closed.get()) return
                val identity = identityHandshake ?: return reportError("Remote identity handshake is not ready")
                try {
                    if (!identity.isAuthenticated()) {
                        if (!identity.consume(bytes)) {
                            reportError("Remote data arrived before stable device identity authentication")
                        }
                        return
                    }
                    if (identity.consume(bytes)) {
                        reportError("Unexpected repeated remote identity handshake frame")
                        return
                    }
                    val active = protocol ?: return reportError("Remote transfer protocol is not ready")
                    if (!active.handleIncomingFrame(bytes) &&
                        active.currentState() == RemoteTransferProtocolController.State.FAILED
                    ) {
                        reportError("Remote transfer protocol rejected an incoming frame")
                    }
                } catch (error: Exception) {
                    reportError(error.message ?: "Remote identity verification failed")
                }
            }

            override fun onError(message: String) = reportError(message)
        })
    }

    fun startHost() {
        checkOpen()
        check(protocol == null) { "Remote session has already started" }
        protocol = createProtocol(RemoteTransferProtocolController.Role.SENDER)
        identityHandshake = createIdentityHandshake(RemoteIdentityHandshake.Role.HOST)
        coordinator?.startHost() ?: error("Remote connection is unavailable")
    }

    fun join(payload: String) {
        checkOpen()
        check(protocol == null) { "Remote session has already started" }
        val credentials = RemotePairingQr.parse(payload)
        protocol = createProtocol(RemoteTransferProtocolController.Role.RECEIVER)
        identityHandshake = createIdentityHandshake(RemoteIdentityHandshake.Role.GUEST)
        coordinator?.joinAsGuest(credentials) ?: error("Remote connection is unavailable")
    }

    fun sendFiles(files: List<RemoteTransferFileSource>) {
        checkOpen()
        require(files.isNotEmpty()) { "Choose at least one file to send" }
        require(protocol?.currentState() == RemoteTransferProtocolController.State.IDLE) {
            "A remote transfer is already active or this device is not the sender"
        }
        require(identityHandshake?.isAuthenticated() == true) {
            "Stable remote device identity is not verified yet; wait for secure pairing to finish"
        }
        io.execute {
            try {
                val sources = files
                require(sources.isNotEmpty()) { "Choose at least one file to send" }
                require(sources.size <= RemoteTransferManifest.MAX_FILES) { "Select no more than 100 files" }
                val transferId = UUID.randomUUID().toString()
                val entries = sources.map { source ->
                    checkOpen()
                    val staged = stager.stage(source.name, source.size, source.open())
                    synchronized(stagedSources) { stagedSources.add(staged) }
                    RemoteTransferManifest.FileEntry(
                        staged.name,
                        staged.size,
                        staged.sha256.joinToString("") { "%02x".format(it) }
                    )
                }
                val manifest = RemoteTransferManifest.Manifest(transferId, entries)
                currentManifest = manifest
                val peerFingerprint = remotePeerFingerprint
                    ?: error("Secure remote peer identity is not ready; reconnect before sending")
                senderResumeStore.save(manifest, peerFingerprint, synchronized(stagedSources) { stagedSources.toList() })
                persistedSenderTransferId = transferId
                notifySavedTransfersChanged()
                // Every remote transfer negotiates committed offsets after receiver approval.
                // This also handles zero-byte files without waiting for a first data chunk.
                check(protocol!!.sendManifest(manifest, resume = true)) { "Could not start remote file transfer" }
            } catch (error: Exception) {
                reportError(error.message ?: "Could not prepare remote files")
                cleanupStaged()
            }
        }
    }

    fun pendingSenderTransfers(): List<RemoteSavedTransferSummary> =
        senderResumeStore.loadPendingRecords().map { record ->
            RemoteSavedTransferSummary(
                record.transferId,
                record.sources.map { it.name },
                record.sources.fold(0L) { total, source -> Math.addExact(total, source.size) },
                record.createdAtMillis
            )
        }

    fun canResumeSavedTransfer(transferId: String): Boolean =
        !closed.get() && persistedSenderTransferId != transferId &&
            protocol?.currentState() == RemoteTransferProtocolController.State.IDLE &&
            identityHandshake?.isAuthenticated() == true

    private fun notifySavedTransfersChanged() {
        if (!closed.get()) callbacks.onSavedTransfersChanged(pendingSenderTransfers())
    }

    fun resumeSavedTransfer(transferId: String) {
        checkOpen()
        require(protocol?.currentState() == RemoteTransferProtocolController.State.IDLE) {
            "A remote transfer is already active or this device is not the sender"
        }
        require(identityHandshake?.isAuthenticated() == true) {
            "Verify the new QR pairing before resuming a saved transfer"
        }
        val peerFingerprint = remotePeerFingerprint
            ?: error("Verified remote device identity is unavailable")
        val restored = senderResumeStore.restore(transferId, peerFingerprint)
            ?: error("Saved transfer cannot be restored for this device or peer")
        synchronized(stagedSources) {
            require(stagedSources.isEmpty()) { "Another staged transfer is already loaded" }
            stagedSources.addAll(restored.stagedSources)
        }
        currentManifest = restored.manifest
        persistedSenderTransferId = restored.manifest.transferId
        senderStreamingStarted.set(false)
        check(protocol?.sendManifest(restored.manifest, resume = true) == true) {
            "Could not request approval to resume the saved transfer"
        }
    }

    fun cancelSavedTransfer(transferId: String): Boolean {
        checkOpen()
        if (persistedSenderTransferId == transferId) {
            protocol?.cancel()
            cleanupStaged()
            return true
        }
        val deleted = senderResumeStore.delete(transferId, deleteStagedSources = true)
        notifySavedTransfersChanged()
        return deleted
    }

    fun approveIncoming(): Boolean {
        checkOpen()
        val manifest = currentManifest ?: return false
        if (!receiving) {
            val localFingerprint = RemoteDeviceIdentity.getOrCreate(appContext).fingerprint
            val peerFingerprint = remotePeerFingerprint
                ?: error("Verified remote device identity is unavailable")
            val snapshot = remoteCheckpointStore.load(manifest, localFingerprint, peerFingerprint)
                ?: remoteCheckpointStore.create(manifest, localFingerprint, peerFingerprint)
            val totalBytes = manifest.files.fold(0L) { total, entry -> Math.addExact(total, entry.size) }
            val committedBytes = snapshot.offsets.fold(0L) { total, offset -> Math.addExact(total, offset) }
            val requiredRemaining = (totalBytes - committedBytes).coerceAtLeast(0L)
            val availableBytes = android.os.StatFs(receivedDirectory.absolutePath).availableBytes
            require(requiredRemaining <= availableBytes) {
                "Not enough storage to continue. Need $requiredRemaining bytes, available $availableBytes bytes."
            }
            receiveCheckpoint = snapshot
            receiving = true
        }
        return protocol?.approveIncoming() ?: false
    }

    fun declineIncoming(): Boolean = protocol?.declineIncoming() ?: false

    fun cancel(): Boolean = protocol?.cancel() ?: false

    private fun createIdentityHandshake(role: RemoteIdentityHandshake.Role) : RemoteIdentityHandshake {
        val localIdentity = RemoteDeviceIdentity.getOrCreate(appContext)
        return RemoteIdentityHandshake(
            role = role,
            identity = localIdentity,
            sign = { challenge -> RemoteDeviceIdentity.signChallenge(challenge) },
            sendFrame = { bytes -> coordinator?.sendFrame(bytes) == true },
            onAuthenticated = { fingerprint ->
                remotePeerFingerprint = fingerprint
                if (!closed.get()) callbacks.onIdentityAuthenticated()
            }
        )
    }

    private fun createProtocol(role: RemoteTransferProtocolController.Role) =
        RemoteTransferProtocolController(
            role = role,
            sendFrame = { bytes -> coordinator?.sendFrame(bytes) == true },
            callbacks = object : RemoteTransferProtocolController.Callbacks {
                override fun onIncomingManifest(manifest: RemoteTransferManifest.Manifest) {
                    currentManifest = manifest
                    callbacks.onIncomingRequest(manifest.files)
                }

                override fun onIncomingChunk(chunk: RemoteDataFrame.Chunk) {
                    val current = currentManifest ?: error("Remote manifest is missing")
                    val localFingerprint = RemoteDeviceIdentity.getOrCreate(appContext).fingerprint
                    val peerFingerprint = remotePeerFingerprint
                        ?: error("Verified remote device identity is unavailable")
                    val snapshot = remoteCheckpointStore.append(
                        current, localFingerprint, peerFingerprint,
                        chunk.fileIndex, chunk.offset, chunk.payload
                    )
                    receiveCheckpoint = snapshot
                    val completedBefore = current.files.take(chunk.fileIndex).sumOf { it.size }
                    callbacks.onProgress(
                        completedBefore + chunk.offset + chunk.payload.size,
                        current.files.sumOf { it.size }
                    )
                    val complete = snapshot.offsets.indices.all { index ->
                        snapshot.offsets[index] == current.files[index].size
                    }
                    if (complete) protocol?.finishReceiving()
                }

                override fun onResumeRequested(manifest: RemoteTransferManifest.Manifest) {
                    io.execute {
                        try {
                            val snapshot = receiveCheckpoint
                                ?: error("Approved receiver checkpoint is unavailable")
                            require(snapshot.transferId == manifest.transferId)
                            val digestStates = snapshot.partialFiles.mapIndexed { index, file ->
                                val digest = java.security.MessageDigest.getInstance("SHA-256")
                                var remaining = snapshot.offsets[index]
                                file.inputStream().buffered().use { input ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (remaining > 0L) {
                                        val wanted = minOf(buffer.size.toLong(), remaining).toInt()
                                        val count = input.read(buffer, 0, wanted)
                                        if (count < 0) error("Saved receiver checkpoint is shorter than its committed offset")
                                        if (count > 0) {
                                            digest.update(buffer, 0, count)
                                            remaining -= count
                                        } else {
                                            val single = input.read()
                                            if (single < 0) error("Saved receiver checkpoint is shorter than its committed offset")
                                            digest.update(single.toByte())
                                            remaining--
                                        }
                                    }
                                }
                                digest
                            }
                            check(protocol?.sendResumeResponse(snapshot.offsets, digestStates) == true) {
                                "Could not return verified receiver resume offsets"
                            }
                        } catch (error: Exception) {
                            reportError(error.message ?: "Could not restore receiver checkpoint")
                            protocol?.cancel()
                        }
                    }
                }

                override fun onStateChanged(state: RemoteTransferProtocolController.State) {
                    when (state) {
                        RemoteTransferProtocolController.State.APPROVED,
                        RemoteTransferProtocolController.State.TRANSFERRING -> {
                            if (role == RemoteTransferProtocolController.Role.SENDER &&
                                senderStreamingStarted.compareAndSet(false, true)
                            ) {
                                io.execute { streamStagedFiles() }
                            }
                        }
                        RemoteTransferProtocolController.State.FINALIZING -> {
                            if (role == RemoteTransferProtocolController.Role.RECEIVER) {
                                io.execute { runCatching { finalizeReceivedFiles() }
                                    .onFailure { reportError(it.message ?: "Could not finalize received files") } }
                            }
                        }
                        RemoteTransferProtocolController.State.COMPLETED -> {
                            if (role == RemoteTransferProtocolController.Role.SENDER) {
                                cleanupStaged()
                                callbacks.onCompleted(emptyList())
                            }
                        }
                        RemoteTransferProtocolController.State.FAILED -> reportError("Remote transfer failed validation")
                        RemoteTransferProtocolController.State.DECLINED -> {
                            if (role == RemoteTransferProtocolController.Role.SENDER) cleanupStaged()
                            reportError("Receiver declined the transfer")
                        }
                        RemoteTransferProtocolController.State.CANCELLED -> {
                            if (role == RemoteTransferProtocolController.Role.SENDER) cleanupStaged()
                            else cleanupReceiverCheckpoint()
                            reportError("Remote transfer cancelled")
                        }
                        else -> Unit
                    }
                }

                override fun onError(message: String) = reportError(message)
            }
        )

    private fun streamStagedFiles() {
        val manifest = currentManifest ?: return
        val sources = synchronized(stagedSources) { stagedSources.toList() }
        try {
            val totalBytes = sources.sumOf { it.size }
            var completedBefore = 0L
            sources.forEachIndexed { index, staged ->
                staged.file.inputStream().buffered().use { input ->
                    var offset = protocol?.currentSendOffset(index) ?: 0L
                    require(offset in 0L..staged.size) { "Saved sender offset is outside the staged file" }
                    var toSkip = offset
                    while (toSkip > 0L) {
                        val skipped = input.skip(toSkip)
                        if (skipped > 0L) toSkip -= skipped
                        else {
                            if (input.read() < 0) error("Staged file is shorter than its saved resume offset")
                            toSkip--
                        }
                    }
                    val buffer = ByteArray(RemoteDataFrame.MAX_CHUNK_BYTES)
                    while (offset < staged.size) {
                        checkSenderTransferActive()
                        val wanted = minOf(buffer.size.toLong(), staged.size - offset).toInt()
                        var count = 0
                        while (count < wanted) {
                            val read = input.read(buffer, count, wanted - count)
                            if (read < 0) error("Staged file became shorter before sending")
                            count += read
                        }
                        val chunk = RemoteDataFrame.Chunk(
                            manifest.transferId, index, offset, buffer.copyOf(count)
                        )
                        var accepted = false
                        var attempts = 0
                        while (!accepted && attempts < MAX_SEND_RETRIES) {
                            checkSenderTransferActive()
                            accepted = protocol?.sendChunk(chunk) == true
                            if (!accepted) {
                                attempts++
                                Thread.sleep(RETRY_DELAY_MS)
                            }
                        }
                        check(accepted) { "Remote DataChannel remained unavailable while sending" }
                        offset += count
                        callbacks.onProgress(completedBefore + offset, totalBytes)
                    }
                }
                completedBefore += staged.size
            }
        } catch (error: Exception) {
            // A transport failure must preserve the staged session for a fresh QR pairing and explicit approval.
            // Terminal states already report their own reason through onStateChanged.
            if (protocol?.currentState() !in setOf(
                    RemoteTransferProtocolController.State.CANCELLED,
                    RemoteTransferProtocolController.State.DECLINED,
                    RemoteTransferProtocolController.State.COMPLETED,
                    RemoteTransferProtocolController.State.FAILED
                )
            ) {
                reportError(error.message ?: "Remote file sending failed")
            }
        }
    }

    private fun checkSenderTransferActive() {
        checkOpen()
        check(dataChannelOpen) { "Remote DataChannel is closed. Saved transfer is retained for a fresh QR pairing." }
        val current = protocol?.currentState()
        check(current !in setOf(
            RemoteTransferProtocolController.State.CANCELLED,
            RemoteTransferProtocolController.State.DECLINED,
            RemoteTransferProtocolController.State.COMPLETED,
            RemoteTransferProtocolController.State.FAILED
        )) { "Remote sender transfer is no longer active" }
    }

    private fun finalizeReceivedFiles() {
        val manifest = currentManifest ?: return
        val snapshot = receiveCheckpoint ?: error("Remote receive checkpoint is missing")
        val output = mutableListOf<File>()
        manifest.files.forEachIndexed { index, entry ->
            val part = snapshot.partialFiles[index]
            require(part.isFile && part.length() == entry.size) {
                "Remote partial file size does not match the manifest"
            }
            require(hashFile(part) == entry.sha256) {
                "Remote received file SHA-256 verification failed"
            }
        }
        manifest.files.forEachIndexed { index, entry ->
            val part = snapshot.partialFiles[index]
            val temporary = File(receivedDirectory, ".xfergo-final-${manifest.transferId}-$index.tmp")
            val target = uniqueTarget(entry.name)
            try {
                part.inputStream().buffered().use { input ->
                    FileOutputStream(temporary).use { stream ->
                        input.copyTo(stream, 64 * 1024)
                        stream.fd.sync()
                    }
                }
                require(temporary.length() == entry.size && hashFile(temporary) == entry.sha256) {
                    "Finalized copy verification failed for ${entry.name}"
                }
                require(temporary.renameTo(target)) { "Could not finalize received file: ${entry.name}" }
                output += target
            } catch (error: Exception) {
                runCatching { temporary.delete() }
                throw error
            }
        }
        check(protocol?.confirmReceivingCompleted() == true) {
            "Could not confirm finalized files to the sender"
        }
        remoteCheckpointStore.delete(manifest.transferId)
        receiveCheckpoint = null
        receiveCompleted = true
        callbacks.onCompleted(output)
    }

    private fun hashFile(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count > 0) digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun cleanupReceiverCheckpoint() {
        val id = receiveCheckpoint?.transferId ?: currentManifest?.transferId
        if (id != null) remoteCheckpointStore.delete(id)
        receiveCheckpoint = null
        receiving = false
    }

    private fun uniqueTarget(name: String): File {
        var target = File(receivedDirectory, name)
        if (!target.exists()) return target
        val base = name.substringBeforeLast('.', name)
        val extension = name.substringAfterLast('.', "")
        var index = 1
        do {
            val suffix = if (extension.isBlank()) "" else ".$extension"
            target = File(receivedDirectory, "$base ($index)$suffix")
            index++
        } while (target.exists())
        return target
    }

    private fun cleanupStaged() {
        val transferId = persistedSenderTransferId
        if (transferId != null) {
            senderResumeStore.delete(transferId, deleteStagedSources = true)
            persistedSenderTransferId = null
        } else {
            val copy = synchronized(stagedSources) {
                stagedSources.toList().also { stagedSources.clear() }
            }
            copy.forEach { stager.delete(it) }
        }
        synchronized(stagedSources) { stagedSources.clear() }
        notifySavedTransfersChanged()
    }

    private fun reportError(message: String) {
        if (!closed.get()) callbacks.onError(message)
    }

    private fun checkOpen() {
        check(!closed.get()) { "Remote transfer is closed" }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        io.shutdownNow()
        // Keep a successfully persisted sender session across Activity/service teardown.
        // Completion, explicit cancellation or receiver decline removes it instead.
        if (persistedSenderTransferId == null) cleanupStaged()
        // Incomplete receiver checkpoints intentionally survive bridge/activity teardown.
        coordinator?.close()
        coordinator = null
    }

    companion object {
        private const val MAX_SEND_RETRIES = 600
        private const val RETRY_DELAY_MS = 100L
    }
}
