package com.xfergo.app

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Enforces manifest -> explicit receiver approval -> ordered bounded chunks -> completion.
 * File bytes are accepted only after the receiver's approval gate is open.
 */
internal class RemoteTransferProtocolController(
    private val role: Role,
    private val sendFrame: (ByteArray) -> Boolean,
    private val callbacks: Callbacks
) {
    enum class Role { SENDER, RECEIVER }
    enum class State { IDLE, WAITING_FOR_APPROVAL, APPROVED, TRANSFERRING, DECLINED, CANCELLED, COMPLETED, FAILED }

    interface Callbacks {
        fun onIncomingManifest(manifest: RemoteTransferManifest.Manifest)
        fun onIncomingChunk(chunk: RemoteDataFrame.Chunk)
        fun onStateChanged(state: State)
        fun onError(message: String)
    }

    private val approvalGate = RemoteTransferApprovalGate()
    private var manifest: RemoteTransferManifest.Manifest? = null
    private var state = State.IDLE
    private var senderApproved = false
    private val sentOffsets = mutableMapOf<Int, Long>()
    private val receivedOffsets = mutableMapOf<Int, Long>()
    private val receivedDigests = mutableMapOf<Int, MessageDigest>()

    @Synchronized
    fun sendManifest(value: RemoteTransferManifest.Manifest): Boolean {
        if (role != Role.SENDER || state != State.IDLE) return false
        val payload = runCatching { RemoteTransferManifest.encode(value) }
            .getOrElse { return fail(it.message ?: "Invalid transfer manifest") }
        manifest = value
        sentOffsets.clear()
        if (!sendControl(RemoteControlFrame.Message(RemoteControlFrame.Type.MANIFEST, value.transferId, payload))) {
            return fail("Could not send remote file manifest")
        }
        setState(State.WAITING_FOR_APPROVAL)
        return true
    }

    @Synchronized
    fun approveIncoming(): Boolean {
        if (role != Role.RECEIVER || state != State.WAITING_FOR_APPROVAL) return false
        val current = manifest ?: return fail("Remote file manifest is missing")
        if (!approvalGate.approve() || !approvalGate.beginTransfer()) return fail("Receiver approval could not be applied")
        if (!sendControl(RemoteControlFrame.Message(RemoteControlFrame.Type.APPROVED, current.transferId))) {
            approvalGate.fail()
            return fail("Could not notify sender about receiver approval")
        }
        setState(State.TRANSFERRING)
        return true
    }

    @Synchronized
    fun declineIncoming(): Boolean {
        if (role != Role.RECEIVER || state != State.WAITING_FOR_APPROVAL) return false
        val current = manifest ?: return fail("Remote file manifest is missing")
        if (!approvalGate.decline()) return false
        if (!sendControl(RemoteControlFrame.Message(RemoteControlFrame.Type.DECLINED, current.transferId))) {
            return fail("Could not notify sender that the transfer was declined")
        }
        setState(State.DECLINED)
        return true
    }

    @Synchronized
    fun sendChunk(chunk: RemoteDataFrame.Chunk): Boolean {
        if (role != Role.SENDER || state != State.APPROVED && state != State.TRANSFERRING || !senderApproved) return false
        val current = manifest ?: return fail("Remote file manifest is missing")
        if (!validateNextChunk(chunk, current, sentOffsets)) return false
        val bytes = runCatching { RemoteDataFrame.encode(chunk) }
            .getOrElse { return fail(it.message ?: "Invalid remote file chunk") }
        if (!sendFrame(bytes)) return false
        sentOffsets[chunk.fileIndex] = chunk.offset + chunk.payload.size
        setState(State.TRANSFERRING)
        return true
    }

    @Synchronized
    fun finishReceiving(): Boolean {
        if (role != Role.RECEIVER || state != State.TRANSFERRING || !approvalGate.mayAcceptPayload()) return false
        val current = manifest ?: return fail("Remote file manifest is missing")
        if (current.files.indices.any { index ->
                val file = current.files[index]
                val receivedSize = receivedOffsets[index] ?: 0L
                val digest = receivedDigests[index]?.digest()?.toHex()
                receivedSize != file.size || digest != file.sha256
            }
        ) {
            return fail("Remote file size or SHA-256 verification failed")
        }
        if (!sendControl(RemoteControlFrame.Message(RemoteControlFrame.Type.COMPLETED, current.transferId))) {
            return fail("Could not confirm remote transfer completion")
        }
        approvalGate.complete()
        setState(State.COMPLETED)
        return true
    }

    @Synchronized
    fun cancel(): Boolean {
        if (state in TERMINAL_STATES || state == State.IDLE) return false
        val id = manifest?.transferId ?: return fail("Remote transfer ID is missing")
        if (role == Role.RECEIVER) approvalGate.cancel()
        val sent = sendControl(RemoteControlFrame.Message(RemoteControlFrame.Type.CANCELLED, id))
        setState(if (sent) State.CANCELLED else State.FAILED)
        return sent
    }

    @Synchronized
    fun handleIncomingFrame(bytes: ByteArray): Boolean {
        if (state in TERMINAL_STATES) return false
        return runCatching {
            require(bytes.size >= 4) { "Remote frame is truncated" }
            when (ByteBuffer.wrap(bytes).int) {
                RemoteControlFrame.MARKER -> handleControl(RemoteControlFrame.decode(bytes))
                RemoteDataFrame.MARKER -> handleChunk(RemoteDataFrame.decode(bytes))
                else -> error("Unknown remote frame type")
            }
        }.getOrElse {
            fail(it.message ?: "Invalid remote transfer frame")
        }
    }

    @Synchronized
    fun currentState(): State = state

    private fun handleControl(message: RemoteControlFrame.Message): Boolean {
        when (message.type) {
            RemoteControlFrame.Type.MANIFEST -> {
                if (role != Role.RECEIVER || state != State.IDLE) return fail("Unexpected remote manifest")
                val decoded = RemoteTransferManifest.decode(message.payload)
                if (decoded.transferId != message.transferId) return fail("Remote manifest ID mismatch")
                if (!approvalGate.requestApproval()) return fail("Could not open receiver approval gate")
                manifest = decoded
                receivedOffsets.clear()
                receivedDigests.clear()
                setState(State.WAITING_FOR_APPROVAL)
                callbacks.onIncomingManifest(decoded)
            }
            RemoteControlFrame.Type.APPROVED -> {
                if (role != Role.SENDER || state != State.WAITING_FOR_APPROVAL ||
                    manifest?.transferId != message.transferId
                ) return fail("Unexpected remote approval")
                senderApproved = true
                setState(State.APPROVED)
            }
            RemoteControlFrame.Type.DECLINED -> {
                if (role != Role.SENDER || state != State.WAITING_FOR_APPROVAL ||
                    manifest?.transferId != message.transferId
                ) return fail("Unexpected remote decline")
                setState(State.DECLINED)
            }
            RemoteControlFrame.Type.CANCELLED -> {
                if (manifest?.transferId != message.transferId) return fail("Remote cancellation ID mismatch")
                if (role == Role.RECEIVER) approvalGate.cancel()
                setState(State.CANCELLED)
            }
            RemoteControlFrame.Type.COMPLETED -> {
                if (role != Role.SENDER || !senderApproved || manifest?.transferId != message.transferId) {
                    return fail("Unexpected remote completion")
                }
                setState(State.COMPLETED)
            }
            RemoteControlFrame.Type.ERROR -> {
                val messageText = message.payload.toString(Charsets.UTF_8)
                return fail("Remote peer: $messageText")
            }
            RemoteControlFrame.Type.IDENTITY_HELLO, RemoteControlFrame.Type.IDENTITY_PROOF ->
                return fail("Stable identity frame reached the transfer protocol unexpectedly")
        }
        return true
    }

    private fun handleChunk(chunk: RemoteDataFrame.Chunk): Boolean {
        if (role != Role.RECEIVER || state != State.TRANSFERRING || !approvalGate.mayAcceptPayload()) {
            return fail("Remote file data arrived before receiver approval")
        }
        val current = manifest ?: return fail("Remote file manifest is missing")
        if (!validateNextChunk(chunk, current, receivedOffsets)) return false
        receivedDigests.getOrPut(chunk.fileIndex) { MessageDigest.getInstance("SHA-256") }
            .update(chunk.payload)
        receivedOffsets[chunk.fileIndex] = chunk.offset + chunk.payload.size
        callbacks.onIncomingChunk(chunk)
        return true
    }

    private fun validateNextChunk(
        chunk: RemoteDataFrame.Chunk,
        current: RemoteTransferManifest.Manifest,
        offsets: Map<Int, Long>
    ): Boolean {
        if (chunk.transferId != current.transferId) return fail("Remote chunk transfer ID mismatch")
        val file = current.files.getOrNull(chunk.fileIndex) ?: return fail("Remote chunk file index is invalid")
        val expectedOffset = offsets[chunk.fileIndex] ?: 0L
        if (chunk.offset != expectedOffset) return fail("Remote chunk offset is not sequential")
        if (chunk.payload.size.toLong() > file.size - expectedOffset) return fail("Remote chunk exceeds declared file size")
        return true
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun sendControl(message: RemoteControlFrame.Message): Boolean =
        runCatching { sendFrame(RemoteControlFrame.encode(message)) }.getOrDefault(false)

    private fun fail(message: String): Boolean {
        if (state !in TERMINAL_STATES) setState(State.FAILED)
        callbacks.onError(message)
        return false
    }

    private fun setState(next: State) {
        state = next
        callbacks.onStateChanged(next)
    }

    companion object {
        private val TERMINAL_STATES = setOf(
            State.DECLINED, State.CANCELLED, State.COMPLETED, State.FAILED
        )
    }
}
