// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MatchDateDialog(editor: MatchDateEditor, state: ChronicleState) {
    val year = editor.initial.year
    val calendar = rememberDatePickerState(
        initialSelectedDateMillis = editor.initial.date.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds(),
        yearRange = minOf(1900, year)..maxOf(2100, year),
    )
    var hour by rememberSaveable { mutableStateOf(editor.initial.hour.toString().padStart(2, '0')) }
    var minute by rememberSaveable { mutableStateOf(editor.initial.minute.toString().padStart(2, '0')) }
    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
    Dialog(
        onDismissRequest = state::dismissDateEditor,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.imePadding().padding(horizontal = 4.dp).widthIn(max = 400.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("対局日時", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.titleLarge)
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    // Material 3 lays out the seven cells after 12.dp of padding on each side.
                    val cellSize = ((maxWidth - 24.dp) / 7 - 1.dp).coerceIn(40.dp, 48.dp)
                    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides cellSize) {
                        DatePicker(
                            state = calendar,
                            modifier = Modifier.fillMaxWidth(),
                            title = null,
                            headline = null,
                            showModeToggle = false,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = hour,
                        onValueChange = { if (it.length <= 2 && it.all { digit -> digit in '0'..'9' }) hour = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("時") },
                        singleLine = true,
                        keyboardOptions = keyboard,
                    )
                    OutlinedTextField(
                        value = minute,
                        onValueChange = { if (it.length <= 2 && it.all { digit -> digit in '0'..'9' }) minute = it },
                        modifier = Modifier.weight(1f),
                        label = { Text("分") },
                        singleLine = true,
                        keyboardOptions = keyboard,
                    )
                }
                editor.error?.let {
                    Text(it, Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.error)
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = state::dismissDateEditor) { Text("キャンセル") }
                    TextButton(onClick = {
                        val date = calendar.selectedDateMillis?.matchLocalTime(TimeZone.UTC)?.date
                        state.applyDate(date, hour, minute)
                    }) { Text("適用") }
                }
            }
        }
    }
}
