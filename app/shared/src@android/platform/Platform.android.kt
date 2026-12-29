package io.github.kineks0_0.luminaweave.platform

import android.os.Build

class AndroidPlatform : Platform {
    override val name: String = "Android ${Build.VERSION.SDK_INT}"
    override val supportsTokenizer = Build.VERSION.SDK_INT >= 26
}

actual fun getPlatform(): Platform = AndroidPlatform()

internal actual val supportsWebPanels = true
