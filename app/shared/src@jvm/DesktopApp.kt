package io.github.kineks0_0.luminaweave

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.rememberViewModelStoreOwner
import io.github.kineks0_0.luminaweave.data.local.backup.withDatabaseAccess
import io.github.kineks0_0.luminaweave.ui.theme.PanelSurface
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun DesktopApp(databasePath: String) {
    var generation by remember { mutableIntStateOf(0) }
    key(generation) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides rememberViewModelStoreOwner()) {
            LuminaApp(databasePath = databasePath, cacheDirectory = File(databasePath).resolveSibling("cache"), recoveryActions = {
                ClearDataButton(databasePath) { generation++ }
            })
        }
    }
}

@Composable
private fun ClearDataButton(databasePath: String, onCleared: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val error = MaterialTheme.colorScheme.error
    TextButton(onClick = { confirming = true }, enabled = !clearing) {
        Text(if (clearing) "正在清空…" else "清空数据", color = error)
    }
    if (failed) Text("清空失败，请关闭其他应用实例并检查写入权限。", color = error)
    if (confirming) AlertDialog(
        onDismissRequest = { confirming = false },
        containerColor = PanelSurface,
        title = { Text("清空本地数据？") },
        text = { Text("本机的聊天记录、角色卡、世界书、预设、模型密钥和设置等数据将永久删除，无法撤销。") },
        dismissButton = { TextButton({ confirming = false }) { Text("取消") } },
        confirmButton = {
            TextButton({
                confirming = false
                clearing = true
                failed = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { clearDatabase(databasePath) }
                        onCleared()
                    } catch (e: Exception) {
                        e.printStackTrace()
                        failed = true
                        clearing = false
                    }
                }
            }) { Text("确认清空", color = error) }
        }
    )
}

internal fun clearDatabase(path: String) = File(path).withDatabaseAccess {
    for (suffix in listOf("-wal", "-shm", "-journal", "")) {
        Files.deleteIfExists(File(path + suffix).toPath())
    }
}
