// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class CorrectionState { EDITING, SAVING, RETRY, UNKNOWN, CHECKING, CONFLICT, RELOADING, RELOAD_FAILED }

@OptIn(ExperimentalFoundationApi::class)
internal class MatchCorrectionState(match: SavedMatch, players: List<Player>) {
    private val ordered = match.seats.sortedBy { it.seat }
    private val rule = match.rule
    private val original = MatchRecord(
        match.id, match.savedAtMillis, INITIAL_LEAGUE_ID, rule.id,
        ordered.map { SeatScore(it.seat, it.player.id, it.score) },
    )
    private val playersById = (players + ordered.map { it.player }).associateBy { it.id }
    val candidates = playersById.values.toList()
    private val names = playersById.mapValues { (_, player) -> player.name }

    val fields = ordered.map { TextFieldState(it.score.toString()) }
    var seats by mutableStateOf(ordered.map { it.player.id })
        private set
    var state by mutableStateOf(CorrectionState.EDITING)
    var showDiscard by mutableStateOf(false)
    var pending: MatchCorrection? = null

    private var confirmation by mutableStateOf(ScoreConfirmation())
    private var confirmedTexts by mutableStateOf(ordered.map { it.score.toString() })
    private var confirmedSeats by mutableStateOf(emptyList<SeatScore>())
    private var editedPlayers by mutableStateOf(List(Seat.entries.size) { false })

    val canEdit: Boolean
        get() = !showDiscard && (state == CorrectionState.EDITING || state == CorrectionState.RETRY)
    val hasChanges: Boolean
        get() = ordered.indices.any { index ->
            seats[index] != ordered[index].player.id || fields[index].text.toString() != ordered[index].score.toString()
        }
    private val editedScores: List<Boolean>
        get() = fields.mapIndexed { index, field ->
            field.undoState.canUndo || field.undoState.canRedo || field.text.toString() != confirmedTexts[index]
        }
    val visibleConfirmation: ScoreConfirmation
        get() = confirmation.afterEdits(editedScores, editedPlayers)
    val canSave: Boolean
        get() = canEdit && confirmedSeats.isNotEmpty() && confirmedSeats != original.seats &&
            editedPlayers.none { it } && editedScores.none { it }

    fun select(seat: Int, player: String) {
        if (!canEdit || player !in playersById) return
        val updated = assignPlayer(seats, seat, player).map { checkNotNull(it) }
        editedPlayers = seats.indices.map { editedPlayers[it] || seats[it] != updated[it] }
        seats = updated
    }

    fun confirm() {
        if (!canEdit) return
        val scores = fields.map { it.text.toString() }
        confirmedTexts = scores
        confirmedSeats = emptyList()
        editedPlayers = List(Seat.entries.size) { false }
        fields.forEach { it.undoState.clearHistory() }
        val inputError = confirmScoreFields(scores, seats)
        if (inputError != null) {
            confirmation = inputError
            return
        }

        val parsed = scores.map(String::toInt)
        confirmation = confirmValidScores(parsed, seats, names, rule.points)
        if (confirmation.rows.isNotEmpty()) {
            confirmedSeats = Seat.entries.mapIndexed { index, seat -> SeatScore(seat, seats[index], parsed[index]) }
        }
    }

    fun request(): MatchCorrection = MatchCorrection(original, confirmedSeats)

    fun savedSeats(correction: MatchCorrection): List<SavedMatchSeat> =
        correction.seats.map { SavedMatchSeat(it.seat, playersById.getValue(it.playerId), it.score) }
}
