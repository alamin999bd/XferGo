package com.xfergo.app

import android.content.Context
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One-to-one WebRTC peer transport. Firebase is deliberately not referenced here:
 * callers exchange SDP/ICE through FirebaseRemoteSignaling and send file bytes only
 * through this encrypted WebRTC DataChannel.
 */
internal class RemoteWebRtcPeer(
    context: Context,
    private val callbacks: Callbacks
) : AutoCloseable {
    interface Callbacks {
        fun onLocalDescription(type: SessionDescription.Type, sdp: String)
        fun onLocalIceCandidate(candidate: IceCandidate)
        fun onConnectionState(state: PeerConnection.IceConnectionState)
        fun onDataChannelState(state: DataChannel.State)
        fun onRemotePeerFingerprint(fingerprint: String)
        fun onData(bytes: ByteArray)
        fun onError(message: String)
    }

    private val closed = AtomicBoolean(false)
    private val peerConnection: PeerConnection
    @Volatile private var dataChannel: DataChannel? = null
    @Volatile private var pendingRemoteFingerprint: String? = null
    private val fingerprintReported = AtomicBoolean(false)

    init {
        val factory = getFactory(context.applicationContext)
        val stun = PeerConnection.IceServer.builder(STUN_SERVER).createIceServer()
        val configuration = PeerConnection.RTCConfiguration(listOf(stun)).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        peerConnection = requireNotNull(factory.createPeerConnection(configuration, createPeerObserver())) {
            "Could not create WebRTC peer connection"
        }
    }

    fun createOffer() {
        checkOpen()
        attachLocalDataChannel()
        peerConnection.createOffer(sdpObserver(SessionDescription.Type.OFFER), MediaConstraints())
    }

    fun acceptOfferAndCreateAnswer(offerSdp: String) {
        checkOpen()
        RemoteSessionSecurity.requireValidSdp(offerSdp)
        pendingRemoteFingerprint = RemoteSdpFingerprint.extractSha256(offerSdp)
        peerConnection.setRemoteDescription(
            sdpObserver(SessionDescription.Type.ANSWER),
            SessionDescription(SessionDescription.Type.OFFER, offerSdp)
        )
    }

    fun acceptAnswer(answerSdp: String) {
        checkOpen()
        RemoteSessionSecurity.requireValidSdp(answerSdp)
        pendingRemoteFingerprint = RemoteSdpFingerprint.extractSha256(answerSdp)
        peerConnection.setRemoteDescription(
            object : SdpObserverAdapter() {
                override fun onSetSuccess() = Unit
            },
            SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        )
    }

    fun addRemoteIceCandidate(candidate: FirebaseRemoteSignaling.IceCandidate): Boolean {
        checkOpen()
        RemoteSessionSecurity.requireValidIceCandidate(candidate.sdp)
        require(candidate.sdpMLineIndex >= 0) { "Invalid ICE media-line index" }
        return peerConnection.addIceCandidate(
            IceCandidate(candidate.sdpMid, candidate.sdpMLineIndex, candidate.sdp)
        )
    }

    /**
     * Sends one already-framed binary payload. False means the channel is not ready
     * or WebRTC's send buffer rejected the payload; callers must pause/retry safely.
     */
    fun send(bytes: ByteArray): Boolean {
        checkOpen()
        require(bytes.isNotEmpty() && bytes.size <= RemoteDataFrame.MAX_CHUNK_BYTES + 64) {
            "Remote payload exceeds the bounded DataChannel frame size"
        }
        val channel = dataChannel ?: return false
        if (channel.state() != DataChannel.State.OPEN) return false
        return channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), true))
    }

    private fun attachLocalDataChannel() {
        val init = DataChannel.Init().apply { ordered = true }
        val channel = peerConnection.createDataChannel(DATA_CHANNEL_LABEL, init)
            ?: throw IllegalStateException("Could not create WebRTC DataChannel")
        attachDataChannel(channel)
    }

    private fun attachDataChannel(channel: DataChannel) {
        if (closed.get()) {
            channel.close()
            channel.dispose()
            return
        }
        dataChannel?.let { old ->
            if (old !== channel) {
                old.unregisterObserver()
                old.close()
                old.dispose()
            }
        }
        dataChannel = channel
        channel.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) = Unit
            override fun onStateChange() {
                val state = channel.state()
                if (state == DataChannel.State.OPEN && fingerprintReported.compareAndSet(false, true)) {
                    pendingRemoteFingerprint?.let(callbacks::onRemotePeerFingerprint)
                }
                callbacks.onDataChannelState(state)
            }
            override fun onMessage(buffer: DataChannel.Buffer) {
                if (closed.get() || !buffer.binary) {
                    if (!buffer.binary) callbacks.onError("Remote DataChannel received an unexpected text message")
                    return
                }
                val data = ByteArray(buffer.data.remaining())
                buffer.data.get(data)
                if (data.size > RemoteDataFrame.MAX_CHUNK_BYTES + 64) {
                    callbacks.onError("Remote DataChannel frame is too large")
                    close()
                    return
                }
                callbacks.onData(data)
            }
        })
        val initialState = channel.state()
        if (initialState == DataChannel.State.OPEN && fingerprintReported.compareAndSet(false, true)) {
            pendingRemoteFingerprint?.let(callbacks::onRemotePeerFingerprint)
        }
        callbacks.onDataChannelState(initialState)
    }

    private fun sdpObserver(type: SessionDescription.Type): SdpObserver =
        object : SdpObserverAdapter() {
            override fun onCreateSuccess(description: SessionDescription) {
                if (closed.get()) return
                peerConnection.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() {
                        if (!closed.get()) {
                            runCatching { RemoteSessionSecurity.requireValidSdp(description.description) }
                                .onSuccess { callbacks.onLocalDescription(type, description.description) }
                                .onFailure { callbacks.onError(it.message ?: "Invalid local WebRTC description") }
                        }
                    }
                    override fun onSetFailure(error: String) {
                        callbacks.onError("Could not set local WebRTC description: $error")
                    }
                }, description)
            }

            override fun onCreateFailure(error: String) {
                callbacks.onError("Could not create WebRTC description: $error")
            }

            override fun onSetSuccess() {
                if (type == SessionDescription.Type.ANSWER && !closed.get()) {
                    peerConnection.createAnswer(sdpObserver(SessionDescription.Type.ANSWER), MediaConstraints())
                }
            }

            override fun onSetFailure(error: String) {
                callbacks.onError("Could not set remote WebRTC offer: $error")
            }
        }

    private fun createPeerObserver(): PeerConnection.Observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState) = Unit
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {
            callbacks.onConnectionState(state)
        }
        override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) = Unit
        override fun onIceCandidate(candidate: IceCandidate) {
            if (!closed.get()) callbacks.onLocalIceCandidate(candidate)
        }
        override fun onIceCandidatesRemoved(candidates: Array<IceCandidate>) = Unit
        override fun onAddStream(stream: org.webrtc.MediaStream) = Unit
        override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
        override fun onDataChannel(channel: DataChannel) {
            attachDataChannel(channel)
        }
        override fun onRenegotiationNeeded() = Unit
    }

    private fun checkOpen() {
        check(!closed.get()) { "WebRTC peer is already closed" }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        dataChannel?.let { channel ->
            runCatching { channel.unregisterObserver() }
            runCatching { channel.close() }
            runCatching { channel.dispose() }
        }
        dataChannel = null
        runCatching { peerConnection.close() }
        runCatching { peerConnection.dispose() }
    }

    private abstract class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(description: SessionDescription) = Unit
        override fun onSetSuccess() = Unit
        override fun onCreateFailure(error: String) = Unit
        override fun onSetFailure(error: String) = Unit
    }

    companion object {
        private const val DATA_CHANNEL_LABEL = "xfergo-files-v1"
        private const val STUN_SERVER = "stun:stun.l.google.com:19302"

        @Volatile private var peerFactory: PeerConnectionFactory? = null

        private fun getFactory(context: Context): PeerConnectionFactory {
            peerFactory?.let { return it }
            return synchronized(this) {
                peerFactory?.let { return@synchronized it }
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context)
                        .createInitializationOptions()
                )
                PeerConnectionFactory.builder().createPeerConnectionFactory().also {
                    peerFactory = it
                }
            }
        }
    }
}
