package io.github.kineks0_0.luminaweave.ui.settings

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.kineks0_0.luminaweave.ui.components.CardSheet
import io.github.kineks0_0.luminaweave.ui.components.Glyph
import io.github.kineks0_0.luminaweave.ui.settings.components.SampleGrid
import io.github.kineks0_0.luminaweave.ui.settings.components.SampleGroup
import io.github.kineks0_0.luminaweave.ui.settings.components.SettingsLink
import io.github.kineks0_0.luminaweave.ui.theme.*

private data class LauncherIcon(val component: ComponentName, val image: Int, val group: String, val code: String)

private fun Context.launcherIcons(): List<LauncherIcon> {
    val flags = PackageManager.GET_ACTIVITIES or PackageManager.MATCH_DISABLED_COMPONENTS
    val activities = packageManager.getPackageInfo(packageName, flags).activities.orEmpty()
    return listOf("Blue" to "蓝白", "Black" to "黑白", "Color" to "彩色").flatMap { (palette, group) ->
        val prefix = "$packageName.launcher.$palette"
        activities.filter { it.name.startsWith(prefix) }.map { activity ->
            LauncherIcon(ComponentName(packageName, activity.name), activity.icon, group, activity.name.removePrefix(prefix))
        }.sortedBy { it.code }
    }
}

private fun PackageManager.switchIcon(current: ComponentName, next: ComponentName) {
    val enable = PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    val disable = PackageManager.COMPONENT_ENABLED_STATE_DISABLED
    val flags = PackageManager.DONT_KILL_APP
    if (Build.VERSION.SDK_INT >= 33) {
        setComponentEnabledSettings(listOf(
            PackageManager.ComponentEnabledSetting(next, enable, flags),
            PackageManager.ComponentEnabledSetting(current, disable, flags)
        ))
    } else {
        // 旧版不支持批量切换，先启用新入口，确保应用始终可启动。
        setComponentEnabledSetting(next, enable, flags)
        setComponentEnabledSetting(current, disable, flags)
    }
}

@Composable
internal actual fun LauncherIconSetting() {
    val context = LocalContext.current
    val icons = remember(context) { context.launcherIcons() }
    var current by remember(icons) {
        val component = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component
        mutableStateOf(icons.first { it.component == component })
    }
    var open by remember { mutableStateOf(false) }
    SettingsLink("应用图标", "${current.group} ${current.code}", trailing = {
        IconPreview(current, Modifier.padding(horizontal = 4.dp).size(30.dp))
    }) { open = true }
    if (open) CardSheet("应用图标", { open = false }) {
        IconGrid(icons, current) { icon ->
            if (current != icon) {
                context.packageManager.switchIcon(current.component, icon.component)
                current = icon
            }
            open = false
        }
    }
}

@Composable
internal actual fun LauncherIconSamples() {
    val context = LocalContext.current
    val icons = remember(context) { context.launcherIcons() }
    SampleGroup("应用图标", "${icons.size} 个") {
        SampleGrid(icons) { icon ->
            IconPreview(icon, Modifier.size(TouchTarget))
            Text("${icon.group} ${icon.code}", Modifier.padding(top = Spacing.Xs.size), style = NoteTextStyle)
        }
    }
}

@Composable
private fun IconGrid(icons: List<LauncherIcon>, current: LauncherIcon, choose: (LauncherIcon) -> Unit) {
    Column {
        for ((name, choices) in icons.groupBy { it.group }) {
            Text(name, Modifier.padding(top = RowPadding, bottom = 4.dp), style = SectionTextStyle)
            Row(Modifier.fillMaxWidth()) {
                for (icon in choices) IconChoice(icon, current == icon) { choose(icon) }
            }
        }
    }
}

@Composable
private fun IconPreview(icon: LauncherIcon, modifier: Modifier) {
    AndroidView(
        factory = { ImageView(it) },
        modifier = modifier.clip(RoundedCornerShape(23)),
        update = { it.setImageResource(icon.image) }
    )
}

@Composable
private fun RowScope.IconChoice(icon: LauncherIcon, selected: Boolean, choose: () -> Unit) {
    Column(
        Modifier.weight(1f).semantics(mergeDescendants = true) { contentDescription = "${icon.group} ${icon.code}" }
            .selectable(selected, role = Role.RadioButton, onClick = choose).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            val outline = if (selected) Modifier.border(2.dp, Ink, RoundedCornerShape(13.dp)) else Modifier
            IconPreview(icon, Modifier.fillMaxSize().then(outline).padding(4.dp))
            if (selected) Box(
                Modifier.align(Alignment.BottomEnd).size(17.dp).background(Ink, CircleShape)
                    .border(1.dp, PageSurface, CircleShape), contentAlignment = Alignment.Center
            ) { Glyph(AppIcons.Check, size = 12, tint = OnInk) }
        }
        Text(icon.code, Modifier.padding(top = 4.dp), style = NoteTextStyle, color = if (selected) Ink else Muted)
    }
}
