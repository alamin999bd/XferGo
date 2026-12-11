package com.xfergo.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResumeSocketIntegrationTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test
    fun resumesAfterSocketDisconnectFromLastDurableChunk() {
        val root = temporaryFolder.newFolder()
        val received = java.io.File(root, "Received").apply { mkdirs() }
        val metadata = java.io.File(root, "resume").apply { mkdirs() }
        val store = ResumeManifestStore(metadata)
        val fingerprint = "ab".repeat(32)
        val transferId = UUID.randomUUID().toString()
        val source = ByteArray(300_000) { index -> (index % 251).toByte() }
        val sourceHash = MessageDigest.getInstance("SHA-256").digest(source)
            .joinToString("") { "%02x".format(it) }
        val request = ResumeHandshake.Request(
            transferId,
            fingerprint,
            listOf(ResumeHandshake.FileIdentity(0, "socket-test.bin", source.size.toLong(), sourceHash))
        )
        val firstChunkSize = 128 * 1024
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val serverPort = server.localPort
        val failure = AtomicReference<Throwable?>(null)

        val receiverThread = Thread {
            try {
                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    val firstRequest = ResumeHandshake.readRequest(input)
                    val firstInspection = ReceiverResumeCoordinator(received, store, fingerprint).inspect(firstRequest)
                    assertEquals(ResumeHandshake.Decision.START_NEW, firstInspection.response.decision)
                    ResumeHandshake.writeResponse(output, firstInspection.response, firstRequest)

                    val partialName = ".xfergo-$transferId.part"
                    val partial = java.io.File(received, partialName)
                    assertTrue(partial.createNewFile())
                    val initialManifest = ResumeManifest(
                        transferId, 0, "socket-test.bin", source.size.toLong(), 0L,
                        fingerprint, partialName, System.currentTimeMillis(), sourceHash
                    )
                    store.save(initialManifest)
                    val writer = DurableChunkWriter(partial, store, initialManifest)
                    val firstFrame = TransferChunkFrame.read(input)
                    assertEquals(transferId, firstFrame.transferId)
                    assertEquals(0, firstFrame.fileIndex)
                    assertEquals(0L, firstFrame.offset)
                    assertEquals(firstChunkSize, firstFrame.bytes.size)
                    writer.append(0L, firstFrame.bytes)
                }

                server.accept().use { socket ->
                    socket.soTimeout = 5_000
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
                    val secondRequest = ResumeHandshake.readRequest(input)
                    val inspection = ReceiverResumeCoordinator(received, store, fingerprint).inspect(secondRequest)
                    assertEquals(ResumeHandshake.Decision.RESUME, inspection.response.decision)
                    assertEquals(firstChunkSize.toLong(), inspection.response.offset)
                    ResumeHandshake.writeResponse(output, inspection.response, secondRequest)

                    val manifest = inspection.manifest ?: error("Resume manifest missing")
                    val partial = inspection.partialFile ?: error("Resume partial file missing")
                    val writer = DurableChunkWriter(partial, store, manifest)
                    writer.recoverAndVerify()
                    val frame = TransferChunkFrame.read(input)
                    assertEquals(transferId, frame.transferId)
                    assertEquals(0, frame.fileIndex)
                    assertEquals(firstChunkSize.toLong(), frame.offset)
                    writer.append(frame.offset, frame.bytes)

                    val senderDigest = ByteArray(32)
                    input.readFully(senderDigest)
                    val actualDigest = MessageDigest.getInstance("SHA-256").digest(partial.readBytes())
                    assertArrayEquals(senderDigest, actualDigest)
                    assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(source), actualDigest)

                    val finalFile = java.io.File(received, "socket-test.bin")
                    assertTrue(partial.renameTo(finalFile))
                    val latest = store.load(transferId) ?: error("Completed manifest missing")
                    store.save(latest.copy(
                        committedOffset = source.size.toLong(),
                        updatedAtMillis = System.currentTimeMillis(),
                        completed = true,
                        completedFileName = finalFile.name
                    ))
                }
            } catch (error: Throwable) {
                failure.set(error)
            } finally {
                runCatching { server.close() }
            }
        }
        receiverThread.start()

        Socket("127.0.0.1", serverPort).use { socket ->
            socket.soTimeout = 5_000
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            ResumeHandshake.writeRequest(output, request)
            val response = ResumeHandshake.readResponse(input, request)
            assertEquals(ResumeHandshake.Decision.START_NEW, response.decision)
            TransferChunkFrame.write(output, TransferChunkFrame.Frame(
                transferId, 0, 0L, source.copyOfRange(0, firstChunkSize)
            ))
        }

        Socket("127.0.0.1", serverPort).use { socket ->
            socket.soTimeout = 5_000
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
            ResumeHandshake.writeRequest(output, request)
            val response = ResumeHandshake.readResponse(input, request)
            assertEquals(ResumeHandshake.Decision.RESUME, response.decision)
            assertEquals(firstChunkSize.toLong(), response.offset)
            TransferChunkFrame.write(output, TransferChunkFrame.Frame(
                transferId, 0, firstChunkSize.toLong(), source.copyOfRange(firstChunkSize, source.size)
            ))
            output.write(MessageDigest.getInstance("SHA-256").digest(source))
            output.flush()
        }

        receiverThread.join(10_000)
        assertFalse("Receiver socket test timed out", receiverThread.isAlive)
        failure.get()?.let { throw AssertionError("Receiver socket test failed", it) }
        val finalFile = java.io.File(received, "socket-test.bin")
        assertTrue(finalFile.isFile)
        assertArrayEquals(source, finalFile.readBytes())
        assertTrue(store.load(transferId)?.completed == true)
    }
}
