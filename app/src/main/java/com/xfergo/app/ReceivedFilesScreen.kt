package com.xfergo.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.content.ContentValues
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ReceivedFilesScreen(context: Context, onBack: () -> Unit) {
    val directory = remember(context) { File(context.getExternalFilesDir(null), "Received").apply { mkdirs() } }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var pendingDelete by remember { mutableStateOf<File?>(null) }
    var exportSource by remember { mutableStateOf<File?>(null) }
    var savingFilePath by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun refresh() {
        files = directory.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: emptyList()
    }

    LaunchedEffect(directory) { refresh() }
    val receivedBytes = files.sumOf { it.length() }
    val availableBytes = remember(directory, files) {
        runCatching { StatFs(directory.absolutePath).availableBytes }.getOrDefault(0L)
    }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { destination: Uri? ->
        val source = exportSource
        if (destination != null && source != null) {
            runCatching {
                context.contentResolver.openOutputStream(destination)?.use { output ->
                    source.inputStream().buffered().use { input -> input.copyTo(output) }
                } ?: error("Could not open destination")
            }.onSuccess {
                Toast.makeText(context, "Export completed", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(context, "Export failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
        }
        exportSource = null
    }

    if (pendingDelete != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete received file?") },
            text = { Text("This permanently deletes ${pendingDelete?.name} from XferGo storage.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete?.let { file ->
                        if (file.delete()) Toast.makeText(context, "File deleted", Toast.LENGTH_SHORT).show()
                        else Toast.makeText(context, "Could not delete file", Toast.LENGTH_SHORT).show()
                    }
                    pendingDelete = null
                    refresh()
                }) { Text("Delete", color = Color(0xFFFF8D8D)) }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Cancel") } }
        )
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, "Back", tint = MaterialTheme.colorScheme.onSurface) }
                Text("Received files", color = MaterialTheme.colorScheme.onSurface, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { refresh() }) { Text("Refresh", color = MaterialTheme.colorScheme.primary) }
            }
            Text("${files.size} file(s) stored on this device", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(14.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("STORAGE INFO", color = MaterialTheme.colorScheme.primary, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    Text("XferGo received files: ${receivedFormatSize(receivedBytes)}", color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                    Text("Device space available: ${receivedFormatSize(availableBytes)}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            if (files.isEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                        Text("No received files yet", color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                        Text("Files you receive with XferGo will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.weight(1f)) {
                    items(files, key = { it.absolutePath }) { file ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface), shape = RoundedCornerShape(16.dp)) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(file.name, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                        Text("${receivedFormatSize(file.length())} • ${DateFormat.getDateTimeInstance().format(Date(file.lastModified()))}", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                    TextButton(onClick = { openReceivedFile(context, file) }) {
                                        Icon(Icons.Default.OpenInNew, null); Text(" Open")
                                    }
                                    TextButton(onClick = { shareReceivedFile(context, file) }) {
                                        Icon(Icons.Default.Share, null); Text(" Share")
                                    }
                                    TextButton(onClick = { exportSource = file; exportLauncher.launch(file.name) }) {
                                        Icon(Icons.Default.Download, null); Text(" Export")
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    TextButton(
                                        enabled = savingFilePath == null,
                                        onClick = {
                                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                                savingFilePath = file.absolutePath
                                                scope.launch {
                                                    val result = withContext(Dispatchers.IO) {
                                                        runCatching { saveReceivedFileToDownloads(context, file) }
                                                    }
                                                    withContext(Dispatchers.Main) {
                                                        if (result.isSuccess) {
                                                            Toast.makeText(context, "Saved to Downloads/XferGo", Toast.LENGTH_SHORT).show()
                                                        } else {
                                                            Toast.makeText(context, "Save failed: ${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                                                        }
                                                        savingFilePath = null
                                                        refresh()
                                                    }
                                                }
                                            } else {
                                                exportSource = file
                                                exportLauncher.launch(file.name)
                                            }
                                        }
                                    ) {
                                        Icon(Icons.Default.Download, null)
                                        Text(if (savingFilePath == file.absolutePath) " Saving…" else " Save to Downloads")
                                    }
                                    Spacer(Modifier.weight(1f))
                                    IconButton(onClick = { pendingDelete = file }) {
                                        Icon(Icons.Default.Delete, "Delete", tint = Color(0xFFFF8D8D))
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Text("Files remain in XferGo app storage until you export or delete them.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
        }
    }
}

private fun saveReceivedFileToDownloads(context: Context, file: File): Uri {
    require(file.isFile) { "Received file no longer exists" }
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
        put(MediaStore.MediaColumns.MIME_TYPE, receivedMimeType(file.name))
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/XferGo")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val destination = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: error("Could not create Downloads item")
    try {
        resolver.openOutputStream(destination, "w")?.use { output ->
            file.inputStream().buffered().use { input -> input.copyTo(output) }
        } ?: error("Could not open Downloads destination")
        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        require(resolver.update(destination, ready, null, null) > 0) { "Could not finalize Downloads item" }
        return destination
    } catch (error: Exception) {
        runCatching { resolver.delete(destination, null, null) }
        throw error
    }
}

private fun openReceivedFile(context: Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val mime = context.contentResolver.getType(uri) ?: receivedMimeType(file.name)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Open file"))
    }.onFailure { Toast.makeText(context, "No compatible app found: ${it.message}", Toast.LENGTH_LONG).show() }
}

private fun shareReceivedFile(context: Context, file: File) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).setType(receivedMimeType(file.name)).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Share file"))
    }.onFailure { Toast.makeText(context, "Could not share file: ${it.message}", Toast.LENGTH_LONG).show() }
}

private fun receivedMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "mp4" -> "video/mp4"
    "mkv" -> "video/x-matroska"
    "mp3" -> "audio/mpeg"
    "m4a" -> "audio/mp4"
    "pdf" -> "application/pdf"
    "txt" -> "text/plain"
    "apk" -> "application/vnd.android.package-archive"
    "zip" -> "application/zip"
    else -> "*/*"
}

private fun receivedFormatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.getDefault(), "%.2f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1024.0)
    else -> "${bytes} B"
}
