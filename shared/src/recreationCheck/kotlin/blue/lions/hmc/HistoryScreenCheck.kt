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

internal class HistoryScreenCheck(private val repository: ChronicleRepository) {
    private val saveGate = CompletableDeferred<SaveResult>()
    private val reconcileGate = CompletableDeferred<SaveResult>()
    private var failNextRead = false
    private var uncertainCorrectionId: String? = null
    private var failNextCorrectionLookup = false
    private var ready by mutableStateOf(false)
    private var preparingCorrection by mutableStateOf(false)
    private val state = ChronicleState(
        object : ChronicleRepository by repository {
            override suspend fun save(record: MatchRecord): SaveResult = saveGate.await()
            override suspend fun reconcile(record: MatchRecord): SaveResult = reconcileGate.await()

            override suspend fun correct(correction: MatchCorrection): CorrectionResult {
                if (correction.original.id == uncertainCorrectionId) {
                    uncertainCorrectionId = null
                    failNextCorrectionLookup = true
                    return CorrectionResult.UNKNOWN
                }
                return repository.correct(correction)
            }

            override suspend fun reconcileCorrection(correction: MatchCorrection): CorrectionResult {
                if (failNextCorrectionLookup) {
                    failNextCorrectionLookup = false
                    return CorrectionResult.UNKNOWN
                }
                return repository.reconcileCorrection(correction)
            }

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
            state.loadLeagues()
            state.openLeague(INITIAL_LEAGUE_ID)
            state.showPlayers()
            for (name in listOf("A", "B", "C", "D")) {
                state.openPlayerName(null)
                state.writePlayer(name)
                check(state.nameResult == NameResult.SAVED)
            }
            state.back()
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

    private fun prepareCorrection(scope: CoroutineScope) {
        if (preparingCorrection || state.screen != Screen.SCORES || !state.canEdit) return
        preparingCorrection = true
        scope.launch {
            try {
                val scores = listOf(35000, 40000, 15000, 10000)
                val record = MatchRecord(
                    Uuid.random().toString(), Clock.System.now().toEpochMilliseconds(), INITIAL_LEAGUE_ID, INITIAL_RULE_ID,
                    Seat.entries.mapIndexed { index, seat -> SeatScore(seat, state.players[index].id, scores[index]) },
                )
                check(repository.save(record) == SaveResult.SAVED)
                uncertainCorrectionId = record.id
                state.back()
                state.discardScore()
                state.openHistory()
            } finally {
                preparingCorrection = false
            }
        }
    }

    @Composable
    fun Content(scope: CoroutineScope) {
        if (!ready || preparingCorrection) {
            Text("検証の準備中", modifier = Modifier.safeDrawingPadding())
            return
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (state.screen == Screen.SCORES) {
                when (state.saveState) {
                    SaveState.IDLE -> {
                        Button(onClick = {
                            scope.launch {
                                if (preparingCorrection || state.screen != Screen.SCORES || !state.canEdit) return@launch
                                failNextRead = true
                                state.back()
                                state.discardScore()
                                state.openHistory()
                            }
                        }) { Text("履歴の読み込み失敗を再現する") }
                        Button(onClick = { prepareCorrection(scope) }) {
                            Text("訂正の成否不明を再現する")
                        }
                    }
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
