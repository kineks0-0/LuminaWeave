package io.github.kineks0_0.luminaweave.ui.library.persona

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.app.AppState
import io.github.kineks0_0.luminaweave.app.navigation.Panel
import io.github.kineks0_0.luminaweave.domain.library.Kind
import io.github.kineks0_0.luminaweave.domain.persona.Persona
import io.github.kineks0_0.luminaweave.ui.components.Action
import io.github.kineks0_0.luminaweave.ui.components.LibraryCover
import io.github.kineks0_0.luminaweave.ui.components.PanelTitle
import io.github.kineks0_0.luminaweave.ui.theme.*

@Composable
internal fun PersonaPicker(state: AppState, go: (Panel?) -> Unit) {
    PanelTitle("切换身份") { go(Panel.Options) }
    if (state.library.profiles.isEmpty()) {
        var draft by remember { mutableStateOf<Persona?>(null) }
        Action("新建身份") { draft = Persona() }
        draft?.let { persona ->
            PersonaEditor(state, persona) {
                draft = null
                state.library.profiles[persona.id]?.let {
                    state.selectPersona(it.item)
                    go(null)
                }
            }
        }
        return
    }
    val current = state.library.persona(state.current)
    var selected by remember(current) { mutableStateOf(current) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (item in state.library.items.filter { it.kind == Kind.Persona }) {
            val profile = state.library.profiles.getValue(item.id)
            Column(Modifier.width(78.dp).clickable { selected = item.id }, horizontalAlignment = Alignment.CenterHorizontally) {
                val border = if (selected == item.id) Modifier.border(StrokeWidth.Strong, Ink, CircleShape) else Modifier
                LibraryCover(item.title, profile.avatar, Modifier.size(76.dp).then(border).padding(5.dp).clip(CircleShape))
                Text(item.title, maxLines = 1)
            }
        }
    }
    val profile = selected?.let { state.library.profiles[it] } ?: return
    Text(profile.bio, Modifier.fillMaxWidth().padding(vertical = GroupSpacing), color = Muted)
    Action(if (selected == current) "继续使用${profile.name}" else "使用${profile.name}") {
        if (selected != current) state.selectPersona(profile.item)
        go(null)
    }
}
