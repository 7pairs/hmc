// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

internal typealias CsvShareLauncher = suspend (ReconciliationCsv, Rect) -> CsvShareResult

@Composable
internal expect fun rememberCsvShareLauncher(): CsvShareLauncher

@Composable
internal fun ReconciliationCsvScreen(export: CsvExportState, scope: CoroutineScope, onCancel: () -> Unit) {
    val share = rememberCsvShareLauncher()
    val density = LocalDensity.current.density
    var anchor by remember { mutableStateOf(Rect.Zero) }
    val listState = rememberLazyListState()
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        val playerId = from.key as? String ?: return@rememberReorderableLazyListState
        export.move(playerId, export.players.indexOfFirst { it.id == to.key })
    }
    Column(Modifier.fillMaxSize()) {
        Text(
            "CSVの出力",
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        HorizontalDivider()
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("リーグ ${export.league.name}")
                    Text("対局日 ${export.day.date.label()}")
                    Text("半荘数 ${export.day.matches.size}件")
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("選手の列順", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Text("転記用シートと同じ順に並べてください。", style = MaterialTheme.typography.bodySmall)
                }
            }
            itemsIndexed(export.players, key = { _, player -> player.id }) { index, player ->
                ReorderableItem(reorderState, player.id) { dragging ->
                    Surface(tonalElevation = if (dragging) 4.dp else 0.dp) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp).semantics(mergeDescendants = true) {
                                if (!export.sharing) {
                                    customActions = buildList {
                                        if (index > 0) add(CustomAccessibilityAction("上へ移動") {
                                            export.move(player.id, index - 1)
                                        })
                                        if (index < export.players.lastIndex) add(CustomAccessibilityAction("下へ移動") {
                                            export.move(player.id, index + 1)
                                        })
                                    }
                                }
                            },
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("${index + 1}")
                            Text(player.name, Modifier.weight(1f))
                            Box(
                                Modifier.size(48.dp).draggableHandle(enabled = !export.sharing).clearAndSetSemantics {},
                                contentAlignment = Alignment.Center,
                            ) { Text("≡", style = MaterialTheme.typography.titleLarge) }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
            }
        }
        HorizontalDivider()
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            val message = when (export.error) {
                CsvShareResult.FILE_FAILED -> "CSVファイルを作成できませんでした。"
                CsvShareResult.MENU_FAILED -> "共有メニューを開けませんでした。"
                else -> null
            }
            if (message != null) Text(message, color = MaterialTheme.colorScheme.error)
            Button(
                onClick = { scope.launch { export.share { share(it, anchor) } } },
                enabled = !export.sharing,
                modifier = Modifier.fillMaxWidth().onGloballyPositioned { coordinates ->
                    val bounds = coordinates.boundsInRoot()
                    anchor = Rect(bounds.left / density, bounds.top / density, bounds.right / density, bounds.bottom / density)
                },
            ) { Text(if (export.sharing) "CSVを準備中" else "CSVを共有") }
            TextButton(onClick = onCancel, enabled = !export.sharing, modifier = Modifier.fillMaxWidth()) {
                Text("キャンセル")
            }
        }
    }
}
