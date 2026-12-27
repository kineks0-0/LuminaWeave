package io.github.kineks0_0.luminaweave.platform

import androidx.compose.runtime.Composable
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal enum class FileKind { Avatar, Character, Plugin, Json, ChatJson, ChatText, ChatJsonl }

@Composable
internal fun rememberJsonSaver(onError: () -> Unit) = rememberFileSaver("json", onError)

@Composable
internal fun rememberFileSaver(extension: String, onError: () -> Unit): (String, String) -> Unit {
    val save = rememberFileWriter(extension, onError)
    return { name, text -> save(name) { text.encodeToByteArray() } }
}

@Composable
internal expect fun rememberFileWriter(extension: String, onError: () -> Unit): (String, () -> ByteArray) -> Unit

internal expect fun portraitPng(image: ByteArray?, initial: String): ByteArray

/** 取消选择时保持当前草稿，读取失败时回调 null。 */
@Composable
internal fun rememberFilePicker(kind: FileKind, onFile: (ByteArray?) -> Unit): () -> Unit =
    rememberFilePicker(kind, {}, onFile)

@Composable
internal fun rememberFilePicker(kind: FileKind, onReading: () -> Unit, onFile: (ByteArray?) -> Unit): () -> Unit =
    rememberNamedFilePicker(kind, onReading, includeName = false) { bytes, _ -> onFile(bytes) }

@Composable
internal expect fun rememberNamedFilePicker(
    kind: FileKind, onReading: () -> Unit = {}, includeName: Boolean = true, onFile: (ByteArray?, String?) -> Unit
): () -> Unit

internal fun InputStream.readSelection(kind: FileKind): ByteArray =
    if (kind == FileKind.Plugin) readLimited(3 * 1024 * 1024) else readBytes()

internal fun InputStream.readLimited(limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(output.size() + count <= limit) { "插件文件过大。" }
        output.write(buffer, 0, count)
    }
    return output.toByteArray()
}

@Composable
internal expect fun rememberBackupPicker(read: (() -> InputStream) -> Unit): () -> Unit

internal fun backupName(snapshot: Boolean) = if (snapshot) "LuminaWeave-snapshot.zip" else "LuminaWeave.zip"

@Composable
internal expect fun rememberBackupSaver(snapshot: Boolean = false, write: (() -> java.io.OutputStream) -> Unit): () -> Unit
