// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun LeagueStandingsScreen(state: ChronicleState, scope: CoroutineScope) {
    val league = checkNotNull(state.activeLeague)
    LazyColumn(Modifier.fillMaxSize().safeDrawingPadding()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { scope.launch { state.back() } }) { Text("戻る") }
                Text(
                    league.name,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.semantics { heading() },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            HorizontalDivider()
        }
        item {
            Column(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("リーグ順位", style = MaterialTheme.typography.titleMedium)
                state.defaultRule?.let { Text("既定ルール ${it.displayName}") }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        enabled = state.canAddMatch && !state.writingPlayer,
                        onClick = { scope.launch { state.showScores() } },
                    ) { Text("半荘を追加") }
                    OutlinedButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.openHistory() } }) {
                        Text("半荘履歴")
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = state.standings is StandingsLoad.Ready && !state.writingPlayer, onClick = state::showPlayers) {
                        Text("所属選手")
                    }
                    TextButton(enabled = !state.writingPlayer, onClick = { state.openLeagueName(create = false) }) {
                        Text("リーグ名を変更")
                    }
                    TextButton(enabled = state.defaultRule != null && !state.writingPlayer, onClick = { scope.launch { state.openLeagueRule() } }) {
                        Text("既定ルールを変更")
                    }
                }
                if (state.scoreOpenFailed) {
                    Text("計算ルールを読み込めませんでした。もう一度お試しください。", color = MaterialTheme.colorScheme.error)
                }
                if (state.standings is StandingsLoad.Ready && !state.canAddMatch) {
                    Text("「所属選手」から選手を追加し、4人そろうと半荘を追加できます。")
                }
                if (state.saveState == SaveState.SAVED) Text("保存しました")
            }
        }
        when (val load = state.standings) {
            StandingsLoad.Loading -> item {
                Text("リーグ順位を読み込み中", Modifier.padding(16.dp))
            }
            StandingsLoad.Failed -> item {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("リーグ順位を読み込めませんでした。", color = MaterialTheme.colorScheme.error)
                    OutlinedButton(onClick = { scope.launch { state.retryStandings() } }) {
                        Text("読み込み直す")
                    }
                }
            }
            is StandingsLoad.Ready -> standingsTable(load.result)
        }
    }
}

private fun LazyListScope.standingsTable(result: LeagueStandings) {
    item {
        Text(
            "集計 ${result.matchCount}半荘",
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (result.rows.isEmpty()) {
        item {
            Text("リーグに登録された選手はいません", Modifier.padding(horizontal = 16.dp))
        }
    } else {
        item {
            StandingsRow {
                StandingCells("順位", "選手名", "出場数", "累計ポイント")
            }
        }
        items(result.rows, key = { it.player.id }) { row ->
            StandingsRow {
                StandingCells(
                    "${row.place}位", row.player.name, row.appearances.toString(), formatPoints(row.pointsInTenths),
                )
            }
        }
    }
}

@Composable
private fun StandingsRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun RowScope.StandingCells(place: String, name: String, appearances: String, points: String) {
    Text(place, Modifier.width(42.dp))
    Text(name, Modifier.weight(1f))
    Text(appearances, Modifier.width(50.dp), textAlign = TextAlign.End)
    Text(points, Modifier.width(100.dp), textAlign = TextAlign.End)
}
