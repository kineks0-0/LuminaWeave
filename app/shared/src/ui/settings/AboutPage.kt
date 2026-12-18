package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.theme.*
import org.jetbrains.compose.resources.painterResource

private const val Repository = "https://github.com/kineks0-0/LuminaWeave"

@Composable
internal expect fun appVersionName(): String?

@Composable
internal fun AboutPage(back: () -> Unit) {
    val links = LocalUriHandler.current
    DetailPage("关于", back) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = GroupSpacing),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(AppIcons.LuminaWeave), null, Modifier.size(84.dp))
            Text("LuminaWeave", Modifier.padding(top = 16.dp), style = WelcomeTitleStyle)
            Text(appVersionName() ?: "开发版", Modifier.padding(top = 4.dp, bottom = 32.dp), style = SectionTextStyle)
            SettingsLink("项目主页", "GitHub") { links.openUri(Repository) }
            SettingsLink("问题反馈") { links.openUri("$Repository/issues") }
            HorizontalDivider()
            SettingsLink("开源许可证", "MIT") { links.openUri("$Repository/blob/main/LICENSE") }
            SettingsLink("第三方声明") { links.openUri("$Repository/blob/main/THIRD_PARTY_NOTICES.md") }
            Text("© 2026 kineks", Modifier.padding(top = 32.dp), style = NoteTextStyle)
        }
    }
}
