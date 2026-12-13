package com.xfergo.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CallMade
import androidx.compose.material.icons.filled.CallReceived
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import java.util.Locale
import java.util.Collections

private data class XferGoPalette(
    val background: Color, val panel: Color, val accent: Color, val muted: Color,
    val onSurface: Color, val onAccent: Color
)
private val DarkPalette = XferGoPalette(Color(0xFF071426), Color(0xFF10243B), Color(0xFF35D6E8), Color(0xFF9DB3C9), Color.White, Color(0xFF071426))
private val LightPalette = XferGoPalette(Color(0xFFF3F7FB), Color.White, Color(0xFF007C91), Color(0xFF526577), Color(0xFF13283D), Color.White)
private val LocalXferGoPalette = staticCompositionLocalOf { DarkPalette }
private val Navy: Color
    @Composable get() = LocalXferGoPalette.current.background
private val Panel: Color
    @Composable get() = LocalXferGoPalette.current.panel
private val Cyan: Color
    @Composable get() = LocalXferGoPalette.current.accent
private val Muted: Color
    @Composable get() = LocalXferGoPalette.current.muted
private val MainHandler = Handler(Looper.getMainLooper())

private data class PickedFile(val uri: Uri, val name: String, val size: Long)
private data class ReceiverTarget(val host: String, val pin: String, val fingerprint: String, val nonce: String?)
private data class PendingReceiveRequest(val sessionId: String, val files: List<LocalTransferEngine.IncomingFile>)
private data class ReceiveProgressState(
    val fileName: String,
    val fileProgress: Float,
    val overallProgress: Float,
    val progressText: String,
    val speedText: String,
    val etaText: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val preferences = getSharedPreferences("xfergo_settings", MODE_PRIVATE)
        setContent {
            var lightTheme by remember { mutableStateOf(preferences.getBoolean("light_theme", false)) }
            val palette = if (lightTheme) LightPalette else DarkPalette
            CompositionLocalProvider(LocalXferGoPalette provides palette) {
                MaterialTheme(
                    colorScheme = if (lightTheme) {
                        lightColorScheme(
                            primary = palette.accent, background = palette.background, surface = palette.panel,
                            onPrimary = palette.onAccent, onBackground = palette.onSurface,
                            onSurface = palette.onSurface, onSurfaceVariant = palette.muted
                        )
                    } else {
                        darkColorScheme(
                            primary = palette.accent, background = palette.background, surface = palette.panel,
                            onPrimary = palette.onAccent, onBackground = palette.onSurface,
                            onSurface = palette.onSurface, onSurfaceVariant = palette.muted
                        )
                    }
                ) {
                    XferGoApp(this, lightTheme) {
                        lightTheme = !lightTheme
                        preferences.edit().putBoolean("light_theme", lightTheme).apply()
                    }
                }
            }
        }
    }
}

@Composable
private fun XferGoApp(context: Context, isLightTheme: Boolean, onToggleTheme: () -> Unit) {
    var screen by remember { mutableStateOf("home") }
    var pickedFiles by remember { mutableStateOf<List<PickedFile>>(emptyList()) }
    when (screen) {
        "send" -> SendScreen(pickedFiles, { screen = "home" }, { pickedFiles = it }, context)
        "receive" -> ReceiveScreen { screen = "home" }
        "history" -> HistoryScreen(context, { screen = "home" })
        "received" -> ReceivedFilesScreen(context, { screen = "home" })
        "remote" -> RemoteTransferScreen(context) { screen = "home" }
        else -> HomeScreen({ screen = "send" }, { screen = "receive" }, { screen = "history" }, { screen = "received" }, { screen = "remote" }, isLightTheme, onToggleTheme)
    }
}

@Composable
private fun HomeScreen(onSend: () -> Unit, onReceive: () -> Unit, onHistory: () -> Unit, onReceived: () -> Unit, onRemote: () -> Unit, isLightTheme: Boolean, onToggleTheme: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Navy) {
        Column(Modifier.fillMaxSize().padding(22.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("XferGo", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                    Text("Fast. Simple. Offline-first.", color = Muted)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("● READY", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    TextButton(onClick = onToggleTheme) {
                        Text(if (isLightTheme) "Switch to dark" else "Switch to light", color = Cyan, fontSize = 11.sp)
                    }
                }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text("Share files your way", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Choose files and transfer between nearby devices.", color = Muted)
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onSend, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Cyan)) {
                            Icon(Icons.Default.CallMade, null); Text("  Send", color = MaterialTheme.colorScheme.onPrimary)
                        }
                        Button(onClick = onReceive, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF23415D), contentColor = Color.White)) {
                            Icon(Icons.Default.CallReceived, null); Text("  Receive")
                        }
                    }
                }
            }
            Card(onClick = onRemote, colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(18.dp)) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CallMade, null, tint = Cyan)
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Text("Internet transfer", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("Share files remotely using a secure peer connection", color = Muted, fontSize = 12.sp)
                    }
                    Text("Open", color = Cyan, fontSize = 12.sp)
                }
            }
            Text("QUICK ACCESS", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Card(onClick = onReceived, colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.FolderOpen, null, tint = Cyan); Text("  Received files", color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.weight(1f)); Text("Browse", color = Cyan, fontSize = 12.sp)
                }
            }
            Card(onClick = onHistory, colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.History, null, tint = Cyan); Text("  Transfer history", color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.weight(1f)); Text("View", color = Cyan, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text("Local transfer: same Wi-Fi or hotspot", color = Color(0xFF8198AF), fontSize = 12.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

@Composable
private fun RemoteTransferScreen(context: Context, onBack: () -> Unit) {
    val signaling = remember(context) { FirebaseRemoteSignaling.createIfConfigured(context) }
    var bridge by remember { mutableStateOf<RemoteTransferFileBridge?>(null) }
    var role by remember { mutableStateOf("choose") }
    var status by remember { mutableStateOf("Choose whether this phone will send or receive files over the internet.") }
    var pairingQr by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var pendingFiles by remember { mutableStateOf<List<RemoteTransferManifest.FileEntry>>(emptyList()) }
    var receivingActive by remember { mutableStateOf(false) }
    var selectedFiles by remember { mutableStateOf<List<PickedFile>>(emptyList()) }
    var connected by remember { mutableStateOf(false) }
    var identityReady by remember { mutableStateOf(false) }
    var savedTransfers by remember { mutableStateOf<List<RemoteSavedTransferSummary>>(emptyList()) }
    var progress by remember { mutableFloatStateOf(0f) }
    var totalBytes by remember { mutableLongStateOf(0L) }
    var currentBytes by remember { mutableLongStateOf(0L) }

    fun createBridge(): RemoteTransferFileBridge? {
        val configured = signaling ?: run {
            status = "Firebase setup required. Add your Firebase app configuration before using Internet transfer. Offline LAN transfer is unaffected."
            return null
        }
        return RemoteTransferFileBridge(context, configured, object : RemoteTransferFileBridge.Callbacks {
            override fun onPairingReady(payload: String) { MainHandler.post { pairingQr = runCatching { PairingQr.createBitmap(payload) }.getOrNull(); status = "Secure pairing QR is ready. Scan it from the receiving phone." } }
            override fun onConnectionChanged(isConnected: Boolean) { MainHandler.post { connected = isConnected; if (!isConnected) identityReady = false; status = if (isConnected) "Secure internet connection established." else "Connecting to the other phone…" } }
            override fun onIdentityAuthenticated() { MainHandler.post { identityReady = true; status = "Both phones verified their stable device identities." } }
            override fun onSavedTransfersChanged(transfers: List<RemoteSavedTransferSummary>) { MainHandler.post { savedTransfers = transfers } }
            override fun onIncomingRequest(files: List<RemoteTransferManifest.FileEntry>) { MainHandler.post { pendingFiles = files; receivingActive = false; totalBytes = files.sumOf { it.size }; status = "A phone wants to send ${files.size} file(s). Review and approve before receiving." } }
            override fun onProgress(sentOrReceived: Long, total: Long) { MainHandler.post { currentBytes = sentOrReceived; if (total > 0L) progress = (sentOrReceived.toDouble() / total).toFloat().coerceIn(0f, 1f) } }
            override fun onCompleted(receivedFiles: List<File>) { MainHandler.post { pendingFiles = emptyList(); receivingActive = false; progress = 1f; savedTransfers = bridge?.pendingSenderTransfers().orEmpty(); status = if (receivedFiles.isEmpty()) "Files sent successfully." else "Received ${receivedFiles.size} file(s) in XferGo." } }
            override fun onError(message: String) { MainHandler.post { if (role == "join") receivingActive = false; status = message; savedTransfers = bridge?.pendingSenderTransfers().orEmpty() } }
        })
    }

    DisposableEffect(bridge) { onDispose { bridge?.close() } }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) scanning = true else status = "Camera permission is required to scan a remote pairing QR." }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> selectedFiles = uris.mapNotNull { readPickedFile(context, it) }; status = if (selectedFiles.isEmpty()) "No files selected." else "${selectedFiles.size} file(s) selected." }

    ScreenFrame("Internet transfer", onBack) {
        if (signaling == null) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Firebase setup required", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                    Text("Internet transfer uses Firebase only for short-lived pairing signals. File contents travel directly between phones using WebRTC. Add the Firebase Android configuration file for package com.xfergo.app in app/src/main/assets/google-services.json, enable Anonymous Authentication and Realtime Database, and apply the included firebase/database.rules.json rules.", color = Muted)
                    Text("Until configured, Send/Receive over the same Wi-Fi or hotspot continues to work normally.", color = Cyan, fontSize = 12.sp)
                }
            }
        } else if (role == "choose") {
            Text("Send files remotely or join a sender from another network.", color = Muted)
            Button(onClick = { val created = createBridge(); if (created != null) { bridge = created; savedTransfers = created.pendingSenderTransfers(); identityReady = false; role = "host"; runCatching { created.startHost() }.onFailure { status = it.message ?: "Could not start remote session" } } }, modifier = Modifier.fillMaxWidth()) { Text("Create sender session") }
            OutlinedButton(onClick = { role = "join"; status = "Scan the sender temporary Internet pairing QR."; if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true else cameraPermission.launch(Manifest.permission.CAMERA) }, modifier = Modifier.fillMaxWidth()) { Text("Join and receive files") }
        } else if (role == "host") {
            Text("SENDER", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            if (pairingQr != null) { ComposeImage(bitmap = pairingQr!!.asImageBitmap(), contentDescription = "Remote pairing QR", modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)); Text("This QR is temporary and contains a one-time pairing secret. Share it only with the intended receiver.", color = Muted, fontSize = 12.sp) } else Text("Preparing secure pairing session…", color = Muted)
            if (savedTransfers.isNotEmpty()) {
                Text("SAVED TRANSFERS", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Text("Resume requires a fresh QR pairing and approval on the receiving phone.", color = Muted, fontSize = 12.sp)
                savedTransfers.forEach { saved ->
                    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(saved.fileNames.joinToString(), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                            Text("${formatSize(saved.totalBytes)} • ${saved.fileNames.size} file(s)", color = Muted, fontSize = 12.sp)
                            Button(
                                onClick = {
                                    runCatching { bridge?.resumeSavedTransfer(saved.transferId) ?: error("Remote session is unavailable") }
                                        .onSuccess { status = "Resume request sent. Waiting for receiver approval…" }
                                        .onFailure { status = it.message ?: "Could not resume saved transfer" }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                enabled = connected && identityReady && bridge?.canResumeSavedTransfer(saved.transferId) == true
                            ) { Text("Resume transfer") }
                            OutlinedButton(
                                onClick = {
                                    runCatching { bridge?.cancelSavedTransfer(saved.transferId) ?: false }
                                        .onSuccess { cancelled ->
                                            savedTransfers = bridge?.pendingSenderTransfers().orEmpty()
                                            status = if (cancelled) "Saved transfer cancelled." else "Saved transfer was not found."
                                        }
                                        .onFailure { status = it.message ?: "Could not cancel saved transfer" }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Cancel saved transfer") }
                        }
                    }
                }
            }
            Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth(), enabled = connected && identityReady) { Text("Choose files") }
            if (selectedFiles.isNotEmpty()) {
                Text("${selectedFiles.size} file(s) selected", color = MaterialTheme.colorScheme.onSurface)
                Button(onClick = {
                    val sources = selectedFiles.map { file -> RemoteTransferFileSource(file.name, file.size) { context.contentResolver.openInputStream(file.uri) ?: error("Cannot open ${file.name}") } }
                    runCatching { bridge?.sendFiles(sources) ?: error("Remote session is unavailable") }
                        .onSuccess { status = "Preparing files and waiting for receiver approval…" }
                        .onFailure { status = it.message ?: "Could not start sending" }
                }, modifier = Modifier.fillMaxWidth(), enabled = connected && identityReady) { Text("Send selected files") }
            }
        } else if (role == "join") {
            Text("RECEIVER", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            if (scanning) {
                QrScannerView(modifier = Modifier.fillMaxWidth().height(300.dp), onResult = { raw -> scanning = false; runCatching { val created = createBridge() ?: error("Firebase setup is unavailable"); bridge = created; created.join(raw); identityReady = false }.onSuccess { status = "Pairing request sent. Waiting for sender and connection…" }.onFailure { status = it.message ?: "Invalid remote pairing QR" } }, onError = { error -> scanning = false; status = error })
                OutlinedButton(onClick = { scanning = false }, modifier = Modifier.fillMaxWidth()) { Text("Close scanner") }
            } else if (pendingFiles.isNotEmpty()) {
                Text("Incoming files", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
                pendingFiles.forEach { file -> Text("${file.name} • ${formatSize(file.size)}", color = Muted, fontSize = 12.sp) }
                Text("Total: ${formatSize(totalBytes)}", color = Cyan)
                Button(onClick = { runCatching { bridge?.approveIncoming() ?: false } .onSuccess { approved -> if (approved) { receivingActive = true; pendingFiles = emptyList(); status = "Approved. Receiving files…" } else status = "Could not approve transfer." }.onFailure { status = it.message ?: "Could not prepare storage" } }, modifier = Modifier.fillMaxWidth()) { Text("Approve and receive") }
                OutlinedButton(onClick = { bridge?.declineIncoming(); pendingFiles = emptyList() }, modifier = Modifier.fillMaxWidth()) { Text("Decline") }
            } else {
                Text("Scan the sender pairing QR to connect.", color = Muted)
                Button(onClick = { if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) scanning = true else cameraPermission.launch(Manifest.permission.CAMERA) }, modifier = Modifier.fillMaxWidth()) { Text("Scan pairing QR") }
            }
        }
        if (receivingActive) {
            OutlinedButton(
                onClick = {
                    bridge?.cancel()
                    receivingActive = false
                    status = "Receiving cancelled. The saved receiver checkpoint was discarded."
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Cancel receiving") }
        }
        if (connected) Text("● PEER CONNECTION OPEN", color = Muted, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        if (identityReady) Text("● STABLE DEVICE IDENTITY VERIFIED", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        if (progress > 0f) { LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Cyan); Text("${(progress * 100).toInt()}% • ${formatSize(currentBytes)}", color = Muted, fontSize = 12.sp) }
        Text(status, color = Muted)
        if (bridge != null) OutlinedButton(onClick = { bridge?.close(); bridge = null; role = "choose"; pairingQr = null; pendingFiles = emptyList(); receivingActive = false; connected = false; identityReady = false; savedTransfers = emptyList(); progress = 0f; status = "Remote session closed. Incomplete transfers are saved for resume." }, modifier = Modifier.fillMaxWidth()) { Text("End remote session") }
    }
}
@Composable
private fun SendScreen(files: List<PickedFile>, onBack: () -> Unit, onFilesPicked: (List<PickedFile>) -> Unit, context: Context) {
    var receiverIp by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var receiverFingerprint by remember { mutableStateOf("") }
    var pairingNonce by remember { mutableStateOf<String?>(null) }
    var scanningQr by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Select files, then enter the receiver's IP and PIN.") }
    var sending by remember { mutableStateOf(false) }
    var transferPaused by remember { mutableStateOf(false) }
    var retryAvailable by remember { mutableStateOf(false) }
    var sendTask by remember { mutableStateOf<LocalTransferEngine.TransferTask?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressText by remember { mutableStateOf("") }
    var speedText by remember { mutableStateOf("") }
    var etaText by remember { mutableStateOf("") }
    var groupTargets by remember { mutableStateOf<List<ReceiverTarget>>(emptyList()) }
    var nearbyPeers by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var discoveryStatus by remember { mutableStateOf("Nearby search is off.") }
    var discovering by remember { mutableStateOf(false) }
    var pendingSessions by remember { mutableStateOf<List<SenderResumeSession>>(emptyList()) }
    fun refreshPendingSessions() {
        pendingSessions = runCatching {
            SenderResumeStore(File(context.noBackupFilesDir, "xfergo-sender-resume")).list()
        }.getOrDefault(emptyList())
    }
    LaunchedEffect(Unit) { refreshPendingSessions() }
    val peerDiscovery = remember { NsdPeerDiscovery(context) }
    DisposableEffect(peerDiscovery) { onDispose { peerDiscovery.close() } }

    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanningQr = true else status = "Camera permission is required to scan a pairing QR."
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val selected = uris.mapNotNull { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            readPickedFile(context, uri)
        }
        onFilesPicked((files + selected).distinctBy { it.uri })
    }

    ScreenFrame("Send files", onBack) {
        Text("PAIR WITH QR", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        OutlinedButton(
            onClick = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    scanningQr = true
                } else cameraPermission.launch(Manifest.permission.CAMERA)
            },
            modifier = Modifier.fillMaxWidth(), enabled = !sending
        ) { Text(if (scanningQr) "Scanning…" else "Scan receiver QR code") }
        if (scanningQr) {
            QrScannerView(
                modifier = Modifier.fillMaxWidth().height(300.dp),
                onResult = { raw ->
                    scanningQr = false
                    runCatching { PairingQr.parsePayload(raw) }
                        .onSuccess { session ->
                            receiverIp = session.host
                            pin = session.pin
                            receiverFingerprint = session.fingerprint
                            pairingNonce = session.nonce
                            status = "QR verified. Review the receiver details, then send."
                        }
                        .onFailure { error -> status = "Invalid pairing QR: ${error.message ?: "unknown error"}" }
                },
                onError = { error -> scanningQr = false; status = error }
            )
            OutlinedButton(onClick = { scanningQr = false }, modifier = Modifier.fillMaxWidth()) { Text("Close scanner") }
        }
        Text("SELECT FILES", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text("Photos, videos, music, documents, APKs and other files are supported.", color = Muted)
        Button(onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Cyan)) {
            Icon(Icons.Default.FolderOpen, null); Text("  Choose files", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Selected files", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f)); Text(files.size.toString(), color = Cyan, fontWeight = FontWeight.Bold)
        }
        if (files.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) { Text("No files selected yet.", color = Muted, modifier = Modifier.fillMaxWidth().padding(16.dp)) }
        } else {
            LazyColumn(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(files, key = { it.uri.toString() }) { file ->
                    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(fileIcon(file.name), null, tint = Cyan); Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
                                Text(formatSize(file.size), color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            OutlinedButton(onClick = { onFilesPicked(emptyList()) }, modifier = Modifier.fillMaxWidth(), enabled = !sending) { Text("Clear selection") }
        }
        OutlinedButton(
            onClick = {
                if (discovering) {
                    peerDiscovery.stopDiscovery()
                    discovering = false
                    discoveryStatus = "Nearby search stopped."
                } else {
                    nearbyPeers = emptyList()
                    discovering = true
                    peerDiscovery.discover(
                        onPeer = { name, host -> MainHandler.post {
                            val updated = (nearbyPeers + (name to host)).distinctBy { it.second }
                            nearbyPeers = updated
                            discoveryStatus = "Found ${updated.size} nearby device(s)."
                        } },
                        onStatus = { message -> MainHandler.post {
                            discoveryStatus = message
                            if (message.startsWith("Nearby search failed") || message.startsWith("Nearby search could not")) discovering = false
                        } }
                    )
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (discovering) "Stop nearby search" else "Find nearby devices") }
        Text(discoveryStatus, color = Muted, fontSize = 12.sp)
        nearbyPeers.forEach { peer ->
            Card(onClick = {
                receiverIp = peer.second
                peerDiscovery.stopDiscovery()
                discovering = false
                discoveryStatus = "Selected ${peer.first}. Enter the receiver PIN."
            }, colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(peer.first, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text(peer.second, color = Muted, fontSize = 12.sp)
                    }
                    Text("Select", color = Cyan)
                }
            }
        }
        OutlinedTextField(
            value = receiverIp, onValueChange = { receiverIp = it.trim(); pairingNonce = null }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Receiver IP address") }, placeholder = { Text("Example: 192.168.1.10") },
            singleLine = true, enabled = !sending, colors = transferFieldColors()
        )
        OutlinedTextField(
            value = receiverFingerprint, onValueChange = { receiverFingerprint = it.filter { ch -> ch in "0123456789abcdefABCDEF:" }.uppercase(); pairingNonce = null }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Receiver SHA-256 fingerprint") }, placeholder = { Text("Copy from Receive screen") },
            enabled = !sending, colors = transferFieldColors()
        )
        OutlinedTextField(
            value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(6); pairingNonce = null }, modifier = Modifier.fillMaxWidth(),
            label = { Text("6-digit pairing PIN") }, singleLine = true, enabled = !sending,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), colors = transferFieldColors()
        )
        if (pendingSessions.isNotEmpty()) {
            Text("INTERRUPTED TRANSFERS", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            pendingSessions.forEach { session ->
                Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Saved transfer to ${session.host}", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("${session.sources.size} file(s) • ${formatSize(session.sources.sumOf { it.size })}", color = Muted, fontSize = 12.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    if (pin.length != 6) {
                                        status = "Enter the receiver's 6-digit PIN to resume."
                                    } else {
                                        sending = true; transferPaused = false; retryAvailable = false
                                        progress = 0f; progressText = ""; speedText = ""; etaText = ""
                                        status = "Reconnecting to ${session.host}…"
                                        sendTask = LocalTransferEngine.resumeTransfer(
                                            context, session.transferId, pin,
                                            onProgress = { sent, total, speedBytesPerSecond, etaSeconds -> MainHandler.post {
                                                progress = if (total > 0L) (sent.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
                                                progressText = "${formatSize(sent)} / ${formatSize(total)}"
                                                speedText = formatSpeed(speedBytesPerSecond)
                                                etaText = if (etaSeconds > 0L) "About ${formatDuration(etaSeconds)} remaining" else if (sent >= total) "Finishing…" else "Calculating remaining time…"
                                            } },
                                            onComplete = { MainHandler.post {
                                                session.sources.forEach { TransferHistoryStore.add(context, "Sent", it.name, it.size, "Completed") }
                                                sending = false; transferPaused = false; retryAvailable = false; sendTask = null; progress = 1f
                                                status = "Interrupted transfer resumed and completed."
                                                refreshPendingSessions()
                                            } },
                                            onError = { error -> MainHandler.post {
                                                sending = false; transferPaused = false; retryAvailable = false; sendTask = null
                                                status = "Resume failed: $error"
                                                refreshPendingSessions()
                                            } },
                                            hostOverride = receiverIp.takeIf { it.isNotBlank() }
                                        )
                                    }
                                },
                                enabled = !sending,
                                colors = ButtonDefaults.buttonColors(containerColor = Cyan)
                            ) { Text("Resume", color = MaterialTheme.colorScheme.onPrimary) }
                            TextButton(
                                onClick = {
                                    LocalTransferEngine.discardResumeSession(context, session.transferId)
                                    refreshPendingSessions()
                                    status = "Saved transfer removed."
                                },
                                enabled = !sending
                            ) { Text("Cancel", color = Color(0xFFFF9B9B)) }
                        }
                    }
                }
            }
        }
        OutlinedButton(
            onClick = {
                if (groupTargets.size >= 10) {
                    status = "A send group can contain up to 10 receivers."
                } else {
                    val target = ReceiverTarget(receiverIp, pin, receiverFingerprint, pairingNonce)
                    groupTargets = (groupTargets + target).distinctBy { it.host + "|" + it.fingerprint }
                    receiverIp = ""; pin = ""; receiverFingerprint = ""; pairingNonce = null
                    status = "Added receiver to the send group."
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = !sending && receiverIp.isNotBlank() && pin.length == 6 && receiverFingerprint.length == 95
        ) { Text("Add receiver to group") }
        if (groupTargets.isNotEmpty()) {
            Text("SEND GROUP • ${groupTargets.size} RECEIVER(S)", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            groupTargets.forEachIndexed { index, target ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Receiver ${index + 1}", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text(target.host, color = Muted, fontSize = 12.sp)
                    }
                    TextButton(onClick = { groupTargets = groupTargets.filterIndexed { i, _ -> i != index } }, enabled = !sending) {
                        Text("Remove", color = Color(0xFFFF9B9B))
                    }
                }
            }
            Text("Files are sent to group receivers one after another, not simultaneously.", color = Muted, fontSize = 11.sp)
        }
        Button(
            onClick = {
                val targets = if (groupTargets.isNotEmpty()) groupTargets else listOf(ReceiverTarget(receiverIp, pin, receiverFingerprint, pairingNonce))
                sending = true; transferPaused = false; retryAvailable = false; progress = 0f; progressText = ""; speedText = ""; etaText = ""
                fun sendToTarget(index: Int) {
                    val target = targets[index]
                    status = "Sending to receiver ${index + 1} of ${targets.size}…"
                    sendTask = LocalTransferEngine.sendFiles(
                        context, target.host, target.pin, target.fingerprint, files.map { it.uri },
                        onProgress = { sent, total, speedBytesPerSecond, etaSeconds -> MainHandler.post {
                            progress = if (total > 0L) (sent.toDouble() / total).toFloat().coerceIn(0f, 1f) else 0f
                            progressText = "Receiver ${index + 1}/${targets.size}: ${formatSize(sent)} / ${formatSize(total)}"
                            speedText = formatSpeed(speedBytesPerSecond)
                            etaText = if (etaSeconds > 0L) "About ${formatDuration(etaSeconds)} remaining" else if (sent >= total) "Finishing…" else "Calculating remaining time…"
                        } },
                        onComplete = { MainHandler.post {
                            files.forEach { TransferHistoryStore.add(context, "Sent", it.name, it.size, "Completed") }
                            if (index + 1 < targets.size) {
                                progress = 0f
                                sendToTarget(index + 1)
                            } else {
                                sending = false; transferPaused = false; retryAvailable = false; sendTask = null; progress = 1f
                                status = "Files sent successfully to all ${targets.size} receiver(s)."
                            }
                        } },
                        onError = { error -> MainHandler.post {
                            files.forEach { TransferHistoryStore.add(context, "Sent", it.name, it.size, if (error == "Transfer cancelled") "Cancelled" else "Failed") }
                            sending = false; transferPaused = false; retryAvailable = true; sendTask = null
                            refreshPendingSessions()
                            status = "Receiver ${index + 1}/${targets.size}: " + if (error == "Transfer cancelled") error else "Transfer failed: $error"
                        } },
                        pairingNonce = target.nonce
                    )
                }
                sendToTarget(0)
            },
            modifier = Modifier.fillMaxWidth(), enabled = files.isNotEmpty() && (groupTargets.isNotEmpty() || (receiverIp.isNotBlank() && pin.length == 6 && receiverFingerprint.length == 95)) && !sending,
            colors = ButtonDefaults.buttonColors(containerColor = Cyan)
        ) { Text(if (sending) "Sending…" else if (retryAvailable) "Retry transfer" else if (groupTargets.isNotEmpty()) "Send to group" else "Connect & Send", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold) }
        if (sending) {
            OutlinedButton(
                onClick = {
                    if (transferPaused) {
                        sendTask?.resume()
                        transferPaused = false
                        status = "Transfer resumed."
                    } else {
                        sendTask?.pause()
                        transferPaused = true
                        status = "Transfer paused. Resume when ready."
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text(if (transferPaused) "Resume transfer" else "Pause transfer") }
            OutlinedButton(onClick = { sendTask?.cancel(); status = "Cancelling transfer…" }, modifier = Modifier.fillMaxWidth()) { Text("Cancel transfer") }
        }
        if (sending || progress > 0f) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = Cyan)
            Text(progressText, color = Muted, fontSize = 12.sp)
            if (speedText.isNotBlank()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("TRANSFER SPEED", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(speedText, color = Cyan, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("TIME LEFT", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        Text(etaText, color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                    }
                }
            }
        }
        Text(status, color = if (status.startsWith("Transfer failed")) Color(0xFFFF9B9B) else Muted)
        Text("Both devices must use the same Wi-Fi/hotspot. Enter the IP and PIN shown on the receiving phone.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun ReceiveScreen(onBack: () -> Unit) {
    val pin = remember { (100000 + SecureRandom().nextInt(900000)).toString() }
    val ip = remember { findLocalIpv4() }
    var status by remember { mutableStateOf("Starting receiver…") }
    val pendingRequests = remember { mutableStateListOf<PendingReceiveRequest>() }
    val approvalActions = remember { mutableStateMapOf<String, (Boolean) -> Unit>() }
    val receiveProgresses = remember { mutableStateMapOf<String, ReceiveProgressState>() }
    var received by remember { mutableStateOf<List<File>>(emptyList()) }
    var receiverTask by remember { mutableStateOf<LocalTransferEngine.ReceiverTask?>(null) }
    var serverError by remember { mutableStateOf<String?>(null) }
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val certificateFingerprint = remember { runCatching { TlsIdentity.fingerprint(TlsIdentity.ensureIdentity(appContext)) }.getOrNull() }
    var qrRefresh by remember { mutableIntStateOf(0) }
    val pairingSession = remember(ip, pin, certificateFingerprint, qrRefresh) {
        PairingQr.Session(
            host = ip ?: "", port = LocalTransferEngine.DEFAULT_PORT,
            pin = pin, fingerprint = certificateFingerprint ?: ""
        )
    }
    val pairingQr = remember(pairingSession) {
        runCatching { PairingQr.createBitmap(PairingQr.payload(pairingSession)) }.getOrNull()
    }

    DisposableEffect(pin, pairingSession.nonce) {
        val nearbyDiscovery = NsdPeerDiscovery(appContext)
        try {
            receiverTask = LocalTransferEngine.startReceiver(
                context = appContext,
                pin = pin,
                onRequest = { sessionId, files, respond -> MainHandler.post {
                    approvalActions[sessionId] = respond
                    pendingRequests.add(PendingReceiveRequest(sessionId, files))
                    status = "Incoming transfer request. Review the files."
                } },
                onReceiveProgress = { sessionId, fileName, fileBytes, fileTotal, allBytes, allTotal, speedBytesPerSecond, etaSeconds -> MainHandler.post {
                    receiveProgresses[sessionId] = ReceiveProgressState(
                        fileName = fileName,
                        fileProgress = if (fileTotal > 0L) (fileBytes.toDouble() / fileTotal.toDouble()).toFloat().coerceIn(0f, 1f) else 0f,
                        overallProgress = if (allTotal > 0L) (allBytes.toDouble() / allTotal.toDouble()).toFloat().coerceIn(0f, 1f) else 0f,
                        progressText = "${formatSize(fileBytes)} / ${formatSize(fileTotal)} • Total ${formatSize(allBytes)} / ${formatSize(allTotal)}",
                        speedText = formatSpeed(speedBytesPerSecond),
                        etaText = if (etaSeconds > 0L) "About ${formatDuration(etaSeconds)} remaining" else if (allBytes >= allTotal) "Finishing…" else "Calculating remaining time…"
                    )
                } },
                onComplete = { sessionId, saved -> MainHandler.post {
                    receiveProgresses.remove(sessionId)
                    saved.forEach { TransferHistoryStore.add(appContext, "Received", it.name, it.length(), "Completed") }
                    received = received + saved
                    status = "Received ${saved.size} file(s) successfully."
                    approvalActions.remove(sessionId)
                    pendingRequests.removeAll { it.sessionId == sessionId }
                } },
                onError = { sessionId, message -> MainHandler.post {
                    if (sessionId != null) {
                        receiveProgresses.remove(sessionId)
                        approvalActions.remove(sessionId)
                        pendingRequests.removeAll { it.sessionId == sessionId }
                    }
                    if (message.startsWith("LISTENER_STOPPED:")) {
                        serverError = message.removePrefix("LISTENER_STOPPED:").trim()
                        status = "Receiver stopped: $serverError"
                    } else {
                        status = message
                    }
                } },
                expectedQrNonce = pairingSession.nonce,
                expectedQrExpiryEpochSeconds = pairingSession.expiresAtEpochSeconds
            )
            nearbyDiscovery.advertise(LocalTransferEngine.DEFAULT_PORT) { message -> MainHandler.post { status = message } }
            status = "Waiting for a sender…"
        } catch (e: Exception) {
            serverError = e.message ?: "Could not start receiver"
            status = "Could not start receiver."
        }
        onDispose { nearbyDiscovery.close(); runCatching { receiverTask?.stop() }; receiverTask = null }
    }

    if (pendingRequests.isNotEmpty()) {
        val request = pendingRequests.first()
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Incoming files") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("A nearby device wants to send these files:")
                    request.files.forEach { file ->
                        Text("• ${file.name} — ${formatSize(file.size)}", fontSize = 13.sp)
                    }
                    Text("Accept only if you trust the sender.", color = Color(0xFFB85C5C))
                    if (pendingRequests.size > 1) Text("${pendingRequests.size} requests waiting", color = Cyan, fontSize = 12.sp)
                }
            },
            confirmButton = { TextButton(onClick = {
                approvalActions.remove(request.sessionId)?.invoke(true)
                pendingRequests.removeAll { it.sessionId == request.sessionId }
                status = "Receiving files…"
            }) { Text("Accept") } },
            dismissButton = { TextButton(onClick = {
                approvalActions.remove(request.sessionId)?.invoke(false)
                pendingRequests.removeAll { it.sessionId == request.sessionId }
                status = "Transfer declined."
            }) { Text("Decline") } }
        )
    }

    ScreenFrame("Receive files", onBack) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.CallReceived, null, tint = Cyan)
                if (receiveProgresses.isNotEmpty()) {
                    Text("ACTIVE TRANSFERS", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                    receiveProgresses.toMap().forEach { (sessionId, progress) ->
                        Card(colors = CardDefaults.cardColors(containerColor = Navy.copy(alpha = 0.55f))) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(progress.fileName, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                LinearProgressIndicator(progress = { progress.fileProgress }, modifier = Modifier.fillMaxWidth(), color = Cyan)
                                Text("Current file: ${progress.progressText}", color = Muted, fontSize = 11.sp)
                                Text("OVERALL TRANSFER", color = Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                LinearProgressIndicator(progress = { progress.overallProgress }, modifier = Modifier.fillMaxWidth(), color = Cyan)
                                Text("${(progress.overallProgress * 100).toInt()}% received", color = MaterialTheme.colorScheme.onSurface, fontSize = 12.sp)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column {
                                        Text("RECEIVE SPEED", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        Text(progress.speedText, color = Cyan, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("TIME LEFT", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        Text(progress.etaText, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp)
                                    }
                                }
                                OutlinedButton(onClick = {
                                    receiverTask?.cancelSession(sessionId)
                                    receiveProgresses.remove(sessionId)
                                    approvalActions.remove(sessionId)?.invoke(false)
                                    pendingRequests.removeAll { it.sessionId == sessionId }
                                    status = "Transfer cancelled. Other transfers continue."
                                }, modifier = Modifier.fillMaxWidth()) { Text("Cancel this transfer") }
                            }
                        }
                    }
                }
                Text("Ready to receive", color = MaterialTheme.colorScheme.onSurface, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Connect both phones to the same Wi-Fi network or turn on one phone's hotspot.", color = Muted)
                Text("YOUR IP ADDRESS", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(ip ?: "IP not detected — check Wi-Fi/hotspot", color = MaterialTheme.colorScheme.onSurface, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                Text("PORT  ${LocalTransferEngine.DEFAULT_PORT}", color = Muted, fontSize = 12.sp)
                Text("TLS SHA-256 FINGERPRINT", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(certificateFingerprint ?: "Could not create secure device identity", color = MaterialTheme.colorScheme.onSurface, fontSize = 10.sp)
                Text("Copy this fingerprint to the sender device before connecting.", color = Muted, fontSize = 11.sp)
                Text("PAIRING PIN", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                Text(pin, color = MaterialTheme.colorScheme.onSurface, fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
                Text("SCAN TO PAIR", color = Cyan, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                if (pairingQr != null) {
                    ComposeImage(bitmap = pairingQr.asImageBitmap(), contentDescription = "XferGo pairing QR code", modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp))
                    Text("QR contains your IP, port, PIN and TLS fingerprint. It expires after 5 minutes; share only with a trusted nearby device.", color = Muted, fontSize = 11.sp)
                    OutlinedButton(onClick = { qrRefresh++ }, modifier = Modifier.fillMaxWidth()) { Text("Refresh pairing QR") }
                } else {
                    Text("QR unavailable. Check the Wi-Fi connection and TLS identity.", color = Color(0xFFFF9B9B), fontSize = 12.sp)
                }
                Text(status, color = if (serverError != null) Color(0xFFFF9B9B) else Muted)
            }
        }
        if (received.isNotEmpty()) {
            Text("RECEIVED FILES", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            received.forEach { file -> Text("✓ ${file.name}", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp) }
            Text("Saved in XferGo's app storage under Received.", color = Muted, fontSize = 12.sp)
        }
        Text("Keep this screen open while receiving. Nearby discovery works on the same Wi-Fi/hotspot; manual IP entry remains available. Up to two senders can transfer concurrently. TLS encrypts the connection; the sender must verify this screen’s fingerprint.", color = Muted, fontSize = 12.sp)
    }
}

// Transfer history UI.
@Composable
private fun HistoryScreen(context: Context, onBack: () -> Unit) {
    var records by remember { mutableStateOf(TransferHistoryStore.read(context)) }
    ScreenFrame("Transfer history", onBack) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Recent transfers", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { TransferHistoryStore.clear(context); records = emptyList() }, enabled = records.isNotEmpty()) {
                Text("Clear history", color = Cyan)
            }
        }
        if (records.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Text("No transfers yet. Completed, failed and cancelled transfers will appear here.",
                    color = Muted, modifier = Modifier.fillMaxWidth().padding(18.dp))
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(records, key = { it.id }) { item ->
                    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(item.fileName, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f), maxLines = 2)
                                Text(item.status, color = if (item.status == "Completed") Cyan else Muted, fontSize = 11.sp)
                            }
                            Text("${item.direction} • ${formatSize(item.size)}", color = Muted, fontSize = 12.sp)
                            Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.timestamp)),
                                color = Muted, fontSize = 11.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenFrame(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Navy) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = MaterialTheme.colorScheme.onSurface) }
                Text(title, color = MaterialTheme.colorScheme.onSurface, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
            content()
        }
    }
}

@Composable
private fun transferFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedBorderColor = Cyan, unfocusedBorderColor = Muted,
    focusedLabelColor = Cyan, unfocusedLabelColor = Muted,
    cursorColor = Cyan
)

private fun findLocalIpv4(): String? = runCatching {
    val addresses = Collections.list(NetworkInterface.getNetworkInterfaces())
        .flatMap { Collections.list(it.inetAddresses) }
        .filterIsInstance<Inet4Address>()
        .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
    addresses.firstOrNull { it.isSiteLocalAddress }?.hostAddress
}.getOrNull()

private fun readPickedFile(context: Context, uri: Uri): PickedFile? = runCatching {
    context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
        val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (!cursor.moveToFirst()) return@runCatching null
        val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
        val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else 0L
        PickedFile(uri, name ?: "Unnamed file", size)
    } ?: PickedFile(uri, uri.lastPathSegment ?: "Selected file", 0L)
}.getOrNull()

@Composable
private fun fileIcon(name: String) = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "jpg", "jpeg", "png", "webp", "gif" -> Icons.Default.Image
    "mp4", "mkv", "mov", "avi" -> Icons.Default.Movie
    "mp3", "wav", "m4a", "aac", "flac" -> Icons.Default.MusicNote
    "pdf", "doc", "docx", "txt", "ppt", "pptx", "xls", "xlsx" -> Icons.Default.Description
    else -> Icons.Default.InsertDriveFile
}

private fun formatSpeed(bytesPerSecond: Long): String {
    val mbPerSecond = bytesPerSecond / (1024.0 * 1024.0)
    return if (mbPerSecond >= 1.0) String.format(Locale.getDefault(), "%.2f MB/s", mbPerSecond)
    else String.format(Locale.getDefault(), "%.0f KB/s", bytesPerSecond / 1024.0)
}

private fun formatDuration(totalSeconds: Long): String {
    val seconds = totalSeconds.coerceAtLeast(0L)
    val hours = seconds / 3600L
    val minutes = (seconds % 3600L) / 60L
    val remainder = seconds % 60L
    return when {
        hours > 0L -> "${hours}h ${minutes}m"
        minutes > 0L -> "${minutes}m ${remainder}s"
        else -> "${remainder}s"
    }
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "Size unavailable"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.getDefault(), "%.1f MB", mb)
    return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
}
