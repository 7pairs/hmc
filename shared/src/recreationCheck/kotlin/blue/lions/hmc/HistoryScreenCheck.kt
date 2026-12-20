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
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class HistoryScreenCheck(private val repository: ChronicleRepository) {
    private data class DeletionFixture(val target: MatchRecord, val neighbors: List<MatchRecord>)

    private val saveGate = CompletableDeferred<SaveResult>()
    private val reconcileGate = CompletableDeferred<SaveResult>()
    private val deletionGate = CompletableDeferred<Unit>()
    private val deletionLookupGate = CompletableDeferred<Unit>()
    private var failNextRead = false
    private var uncertainCorrectionId: String? = null
    private var failNextCorrectionLookup = false
    private var deletionFixture: DeletionFixture? = null
    private var deletionRequest: MatchRecord? = null
    private var checkingDeletion = false
    private var recreatingPhase by mutableStateOf<DeletionState?>(null)
    private var previousHost by mutableStateOf<String?>(null)
    private var ready by mutableStateOf(false)
    private var preparingHistory by mutableStateOf(false)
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

            override suspend fun deleteMatch(record: MatchRecord): DeletionResult {
                if (record.id != deletionFixture?.target?.id) return repository.deleteMatch(record)
                check(deletionRequest == null) { "削除要求が重複しました。" }
                deletionRequest = record
                deletionGate.await()
                check(repository.deleteMatch(record) == DeletionResult.DELETED)
                return DeletionResult.UNKNOWN
            }

            override suspend fun reconcileDeletion(record: MatchRecord): DeletionResult {
                val fixture = deletionFixture
                if (fixture == null || record.id != fixture.target.id) return repository.reconcileDeletion(record)
                check(deletionRequest == record && !checkingDeletion) { "最初の削除要求と異なるか、照合が重複しました。" }
                checkingDeletion = true
                deletionLookupGate.await()
                val result = repository.reconcileDeletion(record)
                check(result == DeletionResult.DELETED)
                for (neighbor in fixture.neighbors) {
                    check(repository.deleteMatch(neighbor) == DeletionResult.DELETED)
                }
                failNextRead = true
                return result
            }

            override suspend fun standingsSource(leagueId: String): LeagueStandingsSource {
                if (failNextRead) {
                    failNextRead = false
                    error("検証用の読み込み失敗")
                }
                return repository.standingsSource(leagueId)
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

    private fun prepareHistory(scope: CoroutineScope, deletion: Boolean = false) {
        if (preparingHistory || state.screen != Screen.SCORES || !state.canEdit) return
        preparingHistory = true
        scope.launch {
            try {
                val scores = listOf(35000, 40000, 15000, 10000)
                val record = MatchRecord(
                    Uuid.random().toString(), Clock.System.now().toEpochMilliseconds(), INITIAL_LEAGUE_ID, INITIAL_RULE_ID,
                    Seat.entries.mapIndexed { index, seat -> SeatScore(seat, state.players[index].id, scores[index]) },
                )
                if (deletion) {
                    deletionFixture = prepareDeletion(record)
                } else {
                    check(repository.save(record) == SaveResult.SAVED)
                    uncertainCorrectionId = record.id
                }
                state.back()
                state.discardScore()
                state.openHistory()
                deletionFixture?.let { state.openHistoryMatch(it.target.id, HistoryListPosition(12, 0)) }
            } finally {
                preparingHistory = false
            }
        }
    }

    private suspend fun prepareDeletion(record: MatchRecord): DeletionFixture {
        val noon = Instant.parse("2026-12-07T03:00:00Z").toEpochMilliseconds()
        val day = List(16) { index ->
            record.copy(id = "${record.id}-$index", playedAtMillis = noon + index * 60_000L)
        }
        for (match in day) check(repository.save(match) == SaveResult.SAVED)
        return DeletionFixture(day[4], listOf(day[3], day[5]))
    }

    @Composable
    fun Content(scope: CoroutineScope, hostId: String, onRecreate: () -> Unit) {
        if (!ready || preparingHistory) {
            Text("検証の準備中", modifier = Modifier.safeDrawingPadding())
            return
        }

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            if (state.screen == Screen.SCORES) {
                when (state.saveState) {
                    SaveState.IDLE -> {
                        Button(onClick = {
                            scope.launch {
                                if (preparingHistory || state.screen != Screen.SCORES || !state.canEdit) return@launch
                                state.back()
                                state.discardScore()
                                failNextRead = true
                                state.openHistory()
                            }
                        }) { Text("履歴の読み込み失敗を再現する") }
                        Button(onClick = { prepareHistory(scope) }) {
                            Text("訂正の成否不明を再現する")
                        }
                        Button(onClick = { prepareHistory(scope, deletion = true) }) {
                            Text("削除と照合の画面再生成を試す")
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
            DeletionRecreationControls(hostId, onRecreate)
            App(state, scope)
        }
    }

    @Composable
    private fun DeletionRecreationControls(hostId: String, onRecreate: () -> Unit) {
        val phase = state.deletionState ?: return
        if (deletionFixture == null || (phase != DeletionState.DELETING && phase != DeletionState.CHECKING)) return
        if (phase != recreatingPhase) {
            Button(onClick = {
                recreatingPhase = phase
                previousHost = hostId
                onRecreate()
            }) { Text("画面を作り直す") }
        } else if (hostId != previousHost) {
            val deleting = phase == DeletionState.DELETING
            Text(if (deleting) "新しい画面で削除中" else "新しい画面で照合中")
            Button(onClick = {
                if (deleting) deletionGate.complete(Unit) else deletionLookupGate.complete(Unit)
            }) { Text(if (deleting) "削除を進める" else "照合を進める") }
        }
    }
}
