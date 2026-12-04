// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phoneinput.R
import dev.phoneinput.data.PcDevice

/**
 * The typing field (design §7.2): grows with its text up to [maxLines], then
 * scrolls inside; keeps the input focus while the keyboard is open (§7.3).
 */
@Composable
fun TypeField(
    device: PcDevice,
    typed: TextFieldValue,
    enabled: Boolean,
    maxLines: Int,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onTypingChange: (before: TextFieldValue, after: TextFieldValue) -> Boolean,
    onSend: () -> Unit,
    onBackspaceOnEmpty: () -> Unit,
    live: Boolean = false,
) {
    val placeholder = stringResource(if (live) R.string.type_placeholder_live else R.string.type_placeholder, device.name)
    val a11y = stringResource(R.string.type_a11y, device.name)
    OutlinedTextField(
        value = typed,
        onValueChange = { next -> onTypingChange(typed, next) },
        placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        minLines = 1,
        maxLines = maxLines,
        enabled = enabled,
        readOnly = !enabled,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { onSend() }),
        textStyle = MaterialTheme.typography.bodyLarge,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .heightIn(min = 56.dp)
            .focusRequester(focusRequester)
            .onFocusChanged { onFocusChanged(it.isFocused) }
            // Backspace on an empty field deletes on the PC instead of doing nothing here.
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Backspace && typed.text.isEmpty()) {
                    onBackspaceOnEmpty()
                    true
                } else {
                    false
                }
            }
            .semantics { contentDescription = a11y },
    )
}
