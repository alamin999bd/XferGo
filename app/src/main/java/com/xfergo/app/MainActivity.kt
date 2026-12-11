package com.xfergo.app

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

private val Navy = Color(0xFF071426)
private val Panel = Color(0xFF10243B)
private val Cyan = Color(0xFF35D6E8)
private val Muted = Color(0xFF9DB3C9)

private data class PickedFile(val uri: Uri, val name: String, val size: Long)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Cyan,
                    background = Navy,
                    surface = Panel,
                    onPrimary = Navy,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                XferGoApp(this)
            }
        }
    }
}

@Composable
private fun XferGoApp(context: Context) {
    var screen by remember { mutableStateOf("home") }
    var pickedFiles by remember { mutableStateOf<List<PickedFile>>(emptyList()) }

    when (screen) {
        "send" -> SendScreen(
            files = pickedFiles,
            onBack = { screen = "home" },
            onFilesPicked = { pickedFiles = it },
            context = context
        )
        "receive" -> ReceiveScreen(onBack = { screen = "home" })
        else -> HomeScreen(
            onSend = { screen = "send" },
            onReceive = { screen = "receive" }
        )
    }
}

@Composable
private fun HomeScreen(onSend: () -> Unit, onReceive: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Navy) {
        Column(
            Modifier.fillMaxSize().padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("XferGo", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("Fast. Simple. Offline-first.", color = Muted)
                }
                Text("● READY", color = Cyan, fontWeight = FontWeight.Bold, fontSize = 12.sp)
            }
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
                Column(Modifier.padding(20.dp)) {
                    Text("Share files your way", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("Choose files and prepare to transfer between nearby devices.", color = Muted)
                    Spacer(Modifier.height(18.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(
                            onClick = onSend,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Cyan)
                        ) {
                            Icon(Icons.Default.CallMade, contentDescription = null)
                            Text("  Send", color = Navy)
                        }
                        Button(
                            onClick = onReceive,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF23415D))
                        ) {
                            Icon(Icons.Default.CallReceived, contentDescription = null)
                            Text("  Receive")
                        }
                    }
                }
            }
            Text("QUICK ACCESS", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.History, contentDescription = null, tint = Cyan)
                    Text("  Transfer history", color = Color.White)
                    Spacer(Modifier.weight(1f))
                    Text("Coming soon", color = Muted, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.weight(1f))
            Text(
                "Offline transfer engine is under development",
                color = Color(0xFF8198AF),
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}

@Composable
private fun SendScreen(
    files: List<PickedFile>,
    onBack: () -> Unit,
    onFilesPicked: (List<PickedFile>) -> Unit,
    context: Context
) {
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val selected = uris.mapNotNull { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            readPickedFile(context, uri)
        }
        onFilesPicked((files + selected).distinctBy { it.uri })
    }

    ScreenFrame(title = "Send files", onBack = onBack) {
        Text("SELECT FILES", color = Cyan, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        Text(
            "Choose photos, videos, music, documents, APKs or any other file.",
            color = Muted
        )
        Button(
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Cyan)
        ) {
            Icon(Icons.Default.FolderOpen, contentDescription = null)
            Text("  Choose files", color = Navy, fontWeight = FontWeight.Bold)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Selected files", color = Color.White, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(files.size.toString(), color = Cyan, fontWeight = FontWeight.Bold)
        }
        if (files.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Text(
                    "No files selected yet.",
                    color = Muted,
                    modifier = Modifier.fillMaxWidth().padding(18.dp)
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(files, key = { it.uri.toString() }) { file ->
                    Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                        Row(
                            Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(fileIcon(file.name), contentDescription = null, tint = Cyan)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.name, color = Color.White, maxLines = 2)
                                Text(formatSize(file.size), color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
            OutlinedButton(
                onClick = { onFilesPicked(emptyList()) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Clear selection")
            }
            Card(colors = CardDefaults.cardColors(containerColor = Panel)) {
                Text(
                    "Files are selected on this device. Device connection and actual transfer are the next development step.",
                    color = Muted,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
    }
}

@Composable
private fun ReceiveScreen(onBack: () -> Unit) {
    ScreenFrame(title = "Receive files", onBack = onBack) {
        Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.CallReceived, contentDescription = null, tint = Cyan)
                Text("Get ready to receive", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(
                    "The receiver interface is prepared. Nearby discovery, QR pairing and secure file receiving are being implemented next.",
                    color = Muted
                )
                Text("No files can be received yet.", color = Cyan, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun ScreenFrame(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxSize(), color = Navy) {
        Column(
            Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text(title, color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
            content()
        }
    }
}

private fun readPickedFile(context: Context, uri: Uri): PickedFile? {
    return runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (!cursor.moveToFirst()) return@runCatching null
            val name = if (nameIndex >= 0) cursor.getString(nameIndex) else null
            val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else 0L
            PickedFile(uri, name ?: "Unnamed file", size)
        } ?: PickedFile(uri, uri.lastPathSegment ?: "Selected file", 0L)
    }.getOrNull()
}

@Composable
private fun fileIcon(name: String) = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "jpg", "jpeg", "png", "webp", "gif" -> Icons.Default.Image
    "mp4", "mkv", "mov", "avi" -> Icons.Default.Movie
    "mp3", "wav", "m4a", "aac", "flac" -> Icons.Default.MusicNote
    "pdf", "doc", "docx", "txt", "ppt", "pptx", "xls", "xlsx" -> Icons.Default.Description
    else -> Icons.Default.InsertDriveFile
}

private fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "Size unavailable"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024) return String.format(Locale.getDefault(), "%.1f MB", mb)
    return String.format(Locale.getDefault(), "%.2f GB", mb / 1024.0)
}
