package com.xfergo.app

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal data class RemoteTransferFileSource(
    val name: String,
    val size: Long,
    val open: () -> InputStream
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
        fun onIncomingRequest(files: List<RemoteTransferManifest.FileEntry>)
        fun onProgress(sentOrReceived: Long, total: Long)
        fun onCompleted(receivedFiles: List<File>)
        fun onError(message: String)
    }

    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val io: ExecutorService = Executors.newSingleThreadExecutor()
    private val stager = SourceStager(appContext.filesDir)
    private val senderResumeStore = RemoteSenderResumeStore(
        File(appContext.filesDir, "remote-sender-resume"),
        File(appContext.filesDir, "xfergo-staging")
    )
    @Volatile private var persistedSenderTransferId: String? = null
    private val receivedDirectory = File(appContext.getExternalFilesDir(null) ?: appContext.filesDir, "Received")
    private val partialFiles = mutableMapOf<Int, RandomAccessFile>()
    private val stagedSources = mutableListOf<SourceStager.StagedSource>()
    @Volatile private var coordinator: RemoteSessionCoordinator? = null
    @Volatile private var remotePeerFingerprint: String? = null
    @Volatile private var remoteDtlsFingerprint: String? = null
    @Volatile private var identityHandshake: RemoteIdentityHandshake? = null
    @Volatile private var protocol: RemoteTransferProtocolController? = null
    @Volatile private var currentManifest: RemoteTransferManifest.Manifest? = null
    @Volatile private var receiveDirectory: File? = null
    @Volatile private var receiving = false
    @Volatile private var receiveCompleted = false

    init {
        require(receivedDirectory.exists() || receivedDirectory.mkdirs()) {
            "Could not create XferGo received-files directory"
        }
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
                callbacks.onConnectionChanged(state == org.webrtc.DataChannel.State.OPEN)
                if (state == org.webrtc.DataChannel.State.OPEN) {
                    runCatching { identityHandshake?.start() }
                        .onFailure { reportError(it.message ?: "Could not start stable device identity verification") }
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
                val sources = files.filter { it.size > 0L }
                require(sources.isNotEmpty()) { "Empty files cannot be sent in this transfer" }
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
                check(protocol!!.sendManifest(manifest)) { "Could not start remote file transfer" }
            } catch (error: Exception) {
                reportError(error.message ?: "Could not prepare remote files")
                cleanupStaged()
            }
        }
    }

    fun approveIncoming(): Boolean {
        checkOpen()
        val manifest = currentManifest ?: return false
        if (!receiving) {
            val folder = File(receivedDirectory, "Remote-${manifest.transferId}")
            require(folder.exists() || folder.mkdirs()) { "Could not prepare remote receive folder" }
            val opened = mutableListOf<RandomAccessFile>()
            try {
                manifest.files.forEachIndexed { index, entry ->
                    val part = File(folder, "${index}-${entry.name}.part")
                    opened += RandomAccessFile(part, "rw").apply { setLength(0L) }
                }
                synchronized(partialFiles) {
                    opened.forEachIndexed { index, file -> partialFiles[index] = file }
                }
                receiveDirectory = folder
                receiving = true
            } catch (error: Exception) {
                opened.forEach { runCatching { it.close() } }
                folder.deleteRecursively()
                throw error
            }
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
            onAuthenticated = { fingerprint -> remotePeerFingerprint = fingerprint }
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
                    val file = synchronized(partialFiles) { partialFiles[chunk.fileIndex] }
                        ?: error("Remote destination file is not ready")
                    file.seek(chunk.offset)
                    file.write(chunk.payload)
                    val current = currentManifest ?: return
                    val completedBefore = current.files.take(chunk.fileIndex).sumOf { it.size }
                    callbacks.onProgress(
                        completedBefore + chunk.offset + chunk.payload.size,
                        current.files.sumOf { it.size }
                    )
                    val complete = current.files.indices.all { index ->
                        val destination = synchronized(partialFiles) { partialFiles[index] }
                        destination != null && destination.length() == current.files[index].size
                    }
                    if (complete) {
                        synchronized(partialFiles) { partialFiles.values.forEach { it.fd.sync() } }
                        if (protocol?.finishReceiving() == true) finalizeReceivedFiles()
                    }
                }

                override fun onStateChanged(state: RemoteTransferProtocolController.State) {
                    when (state) {
                        RemoteTransferProtocolController.State.APPROVED -> {
                            if (role == RemoteTransferProtocolController.Role.SENDER) {
                                io.execute { streamStagedFiles() }
                            }
                        }
                        RemoteTransferProtocolController.State.COMPLETED -> {
                            if (role == RemoteTransferProtocolController.Role.SENDER) {
                                cleanupStaged()
                                callbacks.onCompleted(emptyList())
                            }
                        }
                        RemoteTransferProtocolController.State.FAILED -> reportError("Remote transfer failed validation")
                        RemoteTransferProtocolController.State.DECLINED -> reportError("Receiver declined the transfer")
                        RemoteTransferProtocolController.State.CANCELLED -> {
                            cleanupStaged()
                            reportError("Remote transfer cancelled")
                        }
                        RemoteTransferProtocolController.State.DECLINED -> {
                            cleanupStaged()
                            reportError("Receiver declined the transfer")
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
                    var offset = 0L
                    val buffer = ByteArray(RemoteDataFrame.MAX_CHUNK_BYTES)
                    while (offset < staged.size) {
                        checkOpen()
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
                            checkOpen()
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
            reportError(error.message ?: "Remote file sending failed")
            protocol?.cancel()
        }
    }

    private fun finalizeReceivedFiles() {
        val manifest = currentManifest ?: return
        val folder = receiveDirectory ?: return
        val output = mutableListOf<File>()
        synchronized(partialFiles) {
            manifest.files.forEachIndexed { index, entry ->
                val handle = partialFiles[index] ?: error("Remote file handle is missing")
                handle.fd.sync()
                handle.close()
                val part = File(folder, "${index}-${entry.name}.part")
                val target = uniqueTarget(entry.name)
                require(part.renameTo(target)) { "Could not finalize received file: ${entry.name}" }
                output += target
            }
            partialFiles.clear()
        }
        receiveCompleted = true
        runCatching { folder.delete() }
        callbacks.onCompleted(output)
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
        synchronized(partialFiles) {
            partialFiles.values.forEach { runCatching { it.close() } }
            partialFiles.clear()
        }
        // Keep a successfully persisted sender session across Activity/service teardown.
        // Completion, explicit cancellation or receiver decline removes it instead.
        if (persistedSenderTransferId == null) cleanupStaged()
        if (!receiveCompleted) runCatching { receiveDirectory?.deleteRecursively() }
        coordinator?.close()
        coordinator = null
    }

    companion object {
        private const val MAX_SEND_RETRIES = 600
        private const val RETRY_DELAY_MS = 100L
    }
}
