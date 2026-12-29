package io.github.kineks0_0.luminaweave.platform

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import coil3.Image
import coil3.toBitmap

internal actual fun Image.wallpaperBitmap(): ImageBitmap = toBitmap().asComposeImageBitmap()
