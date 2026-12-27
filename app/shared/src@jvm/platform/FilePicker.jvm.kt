package io.github.kineks0_0.luminaweave.platform

import androidx.compose.runtime.*
import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlinx.coroutines.*

@Composable
internal actual fun rememberNamedFilePicker(
    kind: FileKind, onReading: () -> Unit, includeName: Boolean, onFile: (ByteArray?, String?) -> Unit
): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        val (title, types) = when (kind) {
            FileKind.Avatar -> "选择头像" to setOf("png", "jpg", "jpeg", "webp")
            FileKind.Character -> "导入角色卡" to setOf("json", "png")
            FileKind.ChatJson -> "导入 LuminaWeave 聊天记录" to setOf("json")
            FileKind.ChatJsonl -> "导入 SillyTavern 聊天记录" to setOf("jsonl")
            FileKind.ChatText -> "导入 FurryBar 聊天记录" to setOf("txt")
            FileKind.Json -> "导入 JSON" to setOf("json")
            FileKind.Plugin -> "安装插件" to setOf("zip")
        }
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in types }
        dialog.isVisible = true
        val file = dialog.files.firstOrNull()
        dialog.dispose()
        if (file != null) scope.launch {
            onReading()
            val bytes = withContext(Dispatchers.IO) {
                runCatching { file.inputStream().use { it.readSelection(kind) } }.getOrNull()
            }
            onFile(bytes, if (includeName) file.name else null)
        }
    }
}

@Composable
internal actual fun rememberFileWriter(extension: String, onError: () -> Unit): (String, () -> ByteArray) -> Unit {
    val scope = rememberCoroutineScope()
    return { name, content ->
        val dialog = FileDialog(null as Frame?, "导出 ${extension.uppercase()}", FileDialog.SAVE)
        dialog.file = "$name.$extension"
        dialog.isVisible = true
        val file = dialog.files.firstOrNull()
        dialog.dispose()
        if (file != null) scope.launch {
            if (!withContext(Dispatchers.IO) { runCatching { file.writeBytes(content()) }.isSuccess }) onError()
        }
    }
}

@Composable
internal actual fun rememberBackupPicker(read: (() -> java.io.InputStream) -> Unit): () -> Unit = {
    val dialog = FileDialog(null as Frame?, "导入数据", FileDialog.LOAD)
    dialog.setFilenameFilter { _, name -> name.endsWith(".zip", ignoreCase = true) }
    dialog.isVisible = true
    dialog.files.firstOrNull()?.let { read(it::inputStream) }
    dialog.dispose()
}

@Composable
internal actual fun rememberBackupSaver(snapshot: Boolean, write: (() -> java.io.OutputStream) -> Unit): () -> Unit = {
    val dialog = FileDialog(null as Frame?, "导出数据", FileDialog.SAVE)
    dialog.file = backupName(snapshot)
    dialog.isVisible = true
    dialog.files.firstOrNull()?.let { file ->
        // 选择已有数据库或备份时不能先截断原文件。
        write { if (snapshot) Files.newOutputStream(file.toPath(), CREATE_NEW) else file.outputStream() }
    }
    dialog.dispose()
}
