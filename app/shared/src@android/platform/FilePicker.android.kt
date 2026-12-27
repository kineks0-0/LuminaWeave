package io.github.kineks0_0.luminaweave.platform

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

@Composable
internal actual fun rememberNamedFilePicker(
    kind: FileKind, onReading: () -> Unit, includeName: Boolean, onFile: (ByteArray?, String?) -> Unit
): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val callback by rememberUpdatedState(onFile)
    val reading by rememberUpdatedState(onReading)
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            reading()
            val (bytes, name) = withContext(Dispatchers.IO) {
                val data = runCatching { resolver.openInputStream(uri)?.use { it.readSelection(kind) } }.getOrNull()
                val displayName = if (!includeName || data == null) null else runCatching {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                }.getOrNull()
                data to displayName
            }
            callback(bytes, name)
        }
    }
    return {
        launcher.launch(when (kind) {
            FileKind.Avatar -> arrayOf("image/*")
            FileKind.Character -> arrayOf("image/png", "application/json", "text/plain", "application/octet-stream")
            FileKind.ChatJson -> arrayOf("application/json", "application/octet-stream")
            FileKind.ChatJsonl -> arrayOf("application/jsonl", "application/x-ndjson", "application/json", "text/plain", "application/octet-stream")
            FileKind.ChatText -> arrayOf("text/plain", "application/octet-stream")
            FileKind.Json -> arrayOf("application/json", "text/plain", "application/octet-stream")
            FileKind.Plugin -> arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
        })
    }
}

@Composable
internal actual fun rememberFileWriter(extension: String, onError: () -> Unit): (String, () -> ByteArray) -> Unit {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<(() -> ByteArray)?>(null) }
    val type = when (extension) {
        "txt" -> "text/plain"
        "png" -> "image/png"
        else -> "application/json"
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(type)) { uri ->
        val content = pending ?: return@rememberLauncherForActivityResult
        pending = null
        if (uri != null) scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching { checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(content()) } }.isSuccess
            }
            if (!written) onError()
        }
    }
    return { name, content ->
        pending = content
        launcher.launch("$name.$extension")
    }
}

@Composable
internal actual fun rememberBackupPicker(read: (() -> java.io.InputStream) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val callback by rememberUpdatedState(read)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) callback { checkNotNull(resolver.openInputStream(uri)) }
    }
    return { picker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
}

@Composable
internal actual fun rememberBackupSaver(snapshot: Boolean, write: (() -> java.io.OutputStream) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val callback by rememberUpdatedState(write)
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) callback { checkNotNull(resolver.openOutputStream(uri, "wt")) }
    }
    return { saver.launch(backupName(snapshot)) }
}
