package com.xfergo.app

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.database.ChildEventListener
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener

/**
 * Firebase is a signaling channel only. No file bytes or filenames are written here.
 * The Firebase DatabaseReference must be supplied by the app only after Firebase is configured.
 */
internal class FirebaseRemoteSignaling(
    private val auth: FirebaseAuth,
    private val sessionsRoot: DatabaseReference
) {
    data class Offer(val sdp: String, val expiresAtEpochSeconds: Long, val ownerUid: String)
    data class IceCandidate(val sdp: String, val sdpMid: String?, val sdpMLineIndex: Int)
    enum class PeerRole { HOST, GUEST }

    interface Subscription { fun close() }

    fun createSession(
        credentials: RemoteSessionSecurity.Credentials,
        offerSdp: String,
        onComplete: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        RemoteSessionSecurity.requireValidSession(
            credentials.sessionId, credentials.secret, credentials.expiresAtEpochSeconds
        )
        RemoteSessionSecurity.requireValidSdp(offerSdp)
        withUser(onError) { user ->
            val record = mapOf(
                "ownerUid" to user.uid,
                "secretHash" to RemoteSessionSecurity.hashSecret(credentials.secret),
                "createdAt" to System.currentTimeMillis() / 1000L,
                "expiresAt" to credentials.expiresAtEpochSeconds,
                "offerSdp" to offerSdp
            )
            sessionReference(credentials).setValue(record)
                .addOnSuccessListener { onComplete() }
                .addOnFailureListener { onError(it) }
        }
    }

    fun joinSession(
        credentials: RemoteSessionSecurity.Credentials,
        onOffer: (Offer) -> Unit,
        onError: (Exception) -> Unit
    ) {
        readAuthorizedSession(credentials, onError) { snapshot, _ ->
            val sdp = snapshot.child("offerSdp").getValue(String::class.java)
                ?: return@readAuthorizedSession onError(IllegalStateException("Remote offer is missing"))
            val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
                ?: return@readAuthorizedSession onError(IllegalStateException("Remote session owner is missing"))
            RemoteSessionSecurity.requireValidSdp(sdp)
            onOffer(Offer(sdp, credentials.expiresAtEpochSeconds, ownerUid))
        }
    }

    fun publishAnswer(
        credentials: RemoteSessionSecurity.Credentials,
        answerSdp: String,
        onComplete: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        RemoteSessionSecurity.requireValidSdp(answerSdp)
        readAuthorizedSession(credentials, onError) { snapshot, user ->
            val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
            if (ownerUid == user.uid) {
                onError(IllegalStateException("The session owner cannot publish the guest answer"))
                return@readAuthorizedSession
            }
            val sessionRef = sessionReference(credentials)
            sessionRef.child("guestUid").setValue(user.uid)
                .addOnSuccessListener {
                    sessionRef.child("answerSdp").setValue(answerSdp)
                        .addOnSuccessListener { onComplete() }
                        .addOnFailureListener { onError(it) }
                }
                .addOnFailureListener { onError(it) }
        }
    }

    fun observeAnswer(
        credentials: RemoteSessionSecurity.Credentials,
        onAnswer: (String) -> Unit,
        onError: (Exception) -> Unit,
        onReady: (Subscription) -> Unit
    ) {
        readAuthorizedSession(credentials, onError) { snapshot, user ->
            val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
            if (ownerUid != user.uid) {
                onError(IllegalStateException("Only the session owner can wait for its answer"))
                return@readAuthorizedSession
            }
            val ref = sessionReference(credentials).child("answerSdp")
            val listener = object : ValueEventListener {
                override fun onDataChange(value: DataSnapshot) {
                    val answer = value.getValue(String::class.java) ?: return
                    runCatching { RemoteSessionSecurity.requireValidSdp(answer) }
                        .onSuccess { onAnswer(answer) }
                        .onFailure { onError(IllegalArgumentException(it.message ?: "Invalid remote answer")) }
                }
                override fun onCancelled(error: DatabaseError) { onError(error.toException()) }
            }
            ref.addValueEventListener(listener)
            onReady(object : Subscription { override fun close() { ref.removeEventListener(listener) } })
        }
    }

    fun publishIceCandidate(
        credentials: RemoteSessionSecurity.Credentials,
        role: PeerRole,
        candidate: IceCandidate,
        onComplete: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        RemoteSessionSecurity.requireValidIceCandidate(candidate.sdp)
        require(candidate.sdpMLineIndex >= 0) { "Invalid ICE media-line index" }
        readAuthorizedSession(credentials, onError) { snapshot, user ->
            val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
            if (role == PeerRole.HOST && ownerUid != user.uid) {
                onError(IllegalStateException("Only the session owner can publish host ICE candidates"))
                return@readAuthorizedSession
            }
            if (role == PeerRole.GUEST && ownerUid == user.uid) {
                onError(IllegalStateException("Session owner cannot publish guest ICE candidates"))
                return@readAuthorizedSession
            }
            val path = if (role == PeerRole.HOST) "hostCandidates" else "guestCandidates"
            val value = mapOf(
                "candidate" to candidate.sdp,
                "sdpMid" to candidate.sdpMid,
                "sdpMLineIndex" to candidate.sdpMLineIndex
            )
            sessionReference(credentials).child(path).push().setValue(value)
                .addOnSuccessListener { onComplete() }
                .addOnFailureListener { onError(it) }
        }
    }

    fun observeIceCandidates(
        credentials: RemoteSessionSecurity.Credentials,
        remoteRole: PeerRole,
        onCandidate: (IceCandidate) -> Unit,
        onError: (Exception) -> Unit,
        onReady: (Subscription) -> Unit
    ) {
        readAuthorizedSession(credentials, onError) { snapshot, user ->
            val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
            if (!canObserveCandidates(remoteRole, ownerUid, user.uid)) {
                onError(IllegalStateException("Remote ICE role does not match this device"))
                return@readAuthorizedSession
            }
            val path = if (remoteRole == PeerRole.HOST) "hostCandidates" else "guestCandidates"
            val ref = sessionReference(credentials).child(path)
            val listener = object : ChildEventListener {
                override fun onChildAdded(value: DataSnapshot, previousChildName: String?) {
                    val sdp = value.child("candidate").getValue(String::class.java) ?: return
                    val mid = value.child("sdpMid").getValue(String::class.java)
                    val line = value.child("sdpMLineIndex").getValue(Int::class.javaObjectType) ?: return
                    runCatching {
                        RemoteSessionSecurity.requireValidIceCandidate(sdp)
                        require(line >= 0)
                        IceCandidate(sdp, mid, line)
                    }.onSuccess(onCandidate)
                        .onFailure { onError(IllegalArgumentException(it.message ?: "Invalid remote ICE candidate")) }
                }
                override fun onChildChanged(snapshot: DataSnapshot, previousChildName: String?) = Unit
                override fun onChildRemoved(snapshot: DataSnapshot) = Unit
                override fun onChildMoved(snapshot: DataSnapshot, previousChildName: String?) = Unit
                override fun onCancelled(error: DatabaseError) { onError(error.toException()) }
            }
            ref.addChildEventListener(listener)
            onReady(object : Subscription { override fun close() { ref.removeEventListener(listener) } })
        }
    }

    fun deleteSession(
        credentials: RemoteSessionSecurity.Credentials,
        onComplete: () -> Unit,
        onError: (Exception) -> Unit
    ) {
        if (!RemoteSessionSecurity.isValidToken(credentials.sessionId) ||
            !RemoteSessionSecurity.isValidToken(credentials.secret)
        ) {
            onError(IllegalArgumentException("Invalid remote session credentials"))
            return
        }
        withUser(onError) { user ->
            val sessionRef = sessionReference(credentials)
            sessionRef.get()
                .addOnSuccessListener { snapshot ->
                    if (!snapshot.exists()) {
                        onComplete()
                        return@addOnSuccessListener
                    }
                    val ownerUid = snapshot.child("ownerUid").getValue(String::class.java)
                    val hash = snapshot.child("secretHash").getValue(String::class.java)
                    if (ownerUid != user.uid || hash == null ||
                        !RemoteSessionSecurity.constantTimeEquals(
                            hash, RemoteSessionSecurity.hashSecret(credentials.secret)
                        )
                    ) {
                        onError(IllegalStateException("Only the authenticated session owner can delete this signaling session"))
                        return@addOnSuccessListener
                    }
                    sessionRef.removeValue()
                        .addOnSuccessListener { onComplete() }
                        .addOnFailureListener { onError(it) }
                }
                .addOnFailureListener { onError(it) }
        }
    }

    private fun sessionReference(credentials: RemoteSessionSecurity.Credentials): DatabaseReference =
        sessionsRoot.child(credentials.sessionId).child(credentials.secret)

    private fun readAuthorizedSession(
        credentials: RemoteSessionSecurity.Credentials,
        onError: (Exception) -> Unit,
        onSnapshot: (DataSnapshot, FirebaseUser) -> Unit
    ) {
        try {
            RemoteSessionSecurity.requireValidSession(
                credentials.sessionId, credentials.secret, credentials.expiresAtEpochSeconds
            )
        } catch (error: Exception) {
            onError(error)
            return
        }
        withUser(onError) { user ->
            sessionReference(credentials).get()
                .addOnSuccessListener { snapshot ->
                    if (!snapshot.exists()) {
                        onError(IllegalStateException("Remote pairing session was not found"))
                        return@addOnSuccessListener
                    }
                    val expiry = snapshot.child("expiresAt").getValue(Long::class.javaObjectType)
                    val hash = snapshot.child("secretHash").getValue(String::class.java)
                    if (expiry == null || expiry != credentials.expiresAtEpochSeconds ||
                        !RemoteSessionSecurity.isValidExpiry(expiry) ||
                        hash == null || !RemoteSessionSecurity.constantTimeEquals(
                            hash, RemoteSessionSecurity.hashSecret(credentials.secret)
                        )
                    ) {
                        onError(IllegalStateException("Remote pairing session is invalid or expired"))
                        return@addOnSuccessListener
                    }
                    onSnapshot(snapshot, user)
                }
                .addOnFailureListener { onError(it) }
        }
    }

    private fun withUser(onError: (Exception) -> Unit, action: (FirebaseUser) -> Unit) {
        val current = auth.currentUser
        if (current != null) {
            action(current)
            return
        }
        auth.signInAnonymously()
            .addOnSuccessListener { result ->
                val user = result.user
                if (user == null) onError(IllegalStateException("Firebase anonymous sign-in returned no user"))
                else action(user)
            }
            .addOnFailureListener { onError(it) }
    }

    companion object {
        internal fun canObserveCandidates(remoteRole: PeerRole, ownerUid: String?, currentUid: String): Boolean =
            when (remoteRole) {
                PeerRole.HOST -> !ownerUid.isNullOrBlank() && ownerUid != currentUid
                PeerRole.GUEST -> !ownerUid.isNullOrBlank() && ownerUid == currentUid
            }

        /**
         * Loads the owner's Firebase Android config from app/src/main/assets/google-services.json.
         * Returns null when no matching app/database config is installed, leaving LAN mode unaffected.
         */
        fun createIfConfigured(context: Context): FirebaseRemoteSignaling? = runCatching {
            val json = context.assets.open("google-services.json").bufferedReader().use { it.readText() }
            val root = org.json.JSONObject(json)
            val project = root.getJSONObject("project_info")
            val clients = root.getJSONArray("client")
            val client = (0 until clients.length())
                .map { clients.getJSONObject(it) }
                .firstOrNull {
                    it.getJSONObject("client_info").getJSONObject("android_client_info")
                        .optString("package_name") == "com.xfergo.app"
                } ?: return null
            val clientInfo = client.getJSONObject("client_info")
            val appId = clientInfo.optString("mobilesdk_app_id")
            val apiKeys = client.optJSONArray("api_key") ?: return null
            val apiKey = (0 until apiKeys.length())
                .map { apiKeys.getJSONObject(it).optString("current_key") }
                .firstOrNull { it.isNotBlank() } ?: return null
            val projectId = project.optString("project_id")
            val senderId = project.optString("project_number")
            val databaseUrl = project.optString("firebase_url")
            if (appId.isBlank() || projectId.isBlank() || senderId.isBlank() || databaseUrl.isBlank()) {
                return null
            }
            val options = FirebaseOptions.Builder()
                .setApplicationId(appId)
                .setApiKey(apiKey)
                .setProjectId(projectId)
                .setGcmSenderId(senderId)
                .setDatabaseUrl(databaseUrl)
                .apply {
                    val bucket = project.optString("storage_bucket")
                    if (bucket.isNotBlank()) setStorageBucket(bucket)
                }
                .build()
            val app = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
                ?: FirebaseApp.initializeApp(context, options)
                ?: return null
            if (app.options.applicationId != appId || app.options.projectId != projectId) return null
            val database = FirebaseDatabase.getInstance(app, databaseUrl)
            FirebaseRemoteSignaling(
                FirebaseAuth.getInstance(app),
                database.getReference("xfergoRemoteSessions")
            )
        }.getOrNull()
    }

}
