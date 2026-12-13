// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.datetime.TimeZone

internal enum class CorrectionState { EDITING, SAVING, RETRY, UNKNOWN, CHECKING, CONFLICT, RELOADING, RELOAD_FAILED }

@OptIn(ExperimentalFoundationApi::class)
internal class MatchCorrectionState(
    match: HistoryMatch,
    players: List<Player>,
    val timeZone: TimeZone,
) {
    val originalNumber = match.number
    private val ordered = match.saved.seats.sortedBy { it.seat }
    val rule = match.saved.rule
    private val originalDeposit = match.saved.remainingDeposits?.toString()
    private val original = MatchRecord(
        match.id, match.saved.savedAtMillis, match.saved.leagueId, rule.id,
        ordered.map { SeatScore(it.seat, it.player.id, it.score) },
        match.saved.playedAtMillis,
    )
    private val playersById = (players + ordered.map { it.player }).associateBy { it.id }
    val candidates = players
    private val names = playersById.mapValues { (_, player) -> player.name }

    val fields = ordered.map { TextFieldState(it.score.toString()) }
    var depositText by mutableStateOf(originalDeposit)
        private set
    var seats by mutableStateOf(ordered.map { it.player.id })
        private set
    var state by mutableStateOf(CorrectionState.EDITING)
    var showDiscard by mutableStateOf(false)
    var pending: MatchCorrection? = null
    var playedAtMillis by mutableStateOf(original.playedAtMillis)
        private set
    var dateSaveError by mutableStateOf(false)
        private set

    private var confirmation by mutableStateOf(ScoreConfirmation())
    private var confirmedTexts by mutableStateOf(ordered.map { it.score.toString() })
    private var confirmedSeats by mutableStateOf(emptyList<SeatScore>())
    private var editedPlayers by mutableStateOf(List(Seat.entries.size) { false })
    private var depositEdited by mutableStateOf(false)

    val canEdit: Boolean
        get() = !showDiscard && (state == CorrectionState.EDITING || state == CorrectionState.RETRY)
    private val seatsChanged: Boolean
        get() = ordered.indices.any { index ->
            seats[index] != ordered[index].player.id || fields[index].text.toString() != ordered[index].score.toString()
        }
    val dateChanged: Boolean get() = playedAtMillis != original.playedAtMillis
    val hasChanges: Boolean get() = dateChanged || seatsChanged || depositText != originalDeposit
    private val editedScores: List<Boolean>
        get() = fields.mapIndexed { index, field ->
            field.undoState.canUndo || field.undoState.canRedo || field.text.toString() != confirmedTexts[index]
        }
    val visibleConfirmation: ScoreConfirmation
        get() = confirmation.afterEdits(editedScores, editedPlayers)
    val canSave: Boolean
        get() = canEdit && !depositEdited && if (seatsChanged || depositText != originalDeposit) {
            confirmedSeats.isNotEmpty() && (dateChanged || confirmedSeats != original.seats) &&
                editedPlayers.none { it } && editedScores.none { it }
        } else {
            dateChanged
        }

    fun changeDate(millis: Long) {
        if (!canEdit) return
        playedAtMillis = millis
        dateSaveError = false
    }

    fun checkDateForSave(now: Long): Boolean {
        dateSaveError = dateChanged && playedAtMillis > now
        return !dateSaveError
    }

    fun select(seat: Int, player: String) {
        if (!canEdit || candidates.none { it.id == player }) return
        val updated = assignPlayer(seats, seat, player).map { checkNotNull(it) }
        editedPlayers = seats.indices.map { editedPlayers[it] || seats[it] != updated[it] }
        seats = updated
    }

    fun changeDeposit(text: String) {
        if (!canEdit || depositText == null || text == depositText || !isDepositInput(text)) return
        depositText = text
        depositEdited = true
        confirmedSeats = emptyList()
        confirmation = visibleConfirmation.copy(rows = emptyList(), calculationError = null, depositError = null)
    }

    fun confirm() {
        if (!canEdit) return
        val scores = fields.map { it.text.toString() }
        confirmedTexts = scores
        confirmedSeats = emptyList()
        editedPlayers = List(Seat.entries.size) { false }
        fields.forEach { it.undoState.clearHistory() }
        val inputError = confirmScoreFields(scores, seats, depositText)
        if (inputError != null) {
            confirmation = inputError
            return
        }

        val parsed = scores.map(String::toInt)
        confirmation = confirmValidScores(parsed, seats, names, rule.points, rule.method, depositText?.toInt())
        if (confirmation.rows.isNotEmpty()) {
            depositEdited = false
            confirmedSeats = Seat.entries.mapIndexed { index, seat -> SeatScore(seat, seats[index], parsed[index]) }
        }
    }

    fun request(): MatchCorrection =
        MatchCorrection(original, if (seatsChanged) confirmedSeats else original.seats, playedAtMillis)

    fun savedSeats(correction: MatchCorrection): List<SavedMatchSeat> =
        correction.seats.map { SavedMatchSeat(it.seat, playersById.getValue(it.playerId), it.score) }
}
