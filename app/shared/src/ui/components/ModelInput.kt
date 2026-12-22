package io.github.kineks0_0.luminaweave.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import io.github.kineks0_0.luminaweave.domain.llm.ServiceProtocol
import io.github.kineks0_0.luminaweave.domain.prompt.PromptPart
import io.github.kineks0_0.luminaweave.domain.prompt.modelMessages
import io.github.kineks0_0.luminaweave.ui.theme.*

/** 一条请求消息显示一次，保留正文中的换行和空白。预设示例未绑定服务，显示合成时的角色。 */
@Composable
internal fun ModelInput(parts: List<PromptPart>, modifier: Modifier = Modifier, protocol: ServiceProtocol? = null) {
    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(bottom = GroupSpacing)) {
        if (protocol != null) item {
            Text(protocol.label, Modifier.padding(top = RowPadding), style = SectionTextStyle)
        }
        items(parts.modelMessages()) { part ->
            val role = protocol?.inputRole(part.role) ?: part.role
            val message = buildAnnotatedString {
                withStyle(SpanStyle(color = Muted, fontFamily = FontFamily.Monospace, fontSize = NoteTextStyle.fontSize)) {
                    append("[$role] ")
                }
                append(part.text)
            }
            SelectionContainer {
                Text(message, Modifier.padding(vertical = RowPadding), style = LocalTextStyle.current.merge(PreviewTextStyle))
            }
            HorizontalDivider()
        }
    }
}
