package com.xfergo.app

import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class RemoteTransferProtocolControllerTest {
    private val transferId = "123e4567-e89b-12d3-a456-426614174000"
    private val fullPayload = byteArrayOf(1, 2, 3, 4)
    private val fullDigest = MessageDigest.getInstance("SHA-256").digest(fullPayload)
        .joinToString("") { "%02x".format(it) }

    private class TestCallbacks : RemoteTransferProtocolController.Callbacks {
        var manifest: RemoteTransferManifest.Manifest? = null
        val chunks = mutableListOf<RemoteDataFrame.Chunk>()
        val errors = mutableListOf<String>()
        var resumeRequests = 0
        override fun onIncomingManifest(manifest: RemoteTransferManifest.Manifest) { this.manifest = manifest }
        override fun onIncomingChunk(chunk: RemoteDataFrame.Chunk) { chunks += chunk }
        override fun onResumeRequested(manifest: RemoteTransferManifest.Manifest) { resumeRequests++ }
        override fun onStateChanged(state: RemoteTransferProtocolController.State) = Unit
        override fun onError(message: String) { errors += message }
    }

    @Test
    fun receiverMustApproveManifestBeforeChunksAreAccepted() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val senderCallbacks = TestCallbacks()
        val receiverCallbacks = TestCallbacks()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, senderCallbacks
        )
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, receiverCallbacks
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, fullDigest))
        )

        assertTrue(sender.sendManifest(manifest))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.WAITING_FOR_APPROVAL, receiver.currentState())

        val earlyChunk = RemoteDataFrame.encode(RemoteDataFrame.Chunk(transferId, 0, 0L, byteArrayOf(1)))
        assertFalse(receiver.handleIncomingFrame(earlyChunk))
        assertEquals(RemoteTransferProtocolController.State.FAILED, receiver.currentState())
    }

    @Test
    fun approvedTransferMovesChunksInSequentialOffsetsAndCompletes() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        )
        val receiverCallbacks = TestCallbacks()
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, receiverCallbacks
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, fullDigest))
        )

        assertTrue(sender.sendManifest(manifest))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.approveIncoming())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertTrue(sender.sendChunk(RemoteDataFrame.Chunk(transferId, 0, 0L, byteArrayOf(1, 2))))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(sender.sendChunk(RemoteDataFrame.Chunk(transferId, 0, 2L, byteArrayOf(3, 4))))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertEquals(2, receiverCallbacks.chunks.size)
        assertTrue(receiver.finishReceiving())
        assertEquals(RemoteTransferProtocolController.State.FINALIZING, receiver.currentState())
        assertEquals(RemoteTransferProtocolController.State.TRANSFERRING, sender.currentState())
        assertTrue(receiver.confirmReceivingCompleted())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.COMPLETED, sender.currentState())
    }

    @Test
    fun rejectsCompletedTransferWhenSha256DoesNotMatchManifest() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        )
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, TestCallbacks()
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, "0".repeat(64)))
        )
        assertTrue(sender.sendManifest(manifest))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.approveIncoming())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertTrue(sender.sendChunk(RemoteDataFrame.Chunk(transferId, 0, 0L, fullPayload)))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertFalse(receiver.finishReceiving())
        assertEquals(RemoteTransferProtocolController.State.FAILED, receiver.currentState())
    }

    @Test
    fun rejectsOutOfOrderChunksAndDeclinedTransfers() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        )
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, TestCallbacks()
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, fullDigest))
        )
        assertTrue(sender.sendManifest(manifest))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.declineIncoming())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.DECLINED, sender.currentState())
    }
    @Test
    fun resumeNegotiationWaitsForReceiverApprovalAndVerifiedOffsets() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val receiverCallbacks = TestCallbacks()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        )
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, receiverCallbacks
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, fullDigest))
        )

        assertTrue(sender.sendManifest(manifest, resume = true))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.WAITING_FOR_APPROVAL, receiver.currentState())
        assertTrue(senderFrames.isEmpty())

        assertTrue(receiver.approveIncoming())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.WAITING_FOR_RESUME, sender.currentState())
        val resumeRequest = senderFrames.removeAt(0)
        assertFalse(sender.sendChunk(RemoteDataFrame.Chunk(transferId, 0, 0L, byteArrayOf(1))))
        assertTrue(receiver.handleIncomingFrame(resumeRequest))
        assertEquals(1, receiverCallbacks.resumeRequests)

        val prefixDigest = MessageDigest.getInstance("SHA-256").apply {
            update(byteArrayOf(1, 2))
        }
        assertTrue(receiver.sendResumeResponse(listOf(2L), listOf(prefixDigest)))
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.TRANSFERRING, sender.currentState())
        assertEquals(2L, sender.currentSendOffset(0))

        assertTrue(sender.sendChunk(RemoteDataFrame.Chunk(transferId, 0, 2L, byteArrayOf(3, 4))))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.finishReceiving())
        assertEquals(RemoteTransferProtocolController.State.FINALIZING, receiver.currentState())
        assertEquals(RemoteTransferProtocolController.State.TRANSFERRING, sender.currentState())
        assertTrue(receiver.confirmReceivingCompleted())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.COMPLETED, sender.currentState())
    }

    @Test
    fun receiverRejectsResumeRequestBeforeExplicitApproval() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { true }, TestCallbacks()
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, fullDigest))
        )
        assertTrue(RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        ).sendManifest(manifest, resume = true))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        val request = RemoteControlFrame.encode(
            RemoteControlFrame.Message(RemoteControlFrame.Type.RESUME_REQUEST, transferId)
        )
        assertFalse(receiver.handleIncomingFrame(request))
        assertEquals(RemoteTransferProtocolController.State.FAILED, receiver.currentState())
    }

    @Test
    fun receiverBlocksChunksUntilResumeOffsetsAreReturned() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        )
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, TestCallbacks()
        )
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("sample.bin", 4L, fullDigest))
        )
        assertTrue(sender.sendManifest(manifest, resume = true))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.approveIncoming())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        val earlyChunk = RemoteDataFrame.encode(
            RemoteDataFrame.Chunk(transferId, 0, 0L, byteArrayOf(1))
        )
        assertFalse(receiver.handleIncomingFrame(earlyChunk))
        assertEquals(RemoteTransferProtocolController.State.FAILED, receiver.currentState())
    }

    @Test
    fun emptyFileCompletesThroughOffsetNegotiationWithoutPayloadChunks() {
        val senderFrames = mutableListOf<ByteArray>()
        val receiverFrames = mutableListOf<ByteArray>()
        val sender = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER, { senderFrames += it; true }, TestCallbacks()
        )
        val receiver = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER, { receiverFrames += it; true }, TestCallbacks()
        )
        val emptyHash = MessageDigest.getInstance("SHA-256").digest().joinToString("") { "%02x".format(it) }
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("empty.bin", 0L, emptyHash))
        )

        assertTrue(sender.sendManifest(manifest, resume = true))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.approveIncoming())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertTrue(receiver.handleIncomingFrame(senderFrames.removeAt(0)))
        assertTrue(receiver.sendResumeResponse(listOf(0L), listOf(MessageDigest.getInstance("SHA-256"))))
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.FINALIZING, receiver.currentState())
        assertEquals(RemoteTransferProtocolController.State.TRANSFERRING, sender.currentState())
        assertTrue(receiver.confirmReceivingCompleted())
        assertTrue(sender.handleIncomingFrame(receiverFrames.removeAt(0)))
        assertEquals(RemoteTransferProtocolController.State.COMPLETED, sender.currentState())
    }

}
