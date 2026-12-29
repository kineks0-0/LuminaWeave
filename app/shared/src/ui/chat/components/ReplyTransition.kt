package io.github.kineks0_0.luminaweave.ui.chat.components

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.clearAndSetSemantics

// 预排版不撑高气泡，也不暴露第二份可访问文本。
internal fun BoxScope.behindPreview() = Modifier.matchParentSize().wrapContentHeight(Alignment.Top, unbounded = true)
    .drawWithContent { }.clearAndSetSemantics { }
