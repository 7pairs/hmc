// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.datetime.TimeZone

internal enum class Screen { LOADING, LOAD_FAILED, PLAYERS, SCORES, HISTORY, STANDINGS }
internal enum class SaveState { IDLE, WORKING, SAVED, FAILED, UNKNOWN, CHECKING, CONFLICT }

internal data class ChronicleTaskDraft(
    val fields: List<TextFieldState>,
    val seats: List<String?>,
    val confirmation: ScoreConfirmation,
    val confirmedTexts: List<String>,
    val confirmedSeats: List<SeatScore>,
    val confirmedRuleId: String?,
    val editedPlayers: List<Boolean>,
    val pending: MatchRecord?,
    val saveState: SaveState,
    val showRegistration: Boolean,
)

@OptIn(ExperimentalFoundationApi::class)
class ChronicleState internal constructor(
    private val repository: ChronicleRepository,
    private val newId: () -> String,
    private val now: () -> Long,
    draft: ChronicleTaskDraft? = null,
    private val historyTimeZone: () -> TimeZone = { TimeZone.currentSystemDefault() },
) {
    internal val fields = draft?.fields ?: Seat.entries.map { TextFieldState() }
    internal var screen by mutableStateOf(Screen.LOADING)
        private set
    internal var players by mutableStateOf(emptyList<Player>())
        private set
    internal var seats by mutableStateOf(draft?.seats ?: List<String?>(Seat.entries.size) { null })
        private set
    internal var saveState by mutableStateOf(when (val saved = draft?.saveState) {
        SaveState.WORKING, SaveState.CHECKING -> SaveState.UNKNOWN
        null -> SaveState.IDLE
        else -> saved
    })
        private set
    internal var nameResult by mutableStateOf<NameResult?>(null)
        private set
    internal var playerSaveVersion by mutableIntStateOf(0)
        private set
    internal var writingPlayer by mutableStateOf(false)
        private set
    internal var history by mutableStateOf<HistoryLoad>(HistoryLoad.Loading)
        private set
    internal var standings by mutableStateOf<StandingsLoad>(StandingsLoad.Loading)
        private set
    internal var selectedHistoryMatch by mutableStateOf<HistoryMatch?>(null)
        private set
    internal var historyListPosition = HistoryListPosition()
        private set
    internal var historyReturnMatchId: String? = null
        private set
    internal var correction by mutableStateOf<MatchCorrectionState?>(null)
        private set
    internal var correctionSaved by mutableStateOf(false)
        private set
    private var historyRequest = 0
    private var standingsRequest = 0
    private var loadingPlayers = false
    private var resumeRegistration = draft?.showRegistration == true
    private var confirming by mutableStateOf(false)
    private var confirmation by mutableStateOf(draft?.confirmation ?: ScoreConfirmation())
    private var confirmedTexts by mutableStateOf(draft?.confirmedTexts ?: emptyList())
    private var confirmedSeats by mutableStateOf(draft?.confirmedSeats ?: emptyList())
    private var confirmedRuleId by mutableStateOf(draft?.confirmedRuleId)
    private var editedPlayers by mutableStateOf(draft?.editedPlayers ?: List(Seat.entries.size) { false })
    private var pending: MatchRecord? = draft?.pending

    internal fun taskDraft(): ChronicleTaskDraft = ChronicleTaskDraft(
        fields = fields,
        seats = seats,
        confirmation = if (confirming) ScoreConfirmation() else confirmation,
        confirmedTexts = confirmedTexts,
        confirmedSeats = confirmedSeats,
        confirmedRuleId = confirmedRuleId,
        editedPlayers = editedPlayers,
        pending = pending,
        saveState = saveState,
        showRegistration = screen == Screen.PLAYERS || resumeRegistration,
    )

    internal val canEdit: Boolean
        get() = !confirming && when (saveState) {
            SaveState.IDLE, SaveState.SAVED, SaveState.FAILED -> true
            else -> false
        }
    internal val visibleConfirmation: ScoreConfirmation
        get() {
            val visible = confirmation.afterEdits(
                fields.map { it.undoState.canUndo || it.undoState.canRedo },
                editedPlayers,
            )
            return visible.copy(rows = visible.rows.mapIndexed { i, row ->
                row.copy(name = players.firstOrNull { it.id == seats[i] }?.name ?: row.name)
            })
        }
    internal val canSave: Boolean
        get() = screen == Screen.SCORES && canEdit && confirmedRuleId != null &&
            !editedPlayers.any { it } && fields.withIndex().none { (index, field) ->
                field.undoState.canUndo || field.undoState.canRedo || field.text.toString() != confirmedTexts[index]
            }

    internal suspend fun loadPlayers() {
        if (loadingPlayers || screen !in setOf(Screen.LOADING, Screen.LOAD_FAILED)) return
        loadingPlayers = true
        screen = Screen.LOADING
        try {
            players = repository.players()
            screen = if (resumeRegistration || players.size < Seat.entries.size) Screen.PLAYERS else Screen.SCORES
            resumeRegistration = false
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            screen = Screen.LOAD_FAILED
        } finally {
            loadingPlayers = false
        }
    }

    internal fun showPlayers() {
        if (screen == Screen.SCORES && canEdit) {
            nameResult = null
            screen = Screen.PLAYERS
        }
    }

    internal fun showScores() {
        if (screen == Screen.PLAYERS && !writingPlayer && players.size >= Seat.entries.size) {
            screen = Screen.SCORES
        }
    }

    val isShowingStandings: Boolean
        get() = screen == Screen.STANDINGS

    internal suspend fun openStandings() {
        if (screen != Screen.SCORES || !canEdit) return
        screen = Screen.STANDINGS
        loadStandings()
    }

    internal suspend fun retryStandings() {
        if (!isShowingStandings || standings != StandingsLoad.Failed) return
        loadStandings()
    }

    private suspend fun loadStandings() {
        val request = ++standingsRequest
        standings = StandingsLoad.Loading
        val result = try {
            StandingsLoad.Ready(calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            StandingsLoad.Failed
        }
        if (isShowingStandings && request == standingsRequest) standings = result
    }

    fun backFromStandings() {
        if (!isShowingStandings) return
        screen = Screen.SCORES
        standings = StandingsLoad.Loading
    }

    val isShowingHistory: Boolean
        get() = screen == Screen.HISTORY

    internal suspend fun openHistory() {
        if (screen != Screen.SCORES || !canEdit) return
        screen = Screen.HISTORY
        loadHistory()
    }

    internal suspend fun retryHistory() {
        if (!isShowingHistory || history != HistoryLoad.Failed) return
        loadHistory()
    }

    private suspend fun loadHistory() {
        val request = ++historyRequest
        history = HistoryLoad.Loading
        val result = try {
            readHistory()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            HistoryLoad.Failed
        }
        if (isShowingHistory && request == historyRequest) {
            history = result
        }
    }

    private suspend fun readHistory(): HistoryLoad.Ready {
        val timeZone = historyTimeZone()
        return HistoryLoad.Ready(buildMatchHistory(repository.history(INITIAL_LEAGUE_ID), timeZone))
    }

    internal fun openHistoryMatch(id: String, position: HistoryListPosition) {
        if (!isShowingHistory || selectedHistoryMatch != null) return
        val ready = history as? HistoryLoad.Ready ?: return
        val match = ready.days.asSequence().flatMap { it.matches }.firstOrNull { it.id == id } ?: return
        historyListPosition = position
        historyReturnMatchId = null
        correctionSaved = false
        selectedHistoryMatch = match
    }

    internal fun finishHistoryReturn(matchId: String) {
        if (historyReturnMatchId == matchId) historyReturnMatchId = null
    }

    internal fun openCorrection() {
        val match = selectedHistoryMatch ?: return
        if (correction != null) return
        correctionSaved = false
        correction = MatchCorrectionState(match.saved, players)
    }

    internal suspend fun saveCorrection() {
        val editor = correction ?: return
        if (!editor.canSave) return
        val request = editor.request()
        editor.pending = request
        editor.state = CorrectionState.SAVING
        applyCorrectionResult(editor, request, repository.correct(request))
    }

    internal suspend fun reconcileCorrection() {
        val editor = correction ?: return
        if (editor.state != CorrectionState.UNKNOWN) return
        val request = checkNotNull(editor.pending)
        editor.state = CorrectionState.CHECKING
        applyCorrectionResult(editor, request, repository.reconcileCorrection(request))
    }

    private fun applyCorrectionResult(editor: MatchCorrectionState, request: MatchCorrection, result: CorrectionResult) {
        if (result != CorrectionResult.UNKNOWN) editor.pending = null
        when (result) {
            CorrectionResult.SAVED -> {
                val updated = checkNotNull(selectedHistoryMatch).withSeats(editor.savedSeats(request))
                val ready = history as HistoryLoad.Ready
                history = HistoryLoad.Ready(ready.days.map { day ->
                    if (day.date == updated.date) {
                        day.copy(matches = day.matches.map { if (it.id == updated.id) updated else it })
                    } else {
                        day
                    }
                })
                selectedHistoryMatch = updated
                correctionSaved = true
                correction = null
            }
            CorrectionResult.RETRY -> editor.state = CorrectionState.RETRY
            CorrectionResult.UNKNOWN -> editor.state = CorrectionState.UNKNOWN
            CorrectionResult.CONFLICT -> editor.state = CorrectionState.CONFLICT
        }
    }

    internal suspend fun reopenCorrection() {
        val editor = correction ?: return
        if (editor.state != CorrectionState.CONFLICT && editor.state != CorrectionState.RELOAD_FAILED) return
        val id = checkNotNull(selectedHistoryMatch).id
        editor.state = CorrectionState.RELOADING
        val ready = try {
            readHistory()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            editor.state = CorrectionState.RELOAD_FAILED
            return
        }
        history = ready
        selectedHistoryMatch = ready.days.asSequence().flatMap { it.matches }.firstOrNull { it.id == id }
        correction = null
    }

    internal fun dismissCorrectionDiscard() {
        correction?.showDiscard = false
    }

    internal fun discardCorrection() {
        if (correction?.showDiscard == true) correction = null
    }

    fun backFromHistory() {
        if (!isShowingHistory) return
        val editor = correction
        if (editor != null) {
            if (editor.canEdit) {
                if (editor.hasChanges) editor.showDiscard = true else correction = null
            }
            return
        }
        val match = selectedHistoryMatch
        if (match != null) {
            historyReturnMatchId = match.id
            correctionSaved = false
            selectedHistoryMatch = null
        } else {
            screen = Screen.SCORES
            history = HistoryLoad.Loading
            historyListPosition = HistoryListPosition()
            historyReturnMatchId = null
        }
    }

    internal suspend fun writePlayer(id: String?, name: String) {
        if (screen != Screen.PLAYERS || writingPlayer) return
        writingPlayer = true
        try {
            val result = repository.writePlayer(id, name.trim())
            if (result == NameResult.SAVED) {
                try {
                    players = repository.players()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    screen = Screen.LOAD_FAILED
                }
                playerSaveVersion++
            }
            nameResult = result
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            nameResult = NameResult.FAILED
        } finally {
            writingPlayer = false
        }
    }

    internal fun clearNameResult() {
        nameResult = null
    }

    internal fun select(seat: Int, player: String) {
        if (screen != Screen.SCORES || !canEdit || players.none { it.id == player }) return
        val updated = assignPlayer(seats, seat, player)
        editedPlayers = seats.indices.map { editedPlayers[it] || seats[it] != updated[it] }
        seats = updated
    }

    internal suspend fun confirm() {
        if (screen != Screen.SCORES || !canEdit) return
        confirming = true
        try {
            val scores = fields.map { it.text.toString() }
            val names = players.associate { it.id to it.name }
            val input = confirmScoreFields(scores, seats)
            confirmedRuleId = null
            confirmedSeats = emptyList()
            confirmedTexts = scores
            editedPlayers = List(Seat.entries.size) { false }
            fields.forEach { it.undoState.clearHistory() }
            if (input != null) {
                confirmation = input
                return
            }

            val rule = repository.currentRule()
            check(rule.calculation == M_LEAGUE_CALCULATION)
            val parsedScores = scores.map(String::toInt)
            val result = confirmValidScores(parsedScores, seats, names, rule.points)
            confirmation = result
            if (result.rows.isNotEmpty()) {
                confirmedRuleId = rule.id
                confirmedSeats = Seat.entries.mapIndexed { index, seat ->
                    SeatScore(seat, checkNotNull(seats[index]), parsedScores[index])
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            confirmation = ScoreConfirmation(calculationError = "計算ルールを読み込めませんでした。もう一度お試しください。")
        } finally {
            confirming = false
        }
    }

    internal suspend fun save() {
        if (!canSave) return
        val previous = pending
        val record = MatchRecord(
            id = previous?.id ?: newId(),
            savedAtMillis = previous?.savedAtMillis ?: now(),
            leagueId = INITIAL_LEAGUE_ID,
            ruleId = checkNotNull(confirmedRuleId),
            seats = confirmedSeats,
        )
        pending = record
        saveState = SaveState.WORKING
        applySaveResult(repository.save(record))
    }

    internal suspend fun reconcile() {
        if (saveState != SaveState.UNKNOWN) return
        saveState = SaveState.CHECKING
        applySaveResult(repository.reconcile(checkNotNull(pending)))
    }

    private fun applySaveResult(result: SaveResult) {
        saveState = when (result) {
            SaveResult.MISSING -> SaveState.FAILED
            SaveResult.UNKNOWN -> SaveState.UNKNOWN
            SaveResult.CONFLICT -> SaveState.CONFLICT
            SaveResult.SAVED -> {
                seats = List(Seat.entries.size) { null }
                editedPlayers = List(Seat.entries.size) { false }
                fields.forEach { field ->
                    field.edit { replace(0, length, "") }
                    field.undoState.clearHistory()
                }
                confirmation = ScoreConfirmation()
                confirmedTexts = emptyList()
                confirmedRuleId = null
                confirmedSeats = emptyList()
                pending = null
                SaveState.SAVED
            }
        }
    }
}
