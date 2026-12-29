package io.github.kineks0_0.luminaweave.ui.settings.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.kineks0_0.luminaweave.ui.components.AppTextField
import io.github.kineks0_0.luminaweave.ui.theme.RowTextStyle

@Composable
internal fun NumberSetting(label: String, value: Int, min: Int, unit: String = "条", change: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = RowTextStyle)
        AppTextField(text, { input ->
            if (input.all(Char::isDigit)) {
                text = input
                input.toIntOrNull()?.takeIf { it >= min }?.let(change)
            }
        }, Modifier.width(110.dp), singleLine = true, suffix = { Text(unit) },
            isError = (text.toIntOrNull() ?: -1) < min, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
}
