package com.xfergo.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.EOFException
import java.net.Socket
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.security.MessageDigest

internal fun isAbandonedReceivePartialExpired(
    lastModifiedMillis: Long,
    nowMillis: Long,
    retentionMillis: Long = TimeUnit.DAYS.toMillis(7)
): Boolean {
    require(retentionMillis > 0L)
    return lastModifiedMillis > 0L &&
        nowMillis >= lastModifiedMillis &&
        nowMillis - lastModifiedMillis > retentionMillis
}

/**
 * TLS-protected LAN transfer. Both phones must share a Wi-Fi/hotspot network.
 * The receiver certificate fingerprint is verified by the sender before any protocol data is exchanged.
 */
object LocalTransferEngine {
    const val DEFAULT_PORT = 43821
    private const val MAGIC = 0x58464731
    private const val MAX_FILES = 100
    private const val BUFFER_SIZE = 64 * 1024
    private const val MAX_PIN_ATTEMPTS = 5
    private const val PIN_LOCKOUT_MILLIS = 60_000L

    data class IncomingFile(val name: String, val size: Long)

    private class PinAttemptLimiter {
        private var failedAttempts = 0
        private var blockedUntilMillis = 0L

        @Synchronized
        fun ensureAllowed(nowMillis: Long = System.currentTimeMillis()) {
            if (nowMillis < blockedUntilMillis) {
                val seconds = ((blockedUntilMillis - nowMillis + 999L) / 1000L).coerceAtLeast(1L)
                throw SecurityException("Too many incorrect PIN attempts. Try again in $seconds seconds.")
            }
            if (blockedUntilMillis != 0L) {
                failedAttempts = 0
                blockedUntilMillis = 0L
            }
        }

        @Synchronized
        fun verify(presentedPin: String, expectedPin: String) {
            ensureAllowed()
            val matches = MessageDigest.isEqual(
                presentedPin.toByteArray(Charsets.UTF_8),
                expectedPin.toByteArray(Charsets.UTF_8)
            )
            if (matches) {
                failedAttempts = 0
                return
            }
            failedAttempts++
            if (failedAttempts >= MAX_PIN_ATTEMPTS) {
                blockedUntilMillis = System.currentTimeMillis() + PIN_LOCKOUT_MILLIS
                throw SecurityException("Too many incorrect PIN attempts. Receiver locked for 60 seconds.")
            }
            val remaining = MAX_PIN_ATTEMPTS - failedAttempts
            throw SecurityException("Incorrect pairing PIN. $remaining attempt(s) remaining before a 60-second lockout.")
        }
    }

    class TransferTask internal constructor() {
        private val cancelled = AtomicBoolean(false)
        private val paused = AtomicBoolean(false)
        @Volatile private var activeSocket: Socket? = null

        fun pause() { if (!cancelled.get()) paused.set(true) }
        fun resume() { paused.set(false) }
        fun isPaused(): Boolean = paused.get()

        internal fun awaitIfPaused() {
            while (paused.get()) {
                checkActive()
                Thread.sleep(100)
            }
        }

        fun cancel() {
            if (cancelled.compareAndSet(false, true)) {
                runCatching { activeSocket?.close() }
            }
        }

        internal fun checkActive() {
            if (cancelled.get()) throw InterruptedException("Transfer cancelled")
        }

        internal fun attach(socket: Socket) {
            activeSocket = socket
            if (cancelled.get()) runCatching { socket.close() }
        }

        internal fun detach(socket: Socket) {
            if (activeSocket === socket) activeSocket = null
        }
    }

    class ReceiverTask internal constructor(private val listener: SSLServerSocket) {
        private val activeSocket = AtomicReference<SSLSocket?>(null)
        private val activeApproval = AtomicReference<((Boolean) -> Unit)?>(null)
        private val currentCancelled = AtomicBoolean(false)

        fun cancelCurrentTransfer() {
            currentCancelled.set(true)
            activeApproval.getAndSet(null)?.invoke(false)
            runCatching { activeSocket.get()?.close() }
        }

        fun stop() {
            cancelCurrentTransfer()
            runCatching { listener.close() }
        }

        internal fun attach(socket: SSLSocket) { activeSocket.set(socket) }
        internal fun detach(socket: SSLSocket) { activeSocket.compareAndSet(socket, null) }
        internal fun setApproval(action: ((Boolean) -> Unit)?) { activeApproval.set(action) }
        internal fun wasCancelled(): Boolean = currentCancelled.getAndSet(false)
        internal fun clearCancellation() { currentCancelled.set(false) }
    }

    fun startReceiver(
        context: Context,
        pin: String,
        onRequest: (List<IncomingFile>, (Boolean) -> Unit) -> Unit,
        onComplete: (List<File>) -> Unit,
        onError: (String) -> Unit,
        onReceiveProgress: (String, Long, Long, Long, Long, Long, Long) -> Unit = { _, _, _, _, _, _, _ -> },
        port: Int = DEFAULT_PORT,
        expectedQrNonce: String? = null,
        expectedQrExpiryEpochSeconds: Long? = null
    ): ReceiverTask {
        require(pin.length == 6 && pin.all { it.isDigit() }) { "PIN must be 6 digits" }
        require((expectedQrNonce == null) == (expectedQrExpiryEpochSeconds == null)) { "QR nonce and expiry must be supplied together" }
        val qrNonceConsumed = AtomicBoolean(false)
        val pinAttemptLimiter = PinAttemptLimiter()
        cleanupAbandonedReceiveFiles(context.applicationContext)
        val server = TlsIdentity.serverContext(context).serverSocketFactory.createServerSocket(port) as SSLServerSocket
        val receiverTask = ReceiverTask(server)
        Thread {
            server.use { listener ->
                while (!listener.isClosed) {
                    val accepted = try {
                        listener.accept() as SSLSocket
                    } catch (e: Exception) {
                        if (!listener.isClosed) {
                            onError("LISTENER_STOPPED: ${e.message ?: "Could not accept connections"}")
                        }
                        break
                    }
                    receiverTask.attach(accepted)
                    accepted.use { socket ->
                        try {
                            socket.soTimeout = 60_000
                            socket.startHandshake()
                            receiveOne(context.applicationContext, socket, pin, onRequest, onComplete, onReceiveProgress, expectedQrNonce, expectedQrExpiryEpochSeconds, qrNonceConsumed, pinAttemptLimiter, receiverTask)
                            receiverTask.clearCancellation()
                        } catch (e: Exception) {
                            if (!listener.isClosed && !receiverTask.wasCancelled()) {
                                onError("Connection failed: ${e.message ?: "Receive failed"}. Receiver is still listening.")
                            } else {
                                receiverTask.wasCancelled()
                            }
                        } finally {
                            receiverTask.setApproval(null)
                            receiverTask.detach(socket)
                        }
                    }
                }
            }
        }.apply { name = "XferGo-Receiver"; isDaemon = true }.start()
        return receiverTask
    }

    private fun receiveOne(
        context: Context,
        socket: Socket,
        expectedPin: String,
        onRequest: (List<IncomingFile>, (Boolean) -> Unit) -> Unit,
        onComplete: (List<File>) -> Unit,
        onReceiveProgress: (String, Long, Long, Long, Long, Long, Long) -> Unit,
        expectedQrNonce: String?,
        expectedQrExpiryEpochSeconds: Long?,
        qrNonceConsumed: AtomicBoolean,
        pinAttemptLimiter: PinAttemptLimiter,
        receiverTask: ReceiverTask
    ) {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        pinAttemptLimiter.ensureAllowed()
        require(input.readInt() == MAGIC) { "Unsupported XferGo connection" }
        val presentedQrNonce = input.readUTF()
        val usesQrPairing = presentedQrNonce.isNotEmpty()
        if (usesQrPairing) {
            require(expectedQrNonce != null && expectedQrExpiryEpochSeconds != null) { "This receiver has no active QR pairing session" }
            require(presentedQrNonce == expectedQrNonce) { "Pairing QR is no longer active. Scan the latest QR code." }
            require(System.currentTimeMillis() / 1000L <= expectedQrExpiryEpochSeconds) { "Pairing QR has expired. Scan the latest QR code." }
        }
        pinAttemptLimiter.verify(input.readUTF(), expectedPin)
        // Parse and validate the complete version/count header before consuming a QR nonce.
        // This keeps a malformed or unsupported protocol probe from burning a valid QR session.
        val protocolHeader = TransferProtocol.readHeader(input, MAX_FILES)
        if (!protocolHeader.isLegacy) {
            output.writeByte(TransferProtocol.VERSIONED_HEADER_ACK)
            output.flush()
        }
        if (usesQrPairing) {
            require(qrNonceConsumed.compareAndSet(false, true)) { "Pairing QR has already been used. Refresh the QR code." }
        }
        val chunkedTransfer = protocolHeader.capabilities and TransferProtocol.CHUNKED_TRANSFER_CAPABILITY != 0
        val resumeHandshakeEnabled = protocolHeader.capabilities and TransferProtocol.RESUME_HANDSHAKE_CAPABILITY != 0
        val negotiatedTransferId = if (chunkedTransfer) input.readUTF().also { id ->
            require(runCatching { java.util.UUID.fromString(id).toString() == id }.getOrDefault(false)) { "Invalid transfer ID" }
        } else null
        val count = protocolHeader.fileCount
        val entries = ArrayList<IncomingFile>(count)
        repeat(count) {
            val name = input.readUTF().take(240)
            val size = input.readLong()
            require(size >= 0) { "Invalid file size" }
            entries += IncomingFile(name, size)
        }

        val approval = CompletableFuture<Boolean>()
        receiverTask.setApproval { accepted -> approval.complete(accepted) }
        onRequest(entries) { accepted -> approval.complete(accepted) }
        val accepted = approval.get(60, TimeUnit.SECONDS)
        receiverTask.setApproval(null)

        // Check storage before accepting payload bytes so a low-storage device does not
        // receive a partial file and waste the sender's time/data.
        val directory = File(context.getExternalFilesDir(null), "Received").apply {
            if (!exists() && !mkdirs()) error("Could not create XferGo Received folder")
            require(isDirectory) { "XferGo Received path is not a directory" }
        }
        val totalBytes = entries.fold(0L) { total, entry -> Math.addExact(total, entry.size) }
        val availableBytes = android.os.StatFs(directory.absolutePath).availableBytes
        val rejectionReason = when {
            !accepted -> "Transfer declined by receiver"
            !resumeHandshakeEnabled && totalBytes > availableBytes -> "Not enough storage. Need " +
                formatByteCount(totalBytes) + ", available " + formatByteCount(availableBytes) + "."
            else -> null
        }
        output.writeBoolean(rejectionReason == null)
        if (rejectionReason != null) output.writeUTF(rejectionReason)
        output.flush()
        if (rejectionReason != null) {
            if (accepted) throw IllegalStateException(rejectionReason)
            return
        }
        // Keep the approved transfer socket open while the sender pauses/resumes.
        socket.soTimeout = 0

        val saved = ArrayList<File>(count)
        val buffer = ByteArray(BUFFER_SIZE)
        val resumeStore = if (chunkedTransfer) {
            ResumeManifestStore(File(context.filesDir, "xfergo-resume")).also { it.cleanupExpired() }
        } else null
        val receiverFingerprint = if (chunkedTransfer) {
            TlsIdentity.fingerprint(TlsIdentity.ensureIdentity(context))
        } else ""
        val resumeRequest = if (resumeHandshakeEnabled) ResumeHandshake.readRequest(input) else null
        val resumeInspection = resumeRequest?.let { request ->
            require(request.transferId == negotiatedTransferId) { "Resume transfer ID mismatch" }
            require(request.receiverFingerprint == receiverFingerprint) { "Resume request targets a different receiver" }
            require(request.files.size == entries.size) { "Resume file list mismatch" }
            request.files.forEachIndexed { index, identity ->
                require(identity.index == index) { "Resume file index mismatch" }
                require(identity.name == safeReceivedFileName(entries[index].name)) { "Resume file name mismatch" }
                require(identity.size == entries[index].size) { "Resume file size mismatch" }
            }
            val inspection = ReceiverResumeCoordinator(directory, resumeStore!!, receiverFingerprint).inspect(request)
            val completedBytes = if (inspection.response.decision == ResumeHandshake.Decision.RESUME) {
                entries.take(inspection.response.fileIndex).sumOf { it.size } + inspection.response.offset
            } else 0L
            val requiredRemaining = (totalBytes - completedBytes).coerceAtLeast(0L)
            val currentAvailable = android.os.StatFs(directory.absolutePath).availableBytes
            val response = if (inspection.response.decision != ResumeHandshake.Decision.REJECT &&
                requiredRemaining > currentAvailable
            ) {
                ResumeHandshake.Response(
                    ResumeHandshake.Decision.REJECT, request.transferId, -1, 0L,
                    "Not enough storage to continue. Need " + formatByteCount(requiredRemaining) +
                        ", available " + formatByteCount(currentAvailable) + "."
                )
            } else inspection.response
            ResumeHandshake.writeResponse(output, response, request)
            require(response.decision != ResumeHandshake.Decision.REJECT) {
                response.reason.ifBlank { "Receiver could not resume this transfer" }
            }
            inspection.copy(response = response)
        }
        var totalReceived = 0L
        val transferStartedAtNanos = System.nanoTime()
        val resumeFileIndex = resumeInspection?.response?.let { response ->
            when (response.decision) {
                ResumeHandshake.Decision.RESUME -> response.fileIndex
                ResumeHandshake.Decision.COMPLETE -> entries.size
                else -> null
            }
        }
        val resumeOffset = resumeInspection?.response?.takeIf { it.decision == ResumeHandshake.Decision.RESUME }?.offset ?: 0L
        if (resumeFileIndex != null) totalReceived = entries.take(resumeFileIndex).sumOf { it.size } + resumeOffset
        for ((fileIndex, entry) in entries.withIndex()) {
            if (resumeFileIndex != null && fileIndex < resumeFileIndex) continue
            var fileReceived = if (fileIndex == resumeFileIndex) resumeOffset else 0L
            val safeName = safeReceivedFileName(entry.name)
            var target = File(directory, safeName)
            var suffix = 1
            while (target.exists()) {
                val base = safeName.substringBeforeLast('.', safeName)
                val ext = safeName.substringAfterLast('.', "")
                val renamed = if (ext.isEmpty()) base + " (" + suffix + ")"
                    else base + " (" + suffix + ")." + ext
                target = File(directory, renamed)
                suffix++
            }
            val digest = MessageDigest.getInstance("SHA-256")
            val resumedManifest = resumeInspection?.manifest?.takeIf { it.fileIndex == fileIndex }
            val temporaryFile = resumedManifest?.let { File(directory, it.partialFileName) }
                ?: File(directory, ".xfergo-" + java.util.UUID.randomUUID().toString() + ".part")
            if (resumedManifest == null) require(temporaryFile.createNewFile()) { "Could not create temporary receive file" }
            val chunkWriter = if (chunkedTransfer) {
                val manifest = resumedManifest ?: ResumeManifest(
                    transferId = negotiatedTransferId!!,
                    fileIndex = fileIndex,
                    fileName = safeName,
                    fileSize = entry.size,
                    committedOffset = 0L,
                    receiverFingerprint = receiverFingerprint,
                    partialFileName = temporaryFile.name,
                    updatedAtMillis = System.currentTimeMillis(),
                    sourceSha256Hex = resumeRequest?.files?.get(fileIndex)?.sha256Hex ?: "0".repeat(64)
                ).also { resumeStore!!.save(it) }
                DurableChunkWriter(temporaryFile, resumeStore!!, manifest).also { it.recoverAndVerify() }
            } else null
            if (fileReceived > 0L) {
                require(chunkWriter != null && resumedManifest != null) { "Resume checkpoint is unavailable" }
                temporaryFile.inputStream().buffered().use { prefixInput ->
                    val prefixBuffer = ByteArray(BUFFER_SIZE)
                    var prefixRemaining = fileReceived
                    while (prefixRemaining > 0L) {
                        val read = prefixInput.read(prefixBuffer, 0, minOf(prefixBuffer.size.toLong(), prefixRemaining).toInt())
                        require(read > 0) { "Could not read committed resume prefix" }
                        digest.update(prefixBuffer, 0, read)
                        prefixRemaining -= read
                    }
                }
            }
            try {
                if (chunkWriter != null) {
                    var remaining = entry.size - fileReceived
                    while (remaining > 0L) {
                        val frame = TransferChunkFrame.read(input)
                        require(frame.transferId == negotiatedTransferId) { "Chunk belongs to a different transfer" }
                        require(frame.fileIndex == fileIndex) { "Chunk file index mismatch" }
                        require(frame.offset == fileReceived) { "Chunk offset mismatch" }
                        require(frame.bytes.size.toLong() <= remaining) { "Chunk exceeds declared file size" }
                        chunkWriter.append(fileReceived, frame.bytes)
                        digest.update(frame.bytes)
                        val read = frame.bytes.size
                        remaining -= read
                        fileReceived += read
                        totalReceived += read
                        val elapsedNanos = (System.nanoTime() - transferStartedAtNanos).coerceAtLeast(1L)
                        val speedBytesPerSecond = ((totalReceived.toDouble() * 1_000_000_000.0) / elapsedNanos.toDouble()).toLong().coerceAtLeast(0L)
                        val remainingBytes = (totalBytes - totalReceived).coerceAtLeast(0L)
                        val etaSeconds = if (speedBytesPerSecond > 0L) {
                            remainingBytes / speedBytesPerSecond + if (remainingBytes % speedBytesPerSecond > 0L) 1L else 0L
                        } else 0L
                        onReceiveProgress(entry.name, fileReceived, entry.size, totalReceived, totalBytes, speedBytesPerSecond, etaSeconds)
                    }
                } else {
                    java.io.FileOutputStream(temporaryFile).use { rawOut ->
                        BufferedOutputStream(rawOut, BUFFER_SIZE).use { fileOut ->
                            var remaining = entry.size
                            while (remaining > 0L) {
                                val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                require(read > 0) { "Connection ended before file completed" }
                                fileOut.write(buffer, 0, read)
                                digest.update(buffer, 0, read)
                                remaining -= read
                                fileReceived += read
                                totalReceived += read
                                val elapsedNanos = (System.nanoTime() - transferStartedAtNanos).coerceAtLeast(1L)
                                val speedBytesPerSecond = ((totalReceived.toDouble() * 1_000_000_000.0) / elapsedNanos.toDouble()).toLong().coerceAtLeast(0L)
                                val remainingBytes = (totalBytes - totalReceived).coerceAtLeast(0L)
                                val etaSeconds = if (speedBytesPerSecond > 0L) {
                                    remainingBytes / speedBytesPerSecond + if (remainingBytes % speedBytesPerSecond > 0L) 1L else 0L
                                } else 0L
                                onReceiveProgress(entry.name, fileReceived, entry.size, totalReceived, totalBytes, speedBytesPerSecond, etaSeconds)
                            }
                            fileOut.flush()
                            rawOut.fd.sync()
                        }
                    }
                }
                val senderDigest = ByteArray(32)
                input.readFully(senderDigest)
                require(MessageDigest.isEqual(digest.digest(), senderDigest)) {
                    "Integrity check failed for ${entry.name}"
                }
                require(temporaryFile.renameTo(target)) { "Could not finalize received file: ${entry.name}" }
                if (chunkWriter != null) {
                    val completedManifest = resumeStore!!.load(negotiatedTransferId!!)
                        ?: error("Resume manifest disappeared before file finalization")
                    resumeStore.save(completedManifest.copy(
                        committedOffset = entry.size,
                        updatedAtMillis = System.currentTimeMillis(),
                        completed = true,
                        completedFileName = target.name
                    ))
                }
                saved += target
            } catch (e: Exception) {
                val interruptedStream = e is java.io.IOException
                if (chunkWriter == null || !interruptedStream) {
                    temporaryFile.delete()
                    if (chunkWriter != null) resumeStore!!.delete(negotiatedTransferId!!)
                }
                throw e
            }
        }
        onComplete(saved)
    }

    fun sendFiles(
        context: Context,
        host: String,
        pin: String,
        receiverFingerprint: String,
        uris: List<Uri>,
        onProgress: (Long, Long, Long, Long) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit,
        port: Int = DEFAULT_PORT,
        pairingNonce: String? = null
    ): TransferTask {
        val task = TransferTask()
        Thread {
            val stager = SourceStager(context.noBackupFilesDir)
            val senderResumeStore = SenderResumeStore(File(context.noBackupFilesDir, "xfergo-sender-resume"))
            val stagedSources = mutableListOf<SourceStager.StagedSource>()
            var savedTransferId: String? = null
            var preserveStagedSources = false
            try {
                task.checkActive()
                require(pin.length == 6 && pin.all { it.isDigit() }) { "PIN must be 6 digits" }
                require(uris.isNotEmpty() && uris.size <= MAX_FILES) { "Select 1 to " + MAX_FILES + " files" }
                val resolver = context.contentResolver
                data class SourceMetadata(val uri: Uri, val name: String, val size: Long)
                val sourceMetadata = uris.map { uri ->
                    task.checkActive()
                    var name = "shared_file"
                    var size = -1L
                    resolver.query(uri, null, null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameCol = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            val sizeCol = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (nameCol >= 0) name = cursor.getString(nameCol) ?: name
                            if (sizeCol >= 0 && !cursor.isNull(sizeCol)) size = cursor.getLong(sizeCol)
                        }
                    }
                    require(size >= 0) { "File size unavailable: " + name }
                    SourceMetadata(uri, name.take(240), size)
                }
                task.checkActive()
                val sources = sourceMetadata.map { metadata ->
                    task.checkActive()
                    val stream = resolver.openInputStream(metadata.uri) ?: error("Cannot open " + metadata.name)
                    val staged = stager.stage(metadata.name, metadata.size, stream) { task.checkActive() }
                    stagedSources += staged
                    staged
                }
                require(receiverFingerprint.isNotBlank()) { "Receiver certificate fingerprint is required" }
                fun connectPinned(): SSLSocket {
                    val rawSocket = Socket()
                    task.attach(rawSocket)
                    rawSocket.connect(InetSocketAddress(host, port), 10_000)
                    val tls = TlsIdentity.pinnedClientContext(receiverFingerprint)
                        .socketFactory.createSocket(rawSocket, host, port, true) as SSLSocket
                    task.attach(tls)
                    tls.soTimeout = 60_000
                    tls.startHandshake()
                    task.checkActive()
                    return tls
                }

                val transferId = java.util.UUID.randomUUID().toString()
                senderResumeStore.save(
                    SenderResumeSession(
                        transferId = transferId,
                        receiverFingerprint = receiverFingerprint,
                        host = host,
                        port = port,
                        createdAtMillis = System.currentTimeMillis(),
                        sources = sources.map { source ->
                            SenderResumeSource(
                                name = source.name,
                                size = source.size,
                                stagedFileName = source.file.name,
                                sha256Hex = source.sha256.joinToString("") { byte -> "%02x".format(byte) }
                            )
                        }
                    )
                )
                savedTransferId = transferId
                preserveStagedSources = true
                var useChunkedProtocol = true
                var tlsConnection = connectPinned()
                var output: DataOutputStream
                var input: DataInputStream
                try {
                    output = DataOutputStream(BufferedOutputStream(tlsConnection.getOutputStream()))
                    input = DataInputStream(BufferedInputStream(tlsConnection.getInputStream()))
                    output.writeInt(MAGIC)
                    output.writeUTF(pairingNonce.orEmpty())
                    output.writeUTF(pin)
                    TransferProtocol.writeVersionedHeader(
                        output, sources.size,
                        capabilities = TransferProtocol.CHUNKED_TRANSFER_CAPABILITY or TransferProtocol.RESUME_HANDSHAKE_CAPABILITY,
                        maxFiles = MAX_FILES
                    )
                    output.flush()
                    val acknowledgement = input.readUnsignedByte()
                    require(acknowledgement == TransferProtocol.VERSIONED_HEADER_ACK) { "Receiver returned an invalid protocol acknowledgement" }
                } catch (legacyPeer: EOFException) {
                    // Retry only when a peer closes before acknowledging the versioned header.
                    // A fresh TLS handshake must validate the exact same pinned certificate.
                    runCatching { tlsConnection.close() }
                    task.checkActive()
                    useChunkedProtocol = false
                    tlsConnection = connectPinned()
                    output = DataOutputStream(BufferedOutputStream(tlsConnection.getOutputStream()))
                    input = DataInputStream(BufferedInputStream(tlsConnection.getInputStream()))
                    output.writeInt(MAGIC)
                    // A legacy receiver may already have consumed the one-time QR nonce.
                    // Retry uses manual pairing, still requiring this PIN and pinned TLS identity.
                    output.writeUTF("")
                    output.writeUTF(pin)
                    output.writeInt(sources.size)
                    output.flush()
                }

                tlsConnection.use { activeConnection ->
                    task.attach(activeConnection)
                    val metadataOutput = output
                    val responseInput = input
                    if (useChunkedProtocol) metadataOutput.writeUTF(transferId)
                    sources.forEach { task.checkActive(); metadataOutput.writeUTF(it.name); metadataOutput.writeLong(it.size) }
                    metadataOutput.flush()
                    task.checkActive()
                    val receiverAccepted = responseInput.readBoolean()
                    if (!receiverAccepted) {
                        val reason = runCatching { responseInput.readUTF() }.getOrDefault("Receiver declined the transfer")
                        error(reason)
                    }

                    val total = sources.fold(0L) { accumulated, source -> Math.addExact(accumulated, source.size) }
                    val resumeResponse = if (useChunkedProtocol) {
                        val resumeRequest = ResumeHandshake.Request(
                            transferId = transferId,
                            receiverFingerprint = receiverFingerprint,
                            files = sources.mapIndexed { index, source ->
                                ResumeHandshake.FileIdentity(
                                    index, safeReceivedFileName(source.name), source.size,
                                    source.sha256.joinToString("") { byte -> "%02x".format(byte) }
                                )
                            }
                        )
                        ResumeHandshake.writeRequest(metadataOutput, resumeRequest)
                        ResumeHandshake.readResponse(responseInput, resumeRequest).also { response ->
                            require(response.decision != ResumeHandshake.Decision.REJECT) {
                                response.reason.ifBlank { "Receiver rejected resume request" }
                            }
                        }
                    } else null
                    val resumeFileIndex = resumeResponse?.let { response ->
                        when (response.decision) {
                            ResumeHandshake.Decision.RESUME -> response.fileIndex
                            ResumeHandshake.Decision.COMPLETE -> sources.size
                            else -> 0
                        }
                    } ?: 0
                    val resumeOffset = resumeResponse?.takeIf { it.decision == ResumeHandshake.Decision.RESUME }?.offset ?: 0L
                    var sent = sources.take(resumeFileIndex).sumOf { it.size } + resumeOffset
                    val transferStartedAtNanos = System.nanoTime()
                    val buffer = ByteArray(if (useChunkedProtocol) TransferChunkFrame.MAX_CHUNK_BYTES else BUFFER_SIZE)
                    for ((fileIndex, source) in sources.withIndex()) {
                        if (fileIndex < resumeFileIndex) continue
                        task.checkActive()
                        val digest = MessageDigest.getInstance("SHA-256")
                        var fileOffset = if (fileIndex == resumeFileIndex) resumeOffset else 0L
                        FileInputStream(source.file).use { fileIn ->
                            var prefixRemaining = fileOffset
                            while (prefixRemaining > 0L) {
                                val readPrefix = fileIn.read(buffer, 0, minOf(buffer.size.toLong(), prefixRemaining).toInt())
                                require(readPrefix > 0) { "Staged source ended before resume offset: " + source.name }
                                digest.update(buffer, 0, readPrefix)
                                prefixRemaining -= readPrefix
                            }
                            var remaining = source.size - fileOffset
                            while (remaining > 0) {
                                task.checkActive()
                                task.awaitIfPaused()
                                val read = fileIn.read(
                                    buffer, 0,
                                    minOf((if (useChunkedProtocol) TransferChunkFrame.MAX_CHUNK_BYTES else buffer.size).toLong(), remaining).toInt()
                                )
                                require(read > 0) { "Could not read " + source.name }
                                if (useChunkedProtocol) {
                                    TransferChunkFrame.write(
                                        metadataOutput,
                                        TransferChunkFrame.Frame(transferId, fileIndex, fileOffset, buffer.copyOf(read))
                                    )
                                } else {
                                    metadataOutput.write(buffer, 0, read)
                                }
                                digest.update(buffer, 0, read)
                                fileOffset += read
                                remaining -= read
                                sent += read
                                val elapsedNanos = (System.nanoTime() - transferStartedAtNanos).coerceAtLeast(1L)
                                val speedBytesPerSecond = ((sent.toDouble() * 1_000_000_000.0) / elapsedNanos.toDouble()).toLong().coerceAtLeast(0L)
                                val remainingBytes = (total - sent).coerceAtLeast(0L)
                                val etaSeconds = if (speedBytesPerSecond > 0L) remainingBytes / speedBytesPerSecond + if (remainingBytes % speedBytesPerSecond > 0L) 1L else 0L else 0L
                                onProgress(sent, total, speedBytesPerSecond, etaSeconds)
                            }
                        }
                        task.checkActive()
                        val actualDigest = digest.digest()
                        require(MessageDigest.isEqual(actualDigest, source.sha256)) {
                            "Staged source changed before sending: " + source.name
                        }
                        metadataOutput.write(actualDigest)
                    }
                    metadataOutput.flush()
                }
                task.checkActive()
                savedTransferId?.let(senderResumeStore::delete)
                preserveStagedSources = false
                onComplete()
            } catch (e: Exception) {
                // Preserve immutable staged sources only for transport I/O failures; explicit
                // cancellation, receiver rejection and validation failures discard the session.
                val interruptedByTransport = e is java.io.IOException && e !is javax.net.ssl.SSLException
                if (!interruptedByTransport) {
                    savedTransferId?.let(senderResumeStore::delete)
                    preserveStagedSources = false
                }
                // Close whichever raw/TLS socket is still attached, including failures during TLS wrapping.
                task.cancel()
                onError(if (e is InterruptedException || taskCancelledMessage(e)) "Transfer cancelled" else e.message ?: "Transfer failed")
            } finally {
                if (!preserveStagedSources) stagedSources.forEach { stager.delete(it) }
            }
        }.apply { name = "XferGo-Sender"; isDaemon = true }.start()
        return task
    }

    fun discardResumeSession(context: Context, transferId: String) {
        val store = SenderResumeStore(File(context.noBackupFilesDir, "xfergo-sender-resume"))
        val session = store.load(transferId) ?: return
        val stager = SourceStager(context.noBackupFilesDir)
        val root = File(context.noBackupFilesDir, "xfergo-staging").canonicalFile
        session.sources.forEach { source ->
            val file = File(root, source.stagedFileName).canonicalFile
            if (file.parentFile == root && file.name.matches(Regex("""\.xfergo-source-[0-9a-f-]{36}\.bin"""))) {
                val digest = ByteArray(32) { index ->
                    source.sha256Hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
                }
                stager.delete(SourceStager.StagedSource(source.name, source.size, file, digest))
            }
        }
        store.delete(transferId)
    }

    /**
     * Reconnects using a persisted sender session. The receiver still requires TLS pinning,
     * the six-digit PIN and a fresh approval before returning a durable byte offset.
     */
    fun resumeTransfer(
        context: Context,
        transferId: String,
        pin: String,
        onProgress: (Long, Long, Long, Long) -> Unit,
        onComplete: () -> Unit,
        onError: (String) -> Unit,
        hostOverride: String? = null
    ): TransferTask {
        val task = TransferTask()
        Thread {
            val stager = SourceStager(context.noBackupFilesDir)
            val store = SenderResumeStore(File(context.noBackupFilesDir, "xfergo-sender-resume"))
            val staged = mutableListOf<SourceStager.StagedSource>()
            var preserve = false
            var savedTransferId: String? = null
            try {
                task.checkActive()
                require(pin.length == 6 && pin.all { it.isDigit() }) { "PIN must be 6 digits" }
                val session = store.load(transferId) ?: error("Saved transfer session was not found or has expired")
                savedTransferId = session.transferId
                val stagingDirectory = File(context.noBackupFilesDir, "xfergo-staging")
                require(store.verifyStagedSources(stagingDirectory, session)) {
                    "Saved source files are missing or changed. This transfer cannot be resumed safely."
                }
                val sources = session.sources.map { source ->
                    val file = File(stagingDirectory, source.stagedFileName)
                    val digest = ByteArray(32) { index ->
                        source.sha256Hex.substring(index * 2, index * 2 + 2).toInt(16).toByte()
                    }
                    SourceStager.StagedSource(source.name, source.size, file, digest).also { staged += it }
                }
                val reconnectHost = hostOverride?.trim()?.takeIf { it.isNotEmpty() } ?: session.host
                require(reconnectHost.length <= 255 && reconnectHost.none { it.code < 33 || it.code == 127 }) {
                    "Invalid receiver address"
                }
                val rawSocket = Socket()
                task.attach(rawSocket)
                rawSocket.connect(InetSocketAddress(reconnectHost, session.port), 10_000)
                val tls = TlsIdentity.pinnedClientContext(session.receiverFingerprint)
                    .socketFactory.createSocket(rawSocket, reconnectHost, session.port, true) as SSLSocket
                task.attach(tls)
                tls.soTimeout = 60_000
                tls.startHandshake()
                task.checkActive()
                tls.use { active ->
                    val output = DataOutputStream(BufferedOutputStream(active.getOutputStream()))
                    val input = DataInputStream(BufferedInputStream(active.getInputStream()))
                    output.writeInt(MAGIC)
                    output.writeUTF("")
                    output.writeUTF(pin)
                    TransferProtocol.writeVersionedHeader(
                        output,
                        sources.size,
                        capabilities = TransferProtocol.CHUNKED_TRANSFER_CAPABILITY or
                            TransferProtocol.RESUME_HANDSHAKE_CAPABILITY,
                        maxFiles = MAX_FILES
                    )
                    output.flush()
                    require(input.readUnsignedByte() == TransferProtocol.VERSIONED_HEADER_ACK) {
                        "Receiver does not support secure resume. Update XferGo on both devices."
                    }
                    output.writeUTF(session.transferId)
                    sources.forEach { source ->
                        output.writeUTF(source.name)
                        output.writeLong(source.size)
                    }
                    output.flush()
                    require(input.readBoolean()) {
                        runCatching { input.readUTF() }.getOrDefault("Receiver declined the transfer")
                    }
                    val request = ResumeHandshake.Request(
                        transferId = session.transferId,
                        receiverFingerprint = session.receiverFingerprint,
                        files = sources.mapIndexed { index, source ->
                            ResumeHandshake.FileIdentity(
                                index,
                                safeReceivedFileName(source.name),
                                source.size,
                                source.sha256.joinToString("") { byte -> "%02x".format(byte) }
                            )
                        }
                    )
                    ResumeHandshake.writeRequest(output, request)
                    val response = ResumeHandshake.readResponse(input, request)
                    require(response.decision != ResumeHandshake.Decision.REJECT) {
                        response.reason.ifBlank { "Receiver rejected this resume request" }
                    }
                    val resumeIndex = if (response.decision == ResumeHandshake.Decision.RESUME) response.fileIndex else 0
                    val resumeOffset = if (response.decision == ResumeHandshake.Decision.RESUME) response.offset else 0L
                    val total = sources.fold(0L) { sum, source -> Math.addExact(sum, source.size) }
                    var sent = sources.take(resumeIndex).sumOf { it.size } + resumeOffset
                    val started = System.nanoTime()
                    val buffer = ByteArray(TransferChunkFrame.MAX_CHUNK_BYTES)
                    onProgress(sent, total, 0L, 0L)
                    for ((index, source) in sources.withIndex()) {
                        if (index < resumeIndex) continue
                        task.checkActive()
                        task.awaitIfPaused()
                        val digest = MessageDigest.getInstance("SHA-256")
                        var offset = if (index == resumeIndex) resumeOffset else 0L
                        FileInputStream(source.file).use { fileIn ->
                            var prefixRemaining = offset
                            while (prefixRemaining > 0L) {
                                val read = fileIn.read(buffer, 0, minOf(buffer.size.toLong(), prefixRemaining).toInt())
                                require(read > 0) { "Staged source ended before the saved resume offset" }
                                digest.update(buffer, 0, read)
                                prefixRemaining -= read
                            }
                            var remaining = source.size - offset
                            while (remaining > 0L) {
                                task.checkActive()
                                task.awaitIfPaused()
                                val read = fileIn.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                                require(read > 0) { "Could not read staged source: " + source.name }
                                TransferChunkFrame.write(
                                    output,
                                    TransferChunkFrame.Frame(session.transferId, index, offset, buffer.copyOf(read))
                                )
                                digest.update(buffer, 0, read)
                                offset += read
                                remaining -= read
                                sent += read
                                val elapsed = (System.nanoTime() - started).coerceAtLeast(1L)
                                val speed = ((sent.toDouble() * 1_000_000_000.0) / elapsed.toDouble()).toLong().coerceAtLeast(0L)
                                val left = (total - sent).coerceAtLeast(0L)
                                val eta = if (speed > 0L) left / speed + if (left % speed > 0L) 1L else 0L else 0L
                                onProgress(sent, total, speed, eta)
                            }
                        }
                        val actualDigest = digest.digest()
                        require(MessageDigest.isEqual(actualDigest, source.sha256)) {
                            "Saved source integrity check failed: " + source.name
                        }
                        output.write(actualDigest)
                        output.flush()
                    }
                }
                task.checkActive()
                store.delete(session.transferId)
                preserve = false
                onComplete()
            } catch (error: Exception) {
                val interruptedByTransport = error is java.io.IOException && error !is javax.net.ssl.SSLException
                preserve = interruptedByTransport
                if (!preserve) savedTransferId?.let(store::delete)
                task.cancel()
                onError(if (error is InterruptedException || taskCancelledMessage(error)) {
                    "Transfer cancelled"
                } else error.message ?: "Resume failed")
            } finally {
                if (!preserve) staged.forEach { stager.delete(it) }
            }
        }.apply { name = "XferGo-Resume-Sender"; isDaemon = true }.start()
        return task
    }

    private fun cleanupAbandonedReceiveFiles(context: Context) {
        // Sender sessions and receiver checkpoints are retained for seven days.
        // Keep partial payloads for the same period so a valid saved session is
        // not made unrecoverable by an earlier 24-hour cleanup.
        val directory = File(context.getExternalFilesDir(null), "Received")
        val now = System.currentTimeMillis()
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.name.startsWith(".xfergo-") &&
                file.name.endsWith(".part") &&
                isAbandonedReceivePartialExpired(file.lastModified(), now)
            ) {
                runCatching { file.delete() }
            }
        }
    }

    private fun formatByteCount(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.ROOT, "%.2f MB", bytes / (1024.0 * 1024.0))
        bytes >= 1024L -> String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    internal fun safeReceivedFileName(original: String): String {
        // Preserve valid Unicode letters (including Bangla) while blocking path traversal,
        // control characters and filesystem-hostile separators.
        val leafName = original.substringAfterLast('/').substringAfterLast('\\')
        val normalized = java.text.Normalizer.normalize(leafName, java.text.Normalizer.Form.NFC)
        val output = StringBuilder()
        var codePointCount = 0
        var index = 0
        while (index < normalized.length && codePointCount < 120) {
            val codePoint = normalized.codePointAt(index)
            val type = Character.getType(codePoint)
            val allowed = Character.isLetterOrDigit(codePoint) ||
                type == Character.NON_SPACING_MARK.toInt() ||
                type == Character.COMBINING_SPACING_MARK.toInt() ||
                type == Character.ENCLOSING_MARK.toInt() ||
                codePoint == '.'.code || codePoint == '_'.code ||
                codePoint == '-'.code || codePoint == ' '.code ||
                codePoint == '('.code || codePoint == ')'.code
            output.appendCodePoint(if (allowed) codePoint else '_'.code)
            index += Character.charCount(codePoint)
            codePointCount++
        }
        val safe = output.toString().trim().trimStart('.').ifBlank { "received_file" }
        return safe.takeIf { it != "." && it != ".." } ?: "received_file"
    }

    private fun taskCancelledMessage(error: Exception): Boolean =
        error.message?.contains("Socket closed", ignoreCase = true) == true ||
            error.message?.contains("socket is closed", ignoreCase = true) == true
}
