package io.github.kineks0_0.luminaweave.ui.theme

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
internal fun PanelDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit
) {
    PanelContent {
        AlertDialog(onDismissRequest, confirmButton, title = title, text = text,
            dismissButton = dismissButton, containerColor = PanelSurface)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PanelSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberBottomSheetState(SheetValue.Hidden),
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dismissOnBack: Boolean = true,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    content: @Composable ColumnScope.() -> Unit
) {
    PanelContent {
        ModalBottomSheet(onDismissRequest, sheetState = sheetState, containerColor = PanelSurface,
            properties = ModalBottomSheetProperties(shouldDismissOnBackPress = dismissOnBack),
            scrimColor = scrimColor, dragHandle = dragHandle, content = content)
    }
}
