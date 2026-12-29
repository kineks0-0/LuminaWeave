package io.github.kineks0_0.luminaweave.ui.library.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.components.LibraryCover
import io.github.kineks0_0.luminaweave.ui.components.rememberAvatarPicker
import io.github.kineks0_0.luminaweave.ui.components.rememberCoverPicker
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun ProfileFields(
    label: String, name: String, image: LibraryImage?, rename: (String) -> Unit, pick: (LibraryImage) -> Unit,
    fallbackRole: Role? = null, avatar: Boolean = false
) {
    var failed by remember { mutableStateOf(false) }
    val onImage: (LibraryImage?) -> Unit = { data ->
        failed = data == null
        if (data != null) pick(data)
    }
    val choose = if (avatar) rememberAvatarPicker(onImage) else rememberCoverPicker(onImage)
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(84.dp).clickable(onClick = choose)) {
            LibraryCover(name, image, Modifier.fillMaxSize().clip(CircleShape), fallbackRole)
            Box(Modifier.align(Alignment.BottomEnd).background(PageSurface, CircleShape).padding(5.dp)) {
                Glyph(AppIcons.Camera, "选择图片", 18)
            }
        }
        AppTextField(name, rename, Modifier.weight(1f).padding(start = 16.dp), singleLine = true,
            label = { Text(label) })
    }
    if (failed) Text("无法读取图片，请重新选择", color = MaterialTheme.colorScheme.error)
}
