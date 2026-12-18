package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import io.github.kineks0_0.luminaweave.data.local.LibraryImages
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val LocalLibraryImages = staticCompositionLocalOf { LibraryImages() }

@Composable
private fun rememberLibraryImage(bytes: ByteArray) = key(bytes) {
    val images = LocalLibraryImages.current
    val bitmap by produceState(images.cached(bytes), images) {
        if (value == null) value = images.load(bytes)
    }
    bitmap
}

@Composable
internal fun rememberCoverPicker(onImage: (ByteArray?) -> Unit): () -> Unit {
    val images = LocalLibraryImages.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(onImage)
    return rememberFilePicker(FileKind.Avatar) { bytes ->
        scope.launch { callback(bytes?.takeIf { images.load(it) != null }) }
    }
}

@Composable
internal fun LibraryCover(title: String, bytes: ByteArray?, modifier: Modifier, role: Role? = null) {
    val image = bytes ?: role?.avatar
    val cover = if (image != null) rememberLibraryImage(image) else null
    if (cover == null) {
        Box(modifier.background(CoverBackground), contentAlignment = Alignment.Center) {
            Text(title.take(1), style = MaterialTheme.typography.headlineMedium, color = CoverInitial)
        }
    } else {
        Image(cover, null, modifier, contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun Portrait(role: Role, modifier: Modifier) {
    if (role.avatar == null && role.id == Role.Assistant.id) {
        Box(modifier.background(AssistantBackground), contentAlignment = Alignment.Center) {
            Icon(painterResource(AppIcons.Sparkle), null, Modifier.fillMaxSize(.62f), Palette.White)
        }
    } else {
        LibraryCover(role.title, null, modifier, role)
    }
}
