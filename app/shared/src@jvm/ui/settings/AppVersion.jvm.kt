package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.runtime.Composable

@Composable
internal actual fun appVersionName(): String? = System.getProperty("jpackage.app-version", "0.2.1")
