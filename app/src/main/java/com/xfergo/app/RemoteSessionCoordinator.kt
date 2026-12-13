package com.xfergo.app

import android.content.Context
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates the Firebase signaling exchange and one WebRTC peer.
 * This class establishes the encrypted DataChannel only; the UI/file pipeline
 * must still perform receiver approval and validate transfer metadata before sending bytes.
 */
internal class RemoteSessionCoordinator(
    context: Context,
    private val signaling: FirebaseRemoteSignaling,
    private val callbacks: Callbacks
) : AutoCloseable {
    interface Callbacks {
        fun onHostSessionReady(credentials: RemoteSessionSecurity.Credentials)
        fun onConnectionState(state: PeerConnection.IceConnectionState)
        fun onDataChannelState(state: DataChannel.State)
        fun onRemotePeerFingerprint(fingerprint: String)
        fun onDataFrame(bytes: ByteArray)
        fun onError(message: String)
    }

    private enum class Role { HOST, GUEST }

    private val appContext = context.applicationContext
    private val closed = AtomicBoolean(false)
    private val lock = Any()
    private val pendingLocalCandidates = ArrayDeque<FirebaseRemoteSignaling.IceCandidate>()
    private val subscriptions = mutableListOf<FirebaseRemoteSignaling.Subscription>()
    @Volatile private var role: Role? = null
    @Volatile private var credentials: RemoteSessionSecurity.Credentials? = null
    @Volatile private var peer: RemoteWebRtcPeer? = null
    @Volatile private var signalingReady = false

    fun startHost() {
        checkOpen()
        check(role == null) { "Remote session has already started" }
        val session = RemoteSessionSecurity.createCredentials()
        credentials = session
        role = Role.HOST
        peer = createPeer()
        peer!!.createOffer()
    }

    fun joinAsGuest(session: RemoteSessionSecurity.Credentials) {
        checkOpen()
        check(role == null) { "Remote session has already started" }
        RemoteSessionSecurity.requireValidSession(
            session.sessionId, session.secret, session.expiresAtEpochSeconds
        )
        credentials = session
        role = Role.GUEST
        signaling.joinSession(
            session,
            onOffer = { offer ->
                if (closed.get()) return@joinSession
                val newPeer = createPeer()
                observeRemoteCandidates(FirebaseRemoteSignaling.PeerRole.HOST)
                newPeer.acceptOfferAndCreateAnswer(offer.sdp)
            },
            onError = ::reportError
        )
    }

    fun sendFrame(bytes: ByteArray): Boolean {
        checkOpen()
        return peer?.send(bytes) ?: false
    }

    private fun createPeer(): RemoteWebRtcPeer = RemoteWebRtcPeer(appContext, object : RemoteWebRtcPeer.Callbacks {
        override fun onLocalDescription(type: SessionDescription.Type, sdp: String) {
            when (role) {
                Role.HOST -> {
                    if (type != SessionDescription.Type.OFFER) {
                        reportError("Unexpected local WebRTC description for host")
                        return
                    }
                    val session = credentials ?: return
                    signaling.createSession(
                        session,
                        sdp,
                        onComplete = {
                            if (closed.get()) {
                                signaling.deleteSession(session, {}, {})
                                return@createSession
                            }
                            signalingReady = true
                            callbacks.onHostSessionReady(session)
                            observeAnswer()
                            observeRemoteCandidates(FirebaseRemoteSignaling.PeerRole.GUEST)
                            flushLocalCandidates()
                        },
                        onError = ::reportError
                    )
                }
                Role.GUEST -> {
                    if (type != SessionDescription.Type.ANSWER) {
                        reportError("Unexpected local WebRTC description for guest")
                        return
                    }
                    val session = credentials ?: return
                    signaling.publishAnswer(
                        session,
                        sdp,
                        onComplete = {
                            if (closed.get()) return@publishAnswer
                            signalingReady = true
                            flushLocalCandidates()
                        },
                        onError = ::reportError
                    )
                }
                null -> reportError("Remote session role is missing")
            }
        }

        override fun onLocalIceCandidate(candidate: IceCandidate) {
            val value = FirebaseRemoteSignaling.IceCandidate(
                candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex
            )
            synchronized(lock) {
                if (!signalingReady) {
                    if (pendingLocalCandidates.size >= MAX_PENDING_CANDIDATES) {
                        reportError("Too many pending WebRTC network candidates")
                        return
                    }
                    pendingLocalCandidates.addLast(value)
                    return
                }
            }
            publishLocalCandidate(value)
        }

        override fun onConnectionState(state: PeerConnection.IceConnectionState) {
            callbacks.onConnectionState(state)
        }

        override fun onDataChannelState(state: DataChannel.State) {
            callbacks.onDataChannelState(state)
        }

        override fun onRemotePeerFingerprint(fingerprint: String) {
            if (!closed.get()) callbacks.onRemotePeerFingerprint(fingerprint)
        }

        override fun onData(bytes: ByteArray) {
            if (!closed.get()) callbacks.onDataFrame(bytes)
        }

        override fun onError(message: String) {
            reportError(message)
        }
    }).also { peer = it }

    private fun observeAnswer() {
        val session = credentials ?: return
        signaling.observeAnswer(
            session,
            onAnswer = { sdp -> runCatching { peer?.acceptAnswer(sdp) }.onFailure { reportError(it.message ?: "Invalid remote answer") } },
            onError = ::reportError,
            onReady = ::addSubscription
        )
    }

    private fun observeRemoteCandidates(remoteRole: FirebaseRemoteSignaling.PeerRole) {
        val session = credentials ?: return
        signaling.observeIceCandidates(
            session,
            remoteRole,
            onCandidate = { candidate ->
                runCatching { peer?.addRemoteIceCandidate(candidate) }
                    .onFailure { reportError(it.message ?: "Could not add remote network candidate") }
            },
            onError = ::reportError,
            onReady = ::addSubscription
        )
    }

    private fun flushLocalCandidates() {
        val queued = synchronized(lock) {
            buildList {
                while (pendingLocalCandidates.isNotEmpty()) add(pendingLocalCandidates.removeFirst())
            }
        }
        queued.forEach(::publishLocalCandidate)
    }

    private fun publishLocalCandidate(candidate: FirebaseRemoteSignaling.IceCandidate) {
        val session = credentials ?: return
        val localRole = when (role) {
            Role.HOST -> FirebaseRemoteSignaling.PeerRole.HOST
            Role.GUEST -> FirebaseRemoteSignaling.PeerRole.GUEST
            null -> return
        }
        signaling.publishIceCandidate(session, localRole, candidate, {}, ::reportError)
    }

    private fun addSubscription(subscription: FirebaseRemoteSignaling.Subscription) {
        if (closed.get()) subscription.close()
        else synchronized(lock) { subscriptions.add(subscription) }
    }

    private fun reportError(error: Exception) {
        if (!closed.get()) callbacks.onError(error.message ?: "Remote connection failed")
    }

    private fun reportError(message: String) {
        if (!closed.get()) callbacks.onError(message)
    }

    private fun checkOpen() {
        check(!closed.get()) { "Remote session is closed" }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val activeSubscriptions = synchronized(lock) {
            subscriptions.toList().also { subscriptions.clear(); pendingLocalCandidates.clear() }
        }
        activeSubscriptions.forEach { runCatching { it.close() } }
        peer?.close()
        peer = null
        val session = credentials
        if (role == Role.HOST && session != null) {
            signaling.deleteSession(session, {}, {})
        }
    }

    companion object {
        private const val MAX_PENDING_CANDIDATES = 128
    }
}
