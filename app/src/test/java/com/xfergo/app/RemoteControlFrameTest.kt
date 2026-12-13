package com.xfergo.app

import org.junit.Assert.*
import org.junit.Test

class RemoteControlFrameTest {
    private val transferId = "123e4567-e89b-12d3-a456-426614174000"

    @Test
    fun roundTripsManifestAndApprovalMessages() {
        val manifest = RemoteTransferManifest.Manifest(
            transferId, listOf(RemoteTransferManifest.FileEntry("photo.jpg", 42L, "a".repeat(64)))
        )
        val manifestMessage = RemoteControlFrame.Message(
            RemoteControlFrame.Type.MANIFEST, transferId, RemoteTransferManifest.encode(manifest)
        )
        val decodedManifest = RemoteControlFrame.decode(RemoteControlFrame.encode(manifestMessage))
        assertEquals(RemoteControlFrame.Type.MANIFEST, decodedManifest.type)
        assertEquals(manifest, RemoteTransferManifest.decode(decodedManifest.payload))

        val approval = RemoteControlFrame.Message(RemoteControlFrame.Type.APPROVED, transferId)
        assertEquals(approval.type, RemoteControlFrame.decode(RemoteControlFrame.encode(approval)).type)
    }

    @Test
    fun rejectsMismatchedManifestAndUnexpectedDecisionPayload() {
        val otherId = "123e4567-e89b-12d3-a456-426614174001"
        val manifest = RemoteTransferManifest.Manifest(
            otherId, listOf(RemoteTransferManifest.FileEntry("a.txt", 1L, "b".repeat(64)))
        )
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlFrame.encode(
                RemoteControlFrame.Message(RemoteControlFrame.Type.MANIFEST, transferId, RemoteTransferManifest.encode(manifest))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlFrame.encode(
                RemoteControlFrame.Message(RemoteControlFrame.Type.APPROVED, transferId, byteArrayOf(1))
            )
        }
    }

    @Test
    fun rejectsUnknownMessageTypeAndOversizedPayload() {
        val valid = RemoteControlFrame.encode(
            RemoteControlFrame.Message(RemoteControlFrame.Type.APPROVED, transferId)
        )
        val unknown = valid.copyOf().also { it[5] = 99 }
        assertThrows(IllegalArgumentException::class.java) { RemoteControlFrame.decode(unknown) }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlFrame.encode(
                RemoteControlFrame.Message(
                    RemoteControlFrame.Type.ERROR, transferId, ByteArray(513) { 1 }
                )
            )
        }
    }
    @Test
    fun roundTripsBoundedResumeOffsets() {
        val offsets = listOf(1024L, 0L, 0L)
        val payload = RemoteControlFrame.encodeResumeOffsets(offsets)
        val frame = RemoteControlFrame.Message(
            RemoteControlFrame.Type.RESUME_RESPONSE, transferId, payload
        )
        val decoded = RemoteControlFrame.decode(RemoteControlFrame.encode(frame))
        assertEquals(offsets, RemoteControlFrame.decodeResumeOffsets(decoded.payload))
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlFrame.encodeResumeOffsets(listOf(-1L))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RemoteControlFrame.decodeResumeOffsets(byteArrayOf(0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 1))
        }
    }

}
