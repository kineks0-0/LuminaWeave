package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.ContentScale
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.github.kineks0_0.luminaweave.domain.character.Role
import io.github.kineks0_0.luminaweave.domain.library.LibraryImage
import io.github.kineks0_0.luminaweave.platform.FileKind
import io.github.kineks0_0.luminaweave.platform.rememberFilePicker
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import io.github.kineks0_0.luminaweave.ui.theme.*

internal val LocalLibraryImages = staticCompositionLocalOf<ImageLoader> { error("Missing library image loader") }

@Composable
internal fun rememberCoverPicker(onImage: (LibraryImage?) -> Unit): () -> Unit {
    val images = LocalLibraryImages.current
    val context = LocalPlatformContext.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(onImage)
    return rememberFilePicker(FileKind.Avatar) { bytes ->
        scope.launch {
            callback(bytes?.let(LibraryImage::Bytes)?.takeIf {
                images.execute(ImageRequest.Builder(context).data(it).size(256).build()) is SuccessResult
            })
        }
    }
}

@Composable
internal fun LibraryCover(title: String, source: LibraryImage?, modifier: Modifier, role: Role? = null) {
    val image = source ?: role?.avatar
    var loaded by remember(image) { mutableStateOf(false) }
    Box(modifier, contentAlignment = Alignment.Center) {
        if (image != null) {
            AsyncImage(
                model = image, contentDescription = null, imageLoader = LocalLibraryImages.current,
                modifier = Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                onState = { loaded = it is AsyncImagePainter.State.Success }
            )
        }
        if (!loaded) {
            // 缓存可能在测量时命中，首帧绘制时就隐藏占位。
            Box(Modifier.matchParentSize().drawWithContent {
                if (!loaded) drawContent()
            }.background(CoverBackground), contentAlignment = Alignment.Center) {
                Text(title.take(1), style = MaterialTheme.typography.headlineMedium, color = CoverInitial)
            }
        }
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
