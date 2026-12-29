package io.github.kineks0_0.luminaweave.ui.sessions

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.data.local.exchange.CharacterExport
import io.github.kineks0_0.luminaweave.data.local.exchange.cardBook
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.platform.rememberFileWriter
import io.github.kineks0_0.luminaweave.ui.components.*
import io.github.kineks0_0.luminaweave.ui.library.CardSheet
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.*

@Composable
internal fun CharacterExportSheet(state: AppState, role: Role?, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var failed by remember { mutableStateOf(false) }
    val png = rememberFileWriter("png") { failed = true }
    val json = rememberFileWriter("json") { failed = true }
    if (failed) TransferError("无法导出角色卡") { failed = false }
    if (role == null) return

    val card by produceState<CharacterExport?>(null, role) {
        try {
            val scopes = state.tavern.scopes.toMap()
            value = withContext(Dispatchers.IO) { CharacterExport(role, scopes) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            failed = true
            close()
        }
    }
    val source = card ?: return
    val linked = state.library.books.mapNotNull { (owner, id) ->
        if (owner.id == role.id) state.library.worldBooks[id] else null
    }
    var original by remember(source) { mutableStateOf(source.originalBook != null) }
    var bookId by remember(source) { mutableStateOf<String?>(null) }
    val book = linked.firstOrNull { it.id == bookId }
    var saving by remember { mutableStateOf(false) }
    fun export(image: Boolean) {
        saving = true
        val keepOriginal = original
        scope.launch {
            try {
                val bytes = withContext(Dispatchers.IO) {
                    val embedded = if (keepOriginal) source.originalBook else book?.cardBook()
                    if (image) source.png(embedded) else source.json(embedded)
                }
                val name = role.title.replace('/', '_').replace('\\', '_')
                val save = if (image) png else json
                save(name) { bytes }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                failed = true
            }
            close()
        }
    }
    CardSheet("导出角色", { if (!saving) close() }) {
        MenuSetting("世界书", if (original) "原卡世界书" else book?.title ?: "不携带") {
            if (source.originalBook != null) Option("原卡世界书", original) { original = true; bookId = null }
            Option("不携带", !original && book == null) { original = false; bookId = null }
            for (item in linked) Option(item.title, bookId == item.id) { original = false; bookId = item.id }
        }
        Row(Modifier.padding(vertical = RowPadding), horizontalArrangement = Arrangement.spacedBy(IconGap)) {
            PrimaryButton({ export(true) }, Modifier.weight(1f).height(TouchTarget), enabled = !saving) {
                Glyph(AppIcons.Camera, size = IconSizes.Medium, tint = OnInk)
                Spacer(Modifier.width(IconGap))
                Text("PNG")
            }
            PrimaryButton({ export(false) }, Modifier.weight(1f).height(TouchTarget), enabled = !saving) {
                Glyph(AppIcons.Document, size = IconSizes.Medium, tint = OnInk)
                Spacer(Modifier.width(IconGap))
                Text("JSON")
            }
        }
    }
}
