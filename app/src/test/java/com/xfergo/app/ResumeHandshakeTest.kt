package com.xfergo.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ResumeHandshakeTest {
    private val request = ResumeHandshake.Request(
        transferId = "123e4567-e89b-12d3-a456-426614174000",
        receiverFingerprint = "ab".repeat(32),
        files = listOf(
            ResumeHandshake.FileIdentity(0, "বাংলা.pdf", 4096L, "cd".repeat(32)),
            ResumeHandshake.FileIdentity(1, "photo.jpg", 8192L, "ef".repeat(32))
        )
    )

    @Test
    fun roundTripsResumeRequest() {
        val bytes = ByteArrayOutputStream()
        ResumeHandshake.writeRequest(DataOutputStream(bytes), request)
        val decoded = ResumeHandshake.readRequest(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        assertEquals(request, decoded)
    }

    @Test
    fun roundTripsResumeAtCommittedOffset() {
        val response = ResumeHandshake.Response(
            ResumeHandshake.Decision.RESUME, request.transferId, 1, 4096L
        )
        val bytes = ByteArrayOutputStream()
        ResumeHandshake.writeResponse(DataOutputStream(bytes), response, request)
        val decoded = ResumeHandshake.readResponse(
            DataInputStream(ByteArrayInputStream(bytes.toByteArray())), request
        )
        assertEquals(response, decoded)
    }

    @Test
    fun roundTripsAlreadyCompletedDecision() {
        val response = ResumeHandshake.Response(
            ResumeHandshake.Decision.COMPLETE, request.transferId, request.files.size, 0L
        )
        val bytes = ByteArrayOutputStream()
        ResumeHandshake.writeResponse(DataOutputStream(bytes), response, request)
        assertEquals(response, ResumeHandshake.readResponse(
            DataInputStream(ByteArrayInputStream(bytes.toByteArray())), request
        ))
    }

    @Test
    fun rejectsCompletedDecisionBeforeAllFiles() {
        val response = ResumeHandshake.Response(
            ResumeHandshake.Decision.COMPLETE, request.transferId, request.files.size - 1, 0L
        )
        assertThrows(IllegalArgumentException::class.java) {
            ResumeHandshake.writeResponse(DataOutputStream(ByteArrayOutputStream()), response, request)
        }
    }

    @Test
    fun acceptsStartNewDecision() {
        val response = ResumeHandshake.Response(
            ResumeHandshake.Decision.START_NEW, request.transferId, 0, 0L
        )
        val bytes = ByteArrayOutputStream()
        ResumeHandshake.writeResponse(DataOutputStream(bytes), response, request)
        assertEquals(response, ResumeHandshake.readResponse(
            DataInputStream(ByteArrayInputStream(bytes.toByteArray())), request
        ))
    }

    @Test
    fun rejectsTransferIdMismatch() {
        val response = ResumeHandshake.Response(
            ResumeHandshake.Decision.RESUME, "123e4567-e89b-12d3-a456-426614174001", 0, 1L
        )
        assertThrows(IllegalArgumentException::class.java) {
            ResumeHandshake.writeResponse(DataOutputStream(ByteArrayOutputStream()), response, request)
        }
    }

    @Test
    fun rejectsOffsetBeyondDeclaredFileSize() {
        val response = ResumeHandshake.Response(
            ResumeHandshake.Decision.RESUME, request.transferId, 0, 4097L
        )
        assertThrows(IllegalArgumentException::class.java) {
            ResumeHandshake.writeResponse(DataOutputStream(ByteArrayOutputStream()), response, request)
        }
    }

    @Test
    fun rejectsUnsafeFileNameAndNonSequentialIndexes() {
        val unsafe = request.copy(files = listOf(
            ResumeHandshake.FileIdentity(0, "../escape", 1L, "aa".repeat(32))
        ))
        assertThrows(IllegalArgumentException::class.java) {
            ResumeHandshake.writeRequest(DataOutputStream(ByteArrayOutputStream()), unsafe)
        }
        val unordered = request.copy(files = request.files.reversed())
        assertThrows(IllegalArgumentException::class.java) {
            ResumeHandshake.writeRequest(DataOutputStream(ByteArrayOutputStream()), unordered)
        }
    }

    @Test
    fun rejectsMalformedRequestMarker() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeInt(0) }
        assertThrows(IllegalArgumentException::class.java) {
            ResumeHandshake.readRequest(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }
    }
}
