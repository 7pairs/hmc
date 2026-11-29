// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class HistoryScreenCheck(repository: ChronicleRepository) {
    private val saveGate = CompletableDeferred<SaveResult>()
    private val reconcileGate = CompletableDeferred<SaveResult>()
    private var failNextRead = false
    private var ready by mutableStateOf(false)
    private val state = ChronicleState(
        object : ChronicleRepository by repository {
            override suspend fun save(record: MatchRecord): SaveResult = saveGate.await()
            override suspend fun reconcile(record: MatchRecord): SaveResult = reconcileGate.await()

            override suspend fun history(leagueId: String): List<SavedMatch> {
                if (failNextRead) {
                    failNextRead = false
                    error("検証用の読み込み失敗")
                }
                return repository.history(leagueId)
            }
        },
        { Uuid.random().toString() },
        { Clock.System.now().toEpochMilliseconds() },
    )

    fun prepare(scope: CoroutineScope) {
        scope.launch {
            state.loadPlayers()
            for (name in listOf("A", "B", "C", "D")) {
                state.writePlayer(null, name)
                check(state.nameResult == NameResult.SAVED)
            }
            state.showScores()
            for ((index, score) in listOf("20100", "50000", "-1100", "31000").withIndex()) {
                state.select(index, state.players[index].id)
                state.fields[index].edit { append(score) }
            }
            state.confirm()
            check(state.canSave)
            ready = true
        }
    }

    @Composable
    fun Content(scope: CoroutineScope) {
        if (!ready) {
            Text("検証の準備中", modifier = Modifier.safeDrawingPadding())
            return
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (state.screen == Screen.SCORES) {
                when (state.saveState) {
                    SaveState.IDLE -> Button(onClick = {
                        failNextRead = true
                        scope.launch { state.openHistory() }
                    }) { Text("履歴の読み込み失敗を再現する") }
                    SaveState.WORKING -> Button(onClick = { saveGate.complete(SaveResult.UNKNOWN) }) {
                        Text("成否不明に進める")
                    }
                    SaveState.CHECKING -> Button(onClick = { reconcileGate.complete(SaveResult.CONFLICT) }) {
                        Text("ID衝突に進める")
                    }
                    else -> Unit
                }
            }
            App(state, scope)
        }
    }
}
