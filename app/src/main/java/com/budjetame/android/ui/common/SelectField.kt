package com.budjetame.android.ui.common

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow

/** One choice of a [SelectField]: the value it reports and its words. */
data class SelectOption<T>(val value: T, val label: String)

/** The trailing entry of a [SelectField] that is no value — the inline
 * "New wallet…" / "New category…" sentinel (ADR-0013): picking it never
 * changes the field, it runs [onPick]. */
data class SelectAction(val label: String, val onPick: () -> Unit)

/**
 * The app's read-only select: an outlined field showing [shown] (or the
 * [placeholder] while it is empty) that opens a menu of [options], then the
 * optional [action] last. A pick closes the menu. The menu is its own
 * window, so every label comes in already resolved (ADR-0010).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> SelectField(
    label: String,
    shown: String,
    options: List<SelectOption<T>>,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    placeholder: String? = null,
    error: UiText? = null,
    action: SelectAction? = null,
    /** The test tag of the field itself. */
    tag: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { if (enabled) expanded = it },
        modifier = modifier,
    ) {
        OutlinedTextField(
            value = shown,
            onValueChange = {},
            readOnly = true,
            enabled = enabled,
            singleLine = true,
            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            placeholder = placeholder?.let { { Text(it) } },
            isError = error != null,
            supportingText = fieldErrorSupportingText(error),
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .let { field -> tag?.let { field.testTag(it) } ?: field },
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option.label) },
                    onClick = {
                        onSelect(option.value)
                        expanded = false
                    },
                )
            }
            action?.let {
                DropdownMenuItem(
                    text = { Text(it.label) },
                    onClick = {
                        it.onPick()
                        expanded = false
                    },
                )
            }
        }
    }
}
