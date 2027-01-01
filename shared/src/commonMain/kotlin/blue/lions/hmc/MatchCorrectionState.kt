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

internal sealed interface MatchRuleOptions {
    data object Loading : MatchRuleOptions
    data object Failed : MatchRuleOptions
    data class Ready(val rules: List<MatchRule>) : MatchRuleOptions
}

internal data class DepartingPenalty(val player: Player, val amount: Int, val canTransfer: Boolean)

@OptIn(ExperimentalFoundationApi::class)
internal class MatchCorrectionState(
    match: HistoryMatch,
    players: List<Player>,
    val timeZone: TimeZone,
) {
    val originalNumber = match.number
    private val ordered = match.saved.seats.sortedBy { it.seat }
    val originalRule = match.saved.rule
    private val originalDeposit = match.saved.remainingDeposits?.toString()
    private val original = match.saved.toMatchRecord()
    private val playersById = (players + ordered.map { it.player }).associateBy { it.id }
    val candidates = players
    private val names = playersById.mapValues { (_, player) -> player.name }

    val fields = ordered.map { TextFieldState(it.score.toString()) }
    private val originalPenalties = ordered.mapNotNull { seat ->
        seat.penaltyInTenths?.let { seat.player.id to it }
    }.toMap()
    val penalties = PenaltyDraft(originalPenalties.mapValues { (_, amount) -> formatDecimalPoints(amount.toLong()) })
    private val originalPlayerIds = original.seats.map { it.playerId }.toSet()
    var penaltyChoices by mutableStateOf<Map<String, String?>>(emptyMap())
        private set
    var showPenaltyConfirmation by mutableStateOf(false)
        private set
    var departingPenaltyError by mutableStateOf<String?>(null)
        private set
    var ruleOptions by mutableStateOf<MatchRuleOptions>(MatchRuleOptions.Loading)
    private val rules get() = (ruleOptions as? MatchRuleOptions.Ready)?.rules.orEmpty()
    var rule by mutableStateOf(originalRule)
        private set
    private var depositDraft by mutableStateOf(originalDeposit.orEmpty())
    val depositText: String? get() = depositDraft.takeIf { rule.calculation.usesDeposits }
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
    private data class ConfirmedMatch(val ruleId: String, val seats: List<SeatScore>)

    private var confirmed by mutableStateOf<ConfirmedMatch?>(null)
    private var editedPlayers by mutableStateOf(List(Seat.entries.size) { false })

    val canEdit: Boolean
        get() = !showDiscard && !showPenaltyConfirmation &&
            (state == CorrectionState.EDITING || state == CorrectionState.RETRY)
    private val seatsChanged: Boolean
        get() = ordered.indices.any { index ->
            seats[index] != ordered[index].player.id || fields[index].text.toString() != ordered[index].score.toString()
        }
    val dateChanged: Boolean get() = playedAtMillis != original.playedAtMillis
    val ruleChanged: Boolean get() = rule.id != originalRule.id
    private val scoreInputsChanged: Boolean
        get() = ruleChanged || seatsChanged || (rule.calculation.usesDeposits && depositDraft != originalDeposit)
    private val penaltiesChanged: Boolean
        get() = departingPenaltyPlayerIds.isNotEmpty() || original.seats.any { seat ->
            val input = penalties.text(seat.playerId)
            val amount = parsePenalty(input)
            (input.isNotEmpty() && amount == null) || amount != seat.penaltyInTenths
        }
    val hasChanges: Boolean get() = dateChanged || scoreInputsChanged || penaltiesChanged
    private val editedScores: List<Boolean>
        get() = fields.mapIndexed { index, field ->
            field.undoState.canUndo || field.undoState.canRedo || field.text.toString() != confirmedTexts[index]
        }
    val visibleConfirmation: ScoreConfirmation
        get() = confirmation.afterEdits(editedScores, editedPlayers)
    val canSave: Boolean
        get() = canEdit && if (scoreInputsChanged) {
            val current = confirmed
            current != null && (dateChanged || ruleChanged || penaltiesChanged ||
                current.seats != original.seats.map { it.copy(penaltyInTenths = null) }) &&
                editedPlayers.none { it } && editedScores.none { it }
        } else {
            dateChanged || penaltiesChanged
        }

    private val departingPenaltyPlayerIds: Set<String>
        get() = (originalPenalties.keys + penalties.texts.keys) - seats.toSet()

    val departingPenalties: List<DepartingPenalty>
        get() = departingPenaltyPlayerIds.mapNotNull { id ->
            val editedAmount = parsePenalty(penalties.text(id))
            val amount = editedAmount ?: originalPenalties[id] ?: return@mapNotNull null
            DepartingPenalty(playersById.getValue(id), amount, editedAmount != null)
        }

    val penaltyTargets: List<Player>
        get() = seats.filter { it !in originalPlayerIds }.map(playersById::getValue)

    val canConfirmPenalties: Boolean
        get() = showPenaltyConfirmation && departingPenalties.all { it.player.id in penaltyChoices }

    fun changePenalty(playerId: String, text: String) {
        if (!canEdit || playerId !in seats || text == penalties.text(playerId)) return
        penalties.change(playerId, text)
        penaltyChoices = emptyMap()
        departingPenaltyError = null
    }

    fun preparePenalties(): Boolean {
        if (!penalties.validate(seats)) return false
        val invalidDeparted = departingPenaltyPlayerIds.filter { id ->
            penalties.text(id).isNotEmpty() && parsePenalty(penalties.text(id)) == null
        }
        departingPenaltyError = invalidDeparted.takeIf { it.isNotEmpty() }?.let { ids ->
            val names = ids.joinToString("、") { playersById.getValue(it).name }
            "$names を席に割り当て直して、減点の入力を確認してください。"
        }
        if (departingPenaltyError != null) return false
        showPenaltyConfirmation = departingPenalties.any { it.player.id !in penaltyChoices }
        return !showPenaltyConfirmation
    }

    fun choosePenalty(playerId: String, targetId: String?) {
        if (!showPenaltyConfirmation) return
        val departure = departingPenalties.find { it.player.id == playerId } ?: return
        if (targetId != null && (!departure.canTransfer || penaltyTargets.none { it.id == targetId } ||
                penalties.text(targetId).isNotEmpty() || penaltyChoices.any { it.key != playerId && it.value == targetId })
        ) return
        penaltyChoices = penaltyChoices + (playerId to targetId)
    }

    fun dismissPenalties() {
        showPenaltyConfirmation = false
        penaltyChoices = emptyMap()
    }

    fun confirmPenalties(): Boolean {
        if (!canConfirmPenalties) return false
        showPenaltyConfirmation = false
        return true
    }

    fun clearDepartingPenaltyInputs() {
        departingPenaltyPlayerIds.forEach { penalties.change(it, "") }
        penaltyChoices = emptyMap()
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
        if (updated != seats) {
            penaltyChoices = emptyMap()
            departingPenaltyError = null
        }
        editedPlayers = seats.indices.map { editedPlayers[it] || seats[it] != updated[it] }
        seats = updated
    }

    fun selectRule(rule: MatchRule) {
        if (!canEdit || rule !in rules || rule.id == this.rule.id) return
        this.rule = rule
        invalidateConfirmation()
    }

    fun changeDeposit(text: String) {
        if (!canEdit || depositText == null || text == depositText || !isDepositInput(text)) return
        depositDraft = text
        invalidateConfirmation()
    }

    private fun invalidateConfirmation() {
        confirmed = null
        confirmation = visibleConfirmation.copy(rows = emptyList(), calculationError = null, depositError = null)
    }

    fun confirm() {
        if (!canEdit) return
        val scores = fields.map { it.text.toString() }
        val deposit = depositText
        confirmedTexts = scores
        confirmed = null
        editedPlayers = List(Seat.entries.size) { false }
        fields.forEach { it.undoState.clearHistory() }
        val inputError = confirmScoreFields(scores, seats, deposit)
        if (inputError != null) {
            confirmation = inputError
            return
        }

        val parsed = scores.map(String::toInt)
        confirmation = confirmValidScores(parsed, seats, names, rule.points, rule.calculation, deposit?.toInt())
        if (confirmation.rows.isNotEmpty()) {
            confirmed = ConfirmedMatch(rule.id, Seat.entries.mapIndexed { index, seat ->
                SeatScore(seat, seats[index], parsed[index])
            })
        }
    }

    fun request(): MatchCorrection {
        val current = if (scoreInputsChanged) checkNotNull(confirmed) else ConfirmedMatch(originalRule.id, original.seats)
        val transferred = departingPenalties.mapNotNull { penalty ->
            penaltyChoices[penalty.player.id]?.let { it to penalty.amount }
        }.toMap()
        val updated = current.seats.map { seat ->
            seat.copy(penaltyInTenths = transferred[seat.playerId] ?: parsePenalty(penalties.text(seat.playerId)))
        }
        return MatchCorrection(original, updated, playedAtMillis, current.ruleId)
    }

    fun savedRule(correction: MatchCorrection): MatchRule =
        if (correction.ruleId == originalRule.id) originalRule else rules.first { it.id == correction.ruleId }

    fun savedSeats(correction: MatchCorrection): List<SavedMatchSeat> =
        correction.seats.map { SavedMatchSeat(it.seat, playersById.getValue(it.playerId), it.score, it.penaltyInTenths) }
}
