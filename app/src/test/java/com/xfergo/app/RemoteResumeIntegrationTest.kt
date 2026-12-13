package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class RemoteResumeIntegrationTest {
    @Test
    fun interruptedRemoteTransferRestoresCheckpointAndResumesAfterFreshApproval() {
        val root = java.nio.file.Files.createTempDirectory("xfergo-remote-resume").toFile()
        try {
            val localFingerprint = "a".repeat(64)
            val remoteFingerprint = "b".repeat(64)
            val bytes = ByteArray(1536) { ((it * 29 + 11) % 251).toByte() }
            val expectedHash = sha256(bytes)
            val senderStagingRoot = File(root, "sender-staging")
            val stager = SourceStager(senderStagingRoot, maxCacheBytes = 1024 * 1024, reserveFreeBytes = 0)
            val staged = stager.stage("restart.bin", bytes.size.toLong(), ByteArrayInputStream(bytes))
            val senderStoreRoot = File(root, "sender-records")
            val senderStore = RemoteSenderResumeStore(
                senderStoreRoot, File(senderStagingRoot, "xfergo-staging")
            )
            val transferId = UUID.randomUUID().toString()
            val manifest = RemoteTransferManifest.Manifest(
                transferId,
                listOf(RemoteTransferManifest.FileEntry("restart.bin", bytes.size.toLong(), expectedHash))
            )
            senderStore.save(manifest, localFingerprint, listOf(staged))

            val firstStore = RemoteDurableCheckpointStore(File(root, "receiver-checkpoints"))
            val firstSenderFrames = mutableListOf<ByteArray>()
            val firstReceiverFrames = mutableListOf<ByteArray>()
            lateinit var firstReceiver: RemoteTransferProtocolController
            firstReceiver = receiver(
                firstStore, manifest, localFingerprint, remoteFingerprint, firstReceiverFrames
            )
            val firstSender = sender(firstSenderFrames)
            assertTrue(firstSender.sendManifest(manifest, resume = true))
            assertTrue(firstReceiver.handleIncomingFrame(firstSenderFrames.removeAt(0)))
            firstStore.create(manifest, localFingerprint, remoteFingerprint)
            assertTrue(firstReceiver.approveIncoming())
            assertTrue(firstSender.handleIncomingFrame(firstReceiverFrames.removeAt(0)))
            assertEquals(RemoteTransferProtocolController.State.WAITING_FOR_RESUME, firstSender.currentState())
            assertTrue(firstReceiver.handleIncomingFrame(firstSenderFrames.removeAt(0)))
            assertTrue(firstSender.handleIncomingFrame(firstReceiverFrames.removeAt(0)))
            assertEquals(0L, firstSender.currentSendOffset(0))

            val interruptedPrefix = bytes.copyOfRange(0, 384)
            assertTrue(firstSender.sendChunk(
                RemoteDataFrame.Chunk(transferId, 0, 0L, interruptedPrefix)
            ))
            assertTrue(firstReceiver.handleIncomingFrame(firstSenderFrames.removeAt(0)))
            val saved = firstStore.load(manifest, localFingerprint, remoteFingerprint)!!
            assertEquals(384L, saved.offsets[0])
            assertEquals(384L, saved.partialFiles[0].length())

            // Simulate process death: recreate the receiver store and both protocol controllers.
            val reopenedSenderStore = RemoteSenderResumeStore(senderStoreRoot, File(staged.file.parentFile, ""))
            val restoredSender = reopenedSenderStore.restore(transferId, localFingerprint)!!
            assertEquals(manifest, restoredSender.manifest)
            assertArrayEquals(bytes, restoredSender.stagedSources.single().file.readBytes())

            val restartedStore = RemoteDurableCheckpointStore(File(root, "receiver-checkpoints"))
            val resumedSenderFrames = mutableListOf<ByteArray>()
            val resumedReceiverFrames = mutableListOf<ByteArray>()
            lateinit var resumedReceiver: RemoteTransferProtocolController
            resumedReceiver = receiver(
                restartedStore, manifest, localFingerprint, remoteFingerprint, resumedReceiverFrames
            )
            val resumedSender = sender(resumedSenderFrames)

            assertTrue(resumedSender.sendManifest(restoredSender.manifest, resume = true))
            assertTrue(resumedReceiver.handleIncomingFrame(resumedSenderFrames.removeAt(0)))
            assertTrue(resumedReceiver.approveIncoming())
            assertTrue(resumedSender.handleIncomingFrame(resumedReceiverFrames.removeAt(0)))
            assertTrue(resumedReceiver.handleIncomingFrame(resumedSenderFrames.removeAt(0)))
            assertTrue(resumedSender.handleIncomingFrame(resumedReceiverFrames.removeAt(0)))
            assertEquals(384L, resumedSender.currentSendOffset(0))

            var offset = 384L
            while (offset < bytes.size) {
                val end = minOf(bytes.size.toLong(), offset + RemoteDataFrame.MAX_CHUNK_BYTES).toInt()
                val chunkBytes = bytes.copyOfRange(offset.toInt(), end)
                assertTrue(resumedSender.sendChunk(
                    RemoteDataFrame.Chunk(transferId, 0, offset, chunkBytes)
                ))
                assertTrue(resumedReceiver.handleIncomingFrame(resumedSenderFrames.removeAt(0)))
                offset = end.toLong()
            }

            assertEquals(RemoteTransferProtocolController.State.FINALIZING, resumedReceiver.currentState())
            assertEquals(RemoteTransferProtocolController.State.TRANSFERRING, resumedSender.currentState())
            assertNotNull("Sender staging must survive until receiver finalization is acknowledged", reopenedSenderStore.load(transferId))
            assertTrue(resumedReceiver.confirmReceivingCompleted())
            assertTrue(resumedSender.handleIncomingFrame(resumedReceiverFrames.removeAt(0)))
            assertEquals(RemoteTransferProtocolController.State.COMPLETED, resumedSender.currentState())

            val completed = restartedStore.load(manifest, localFingerprint, remoteFingerprint)!!
            assertEquals(bytes.size.toLong(), completed.offsets[0])
            assertArrayEquals(bytes, completed.partialFiles[0].readBytes())
            assertEquals(expectedHash, sha256(completed.partialFiles[0].readBytes()))
            assertTrue(reopenedSenderStore.delete(transferId, deleteStagedSources = true))
            assertTrue(restartedStore.delete(transferId))
            assertNull(restartedStore.load(manifest, localFingerprint, remoteFingerprint))
        } finally {
            root.deleteRecursively()
        }
    }

    private fun sender(outgoing: MutableList<ByteArray>) =
        RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.SENDER,
            { outgoing += it; true },
            callbacks()
        )

    private fun receiver(
        store: RemoteDurableCheckpointStore,
        manifest: RemoteTransferManifest.Manifest,
        localFingerprint: String,
        remoteFingerprint: String,
        outgoing: MutableList<ByteArray>
    ): RemoteTransferProtocolController {
        lateinit var controller: RemoteTransferProtocolController
        controller = RemoteTransferProtocolController(
            RemoteTransferProtocolController.Role.RECEIVER,
            { outgoing += it; true },
            object : RemoteTransferProtocolController.Callbacks {
                override fun onIncomingManifest(manifest: RemoteTransferManifest.Manifest) = Unit

                override fun onIncomingChunk(chunk: RemoteDataFrame.Chunk) {
                    val snapshot = store.append(
                        manifest, localFingerprint, remoteFingerprint,
                        chunk.fileIndex, chunk.offset, chunk.payload
                    )
                    if (snapshot.offsets.indices.all { index ->
                            snapshot.offsets[index] == manifest.files[index].size
                        }
                    ) {
                        check(controller.finishReceiving())
                    }
                }

                override fun onResumeRequested(manifest: RemoteTransferManifest.Manifest) {
                    val snapshot = store.load(manifest, localFingerprint, remoteFingerprint)
                        ?: error("Receiver checkpoint was not restored")
                    val digests = snapshot.partialFiles.mapIndexed { index, file ->
                        digestPrefix(file, snapshot.offsets[index])
                    }
                    check(controller.sendResumeResponse(snapshot.offsets, digests))
                }

                override fun onStateChanged(state: RemoteTransferProtocolController.State) = Unit
                override fun onError(message: String) { error(message) }
            }
        )
        return controller
    }

    private fun callbacks() = object : RemoteTransferProtocolController.Callbacks {
        override fun onIncomingManifest(manifest: RemoteTransferManifest.Manifest) = Unit
        override fun onIncomingChunk(chunk: RemoteDataFrame.Chunk) = Unit
        override fun onResumeRequested(manifest: RemoteTransferManifest.Manifest) = Unit
        override fun onStateChanged(state: RemoteTransferProtocolController.State) = Unit
        override fun onError(message: String) { error(message) }
    }

    private fun digestPrefix(file: File, length: Long): MessageDigest {
        val digest = MessageDigest.getInstance("SHA-256")
        var remaining = length
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(4096)
            while (remaining > 0L) {
                val wanted = minOf(buffer.size.toLong(), remaining).toInt()
                val count = input.read(buffer, 0, wanted)
                if (count < 0) error("Checkpoint file is shorter than its committed offset")
                if (count > 0) {
                    digest.update(buffer, 0, count)
                    remaining -= count
                }
            }
        }
        return digest
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
}
