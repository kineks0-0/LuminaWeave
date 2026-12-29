package io.github.kineks0_0.luminaweave.ui.settings

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.UpdateChecker
import io.github.kineks0_0.luminaweave.domain.update.Release
import io.github.kineks0_0.luminaweave.domain.update.Repository
import io.github.kineks0_0.luminaweave.ui.components.SwitchRow
import io.github.kineks0_0.luminaweave.ui.components.DetailPage
import io.github.kineks0_0.luminaweave.ui.render.MarkdownBody
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

@Composable
internal expect fun appVersionName(): String?

@Composable
internal fun AboutPage(updates: UpdateChecker, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    val version = appVersionName()
    val links = LocalUriHandler.current
    DetailPage("关于", back) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = GroupSpacing),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Image(painterResource(AppIcons.LuminaWeave), null, Modifier.size(84.dp))
            Text("LuminaWeave", Modifier.padding(top = 16.dp), style = WelcomeTitleStyle)
            Text(version ?: "开发版", Modifier.padding(top = 4.dp, bottom = 32.dp), style = SectionTextStyle)
            if (version != null) {
                val label = if (updates.checking) "检查中…" else updates.status
                SettingsLink("检查更新", label) {
                    scope.launch { updates.check(version, manual = true) }
                }
                SwitchRow("自动检查更新", updates.preferences.automatic, updates::automatic)
                SwitchRow("接收预发布版本", updates.preferences.prereleases, updates::prereleases)
                HorizontalDivider()
            }
            SettingsLink("项目主页", "GitHub") { links.openUri(Repository) }
            SettingsLink("问题反馈") { links.openUri("$Repository/issues") }
            HorizontalDivider()
            SettingsLink("开源许可证", "MIT") { links.openUri("$Repository/blob/main/LICENSE") }
            SettingsLink("第三方声明") { links.openUri("$Repository/blob/main/THIRD_PARTY_NOTICES.md") }
            Text("© 2026 kineks", Modifier.padding(top = 32.dp), style = NoteTextStyle)
        }
    }
}

@Composable
internal fun UpdateDialog(updates: UpdateChecker, release: Release) {
    val links = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = { updates.dismiss() },
        title = { Text("发现新版本 ${release.tag}", style = DetailTitleStyle) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (release.date.isNotEmpty()) Text(release.date, style = NoteTextStyle)
                if (release.notes.isNotEmpty()) {
                    MarkdownBody(release.notes, Modifier.padding(top = 12.dp), TypeScale.Label, compactHeadings = true)
                }
            }
        },
        confirmButton = {
            TextButton({
                links.openUri(release.url)
                updates.dismiss()
            }) { Text("前往下载") }
        },
        dismissButton = {
            TextButton({ updates.dismiss(ignore = true) }) { Text("忽略此版本") }
            TextButton({ updates.dismiss() }) { Text("稍后提醒") }
        }
    )
}
