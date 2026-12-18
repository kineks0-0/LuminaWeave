package io.github.kineks0_0.luminaweave.platform

import androidx.compose.runtime.*
import java.awt.FileDialog
import java.awt.Frame
import kotlinx.coroutines.*

@Composable
internal actual fun rememberFilePicker(kind: FileKind, onFile: (ByteArray?) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    return {
        val (title, types) = when (kind) {
            FileKind.Avatar -> "选择头像" to setOf("png", "jpg", "jpeg", "webp")
            FileKind.Character -> "导入角色卡" to setOf("json", "png")
            FileKind.Json -> "导入 JSON" to setOf("json")
            FileKind.Plugin -> "安装插件" to setOf("zip")
        }
        val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
        dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in types }
        dialog.isVisible = true
        val file = dialog.files.firstOrNull()
        dialog.dispose()
        if (file != null) scope.launch {
            onFile(withContext(Dispatchers.IO) {
                runCatching { file.inputStream().use { it.readSelection(kind) } }.getOrNull()
            })
        }
    }
}

@Composable
internal actual fun rememberJsonSaver(onError: () -> Unit): (String, String) -> Unit {
    val scope = rememberCoroutineScope()
    return { name, content ->
        val dialog = FileDialog(null as Frame?, "导出 JSON", FileDialog.SAVE)
        dialog.file = "$name.json"
        dialog.isVisible = true
        val file = dialog.files.firstOrNull()
        dialog.dispose()
        if (file != null) scope.launch {
            if (!withContext(Dispatchers.IO) { runCatching { file.writeText(content) }.isSuccess }) onError()
        }
    }
}
