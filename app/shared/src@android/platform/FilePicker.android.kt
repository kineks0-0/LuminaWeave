package io.github.kineks0_0.luminaweave.platform

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

@Composable
internal actual fun rememberFilePicker(kind: FileKind, onFile: (ByteArray?) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val callback by rememberUpdatedState(onFile)
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { resolver.openInputStream(uri)?.use { it.readSelection(kind) } }.getOrNull()
            }
            callback(bytes)
        }
    }
    return {
        launcher.launch(when (kind) {
            FileKind.Avatar -> arrayOf("image/*")
            FileKind.Character -> arrayOf("image/png", "application/json", "text/plain", "application/octet-stream")
            FileKind.ChatJson -> arrayOf("application/json", "application/octet-stream")
            FileKind.ChatText -> arrayOf("text/plain", "application/octet-stream")
            FileKind.Json -> arrayOf("application/json", "text/plain", "application/octet-stream")
            FileKind.Plugin -> arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
        })
    }
}

@Composable
internal actual fun rememberFileSaver(extension: String, onError: () -> Unit): (String, String) -> Unit {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(if (extension == "txt") "text/plain" else "application/json")) { uri ->
        val content = pending
        pending = ""
        if (uri != null) scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching { checkNotNull(resolver.openOutputStream(uri)).use { it.write(content.encodeToByteArray()) } }.isSuccess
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
internal actual fun rememberBackupSaver(write: (() -> java.io.OutputStream) -> Unit): () -> Unit {
    val resolver = LocalContext.current.contentResolver
    val callback by rememberUpdatedState(write)
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) callback { checkNotNull(resolver.openOutputStream(uri, "wt")) }
    }
    return { saver.launch("LuminaWeave.zip") }
}
