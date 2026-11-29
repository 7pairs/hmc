// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

@Composable
internal fun MatchHistoryScreen(state: ChronicleState, scope: CoroutineScope) {
    val selected = state.selectedHistoryMatch
    val position = state.historyListPosition
    val listState = rememberLazyListState(position.index, position.offset)
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = state::backFromHistory) { Text("戻る") }
            Text(
                if (selected == null) "半荘履歴" else "半荘の詳細",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        HorizontalDivider()

        if (selected != null) {
            HistoryDetails(selected)
        } else {
            when (val history = state.history) {
                HistoryLoad.Loading -> CircularProgressIndicator(Modifier.padding(16.dp))
                HistoryLoad.Failed -> Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("半荘履歴を読み込めませんでした。", color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { scope.launch { state.retryHistory() } }) {
                        Text("読み込み直す")
                    }
                }
                is HistoryLoad.Ready -> if (history.days.isEmpty()) {
                    Text("保存済みの半荘はありません", modifier = Modifier.padding(16.dp))
                } else {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
                        for ((date, matches) in history.days) {
                            item(key = "date:$date") {
                                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                                    Text(
                                        date.label(),
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                                            .semantics { heading() },
                                        style = MaterialTheme.typography.titleSmall,
                                    )
                                }
                            }
                            items(matches, key = { "match:${it.id}" }) { match ->
                                HistoryMatchRow(match) {
                                    state.openHistoryMatch(
                                        match.id,
                                        HistoryListPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryMatchRow(match: HistoryMatch, onClick: () -> Unit) {
    val leaders = match.leaders
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("${match.number}半荘目　${match.time}", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (leaders.size == 1) "1位" else "同着1位",
                    color = MaterialTheme.colorScheme.primary,
                )
                Column {
                    leaders.forEach { Text(it) }
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun HistoryDetails(match: HistoryMatch) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("${match.date.label()}　${match.number}半荘目　${match.time}", style = MaterialTheme.typography.titleMedium)
        }
        items(Seat.entries, key = { it.name }) { seat ->
            val row = match.rows[seat.ordinal]
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${scoreSeatNames[seat.ordinal]}　${row.name}", style = MaterialTheme.typography.titleMedium)
                Text("${row.score} 点　${row.place}位　${row.points}")
                HorizontalDivider()
            }
        }
    }
}

private fun LocalDate.label(): String = "${year}年${month.number}月${day}日"
