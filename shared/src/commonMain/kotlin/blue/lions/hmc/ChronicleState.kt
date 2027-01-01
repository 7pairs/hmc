// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

internal enum class Screen { LOADING, LOAD_FAILED, LEAGUES, LEAGUE_NAME, LEAGUE_RULE, RULES, PLAYERS, PLAYER_NAME, MEMBER_PICKER, SCORES, HISTORY, STANDINGS }
internal enum class SaveState { IDLE, WORKING, SAVED, FAILED, UNKNOWN, CHECKING, CONFLICT, DELETED }
internal enum class DeletionState {
    DELETING, CHECKING, RETRY, UNKNOWN, CONFLICT, RELOADING, RELOAD_FAILED;

    val isBusy: Boolean get() = this == DELETING || this == CHECKING || this == RELOADING
}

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
    val leagueId: String?,
    val showingScores: Boolean?,
    val specifiedPlayedAtMillis: Long? = null,
    val dateSaveError: Boolean = false,
    val initialRuleId: String? = null,
    val appliedRuleId: String? = null,
    val depositText: String = "0",
    val penaltyTexts: Map<String, String> = emptyMap(),
    val penaltiesExpanded: Boolean = false,
)

@OptIn(ExperimentalFoundationApi::class)
class ChronicleState internal constructor(
    private val repository: ChronicleRepository,
    private val newId: () -> String,
    private val now: () -> Long,
    draft: ChronicleTaskDraft? = null,
    private val historyTimeZone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    private val historyDisplayStorage: HistoryDisplayStorage? = null,
    private val csvOrderStorage: CsvOrderStorage? = null,
) {
    internal val fields = draft?.fields ?: Seat.entries.map { TextFieldState() }
    internal val penalties = PenaltyDraft(draft?.penaltyTexts.orEmpty(), draft?.penaltiesExpanded == true)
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
    internal var editingPlayer by mutableStateOf<Player?>(null)
        private set
    internal var writingPlayer by mutableStateOf(false)
        private set
    internal var history by mutableStateOf<HistoryLoad>(HistoryLoad.Loading)
        private set
    internal var historyPlayerDisplay by mutableStateOf(
        historyDisplayStorage?.read()?.let { value ->
            HistoryPlayerDisplay.entries.firstOrNull { it.storedValue == value }
        } ?: HistoryPlayerDisplay.TOP,
    )
        private set
    internal var standings by mutableStateOf<StandingsLoad>(StandingsLoad.Loading)
        private set
    internal var selectedHistoryMatch by mutableStateOf<HistoryMatch?>(null)
        private set
    internal var csvExport by mutableStateOf<CsvExportState?>(null)
        private set
    internal var historyListPosition = HistoryListPosition()
        private set
    internal var historyReturnMatchId: String? = null
        private set
    internal var correction by mutableStateOf<MatchCorrectionState?>(null)
        private set
    internal var correctionSaved by mutableStateOf(false)
        private set
    internal var deletionState by mutableStateOf<DeletionState?>(null)
        private set
    internal var showDeletionConfirmation by mutableStateOf(false)
        private set
    internal var deletionSucceeded by mutableStateOf(false)
        private set
    private var pendingDeletion: MatchRecord? = null
    private var deletionReturnCandidates: List<String>? = null
    private var historyRequest = 0
    private var standingsRequest = 0
    private var memberRequest = 0
    private var matchEditorSequence = 0
    private var loadingLeagues = false
    private var restoring = draft
    internal var leagues by mutableStateOf(emptyList<LeagueSummary>())
        private set
    internal var activeLeague by mutableStateOf<LeagueSummary?>(null)
        private set
    internal var creatingLeague by mutableStateOf(false)
        private set
    internal var rules by mutableStateOf(emptyList<MatchRule>())
        private set
    internal val ruleManagement = RuleManagementState(repository, newId) { rules = it }
    internal var defaultRule by mutableStateOf<MatchRule?>(null)
        private set
    internal var leagueRuleSelection by mutableStateOf<MatchRule?>(null)
        private set
    internal var leagueRuleOptions by mutableStateOf<MatchRuleOptions>(MatchRuleOptions.Loading)
        private set
    private var leagueRuleRequest = 0
    internal var leagueRuleSaveFailed by mutableStateOf(false)
        private set
    internal val canSaveLeagueRule: Boolean
        get() = screen == Screen.LEAGUE_RULE && !writingPlayer && leagueRuleOptions is MatchRuleOptions.Ready
    private var initialRuleId = draft?.initialRuleId
    internal var appliedRule by mutableStateOf<MatchRule?>(null)
        private set
    internal var scoreRuleOptions by mutableStateOf<MatchRuleOptions>(MatchRuleOptions.Loading)
        private set
    internal var depositText by mutableStateOf(draft?.depositText ?: "0")
        private set
    internal var scoreOpenFailed by mutableStateOf(false)
        private set
    internal var availablePlayers by mutableStateOf<List<Player>?>(null)
        private set
    internal var memberLoadFailed by mutableStateOf(false)
        private set
    internal var memberSaveFailed by mutableStateOf(false)
        private set
    internal var rosterReadFailed by mutableStateOf(false)
        private set
    internal var showScoreDiscard by mutableStateOf(false)
        private set
    internal var dateEditor by mutableStateOf<MatchDateEditor?>(null)
        private set
    internal var specifiedPlayedAtMillis by mutableStateOf(draft?.specifiedPlayedAtMillis)
        private set
    internal var dateSaveError by mutableStateOf(draft?.dateSaveError ?: false)
        private set
    private var confirmation by mutableStateOf(draft?.confirmation ?: ScoreConfirmation())
    private var confirmedTexts by mutableStateOf(draft?.confirmedTexts ?: emptyList())
    private var confirmedSeats by mutableStateOf(draft?.confirmedSeats ?: emptyList())
    private var confirmedRuleId by mutableStateOf(draft?.confirmedRuleId)
    private var editedPlayers by mutableStateOf(draft?.editedPlayers ?: List(Seat.entries.size) { false })
    private var pending: MatchRecord? = draft?.pending

    internal fun taskDraft(): ChronicleTaskDraft = ChronicleTaskDraft(
        fields = fields,
        seats = seats,
        confirmation = confirmation,
        confirmedTexts = confirmedTexts,
        confirmedSeats = confirmedSeats,
        confirmedRuleId = confirmedRuleId,
        editedPlayers = editedPlayers,
        pending = pending,
        saveState = saveState,
        leagueId = restoring?.leagueId ?: activeLeague?.id,
        showingScores = if (restoring != null) restoring?.showingScores else screen == Screen.SCORES,
        specifiedPlayedAtMillis = specifiedPlayedAtMillis,
        dateSaveError = dateSaveError,
        initialRuleId = initialRuleId,
        appliedRuleId = appliedRule?.id ?: restoring?.appliedRuleId,
        depositText = depositText,
        penaltyTexts = penalties.texts,
        penaltiesExpanded = penalties.expanded,
    )

    internal val canEdit: Boolean
        get() = !showScoreDiscard && when (saveState) {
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

    internal suspend fun loadLeagues() {
        if (loadingLeagues || screen !in setOf(Screen.LOADING, Screen.LOAD_FAILED, Screen.LEAGUES)) return
        loadingLeagues = true
        screen = Screen.LOADING
        var restoredStandings = false
        var restoredScoreEditor: Int? = null
        try {
            val loaded = repository.leagues()
            val draft = restoring
            val restoreScores = draft?.showingScores ?: (draft != null && (
                draft.pending != null || draft.seats.any { it != null } || draft.fields.any { it.text.isNotEmpty() } ||
                    draft.specifiedPlayedAtMillis != null || draft.appliedRuleId != null || draft.depositText != "0"
            ))
            val leagueId = if (draft?.showingScores == null && restoreScores) {
                draft?.pending?.leagueId ?: INITIAL_LEAGUE_ID
            } else {
                draft?.leagueId
            }
            val pendingLeagueId = draft?.pending?.leagueId
            val league = loaded.firstOrNull { it.id == leagueId }
                ?.takeIf { pendingLeagueId == null || pendingLeagueId == it.id }
            if (restoreScores && league != null) {
                players = repository.leaguePlayers(league.id)
                val savedDraft = checkNotNull(draft)
                initialRuleId = savedDraft.initialRuleId ?: INITIAL_RULE_ID
                val appliedId = savedDraft.appliedRuleId ?: savedDraft.pending?.ruleId
                    ?: savedDraft.confirmedRuleId ?: INITIAL_RULE_ID
                appliedRule = checkNotNull(repository.ruleVersion(appliedId))
                activeLeague = league
                restoredScoreEditor = ++matchEditorSequence
                screen = Screen.SCORES
            } else {
                rules = repository.rules()
                resetScore()
                activeLeague = league
                restoredStandings = league != null
                screen = if (restoredStandings) Screen.STANDINGS else Screen.LEAGUES
            }
            leagues = loaded
            restoring = null
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            screen = Screen.LOAD_FAILED
        } finally {
            loadingLeagues = false
        }
        if (restoredStandings) loadStandings()
        if (screen == Screen.SCORES && restoredScoreEditor == matchEditorSequence) loadScoreRules()
    }

    internal suspend fun openLeague(leagueId: String) {
        if (screen != Screen.LEAGUES) return
        val league = leagues.firstOrNull { it.id == leagueId } ?: return
        resetScore()
        activeLeague = league
        players = emptyList()
        screen = Screen.STANDINGS
        loadStandings()
    }

    internal fun openLeagueName(create: Boolean) {
        val source = if (create) Screen.LEAGUES else Screen.STANDINGS
        if (screen != source) return
        creatingLeague = create
        if (create) {
            val mLeague = rules.first { it.id == INITIAL_RULE_ID }.ruleId
            leagueRuleSelection = rules.filter { it.ruleId == mLeague }.maxBy { it.number }
        }
        nameResult = null
        screen = Screen.LEAGUE_NAME
    }

    internal fun openRuleManagement() {
        if (screen == Screen.LEAGUES) screen = Screen.RULES
    }

    internal suspend fun writeLeague(name: String) {
        if (screen != Screen.LEAGUE_NAME || writingPlayer) return
        val id = if (creatingLeague) newId() else checkNotNull(activeLeague).id
        writingPlayer = true
        try {
            val ruleId = if (creatingLeague) checkNotNull(leagueRuleSelection).id else INITIAL_RULE_ID
            nameResult = repository.writeLeague(id, name, creatingLeague, ruleId)
            if (nameResult == NameResult.SAVED) {
                activeLeague = activeLeague?.copy(name = name.trim())
                    ?: LeagueSummary(id, name.trim(), 0, 0)
                screen = Screen.STANDINGS
                loadStandings()
            }
        } finally {
            writingPlayer = false
        }
    }

    internal suspend fun openLeagueRule() {
        if (screen != Screen.STANDINGS || writingPlayer) return
        leagueRuleSelection = defaultRule ?: return
        val request = ++leagueRuleRequest
        leagueRuleSaveFailed = false
        leagueRuleOptions = if (rules.isEmpty()) MatchRuleOptions.Loading else MatchRuleOptions.Ready(rules)
        screen = Screen.LEAGUE_RULE
        if (leagueRuleOptions == MatchRuleOptions.Loading) loadLeagueRuleOptions(request)
    }

    internal suspend fun retryLeagueRuleOptions() {
        if (screen != Screen.LEAGUE_RULE || writingPlayer || leagueRuleOptions != MatchRuleOptions.Failed) return
        leagueRuleOptions = MatchRuleOptions.Loading
        loadLeagueRuleOptions(leagueRuleRequest)
    }

    private suspend fun loadLeagueRuleOptions(request: Int) {
        val options = readMatchRuleOptions()
        if (screen != Screen.LEAGUE_RULE || request != leagueRuleRequest) return
        leagueRuleOptions = options
        if (options is MatchRuleOptions.Ready) rules = options.rules
    }

    internal fun selectLeagueRule(rule: MatchRule) {
        if (writingPlayer || rule !in rules) return
        if (screen != Screen.LEAGUE_RULE && !(screen == Screen.LEAGUE_NAME && creatingLeague)) return
        leagueRuleSelection = rule
        leagueRuleSaveFailed = false
    }

    internal suspend fun saveLeagueRule() {
        if (!canSaveLeagueRule) return
        val leagueId = checkNotNull(activeLeague).id
        val rule = checkNotNull(leagueRuleSelection)
        writingPlayer = true
        try {
            leagueRuleSaveFailed = !repository.updateLeagueRule(leagueId, rule.id)
            if (!leagueRuleSaveFailed) returnToStandings()
        } finally {
            writingPlayer = false
        }
    }

    internal fun showPlayers() {
        if (screen == Screen.STANDINGS && standings is StandingsLoad.Ready) {
            nameResult = null
            rosterReadFailed = false
            screen = Screen.PLAYERS
        }
    }

    internal fun openPlayerName(player: Player?) {
        if (screen != Screen.PLAYERS || writingPlayer || (player != null && player !in players)) return
        editingPlayer = player
        nameResult = null
        screen = Screen.PLAYER_NAME
    }

    internal suspend fun showScores() {
        if (screen != Screen.STANDINGS || !canAddMatch || writingPlayer) return
        val league = checkNotNull(activeLeague)
        writingPlayer = true
        scoreOpenFailed = false
        try {
            val rule = repository.currentRule(league.id)
            if (screen != Screen.STANDINGS || activeLeague?.id != league.id) return
            resetScore()
            defaultRule = rule
            initialRuleId = rule.id
            appliedRule = rule
            matchEditorSequence++
            screen = Screen.SCORES
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            scoreOpenFailed = true
        } finally {
            writingPlayer = false
        }
        if (screen == Screen.SCORES) loadScoreRules()
    }

    internal suspend fun retryScoreRules() {
        if (screen != Screen.SCORES || !canEdit || scoreRuleOptions != MatchRuleOptions.Failed) return
        scoreRuleOptions = MatchRuleOptions.Loading
        loadScoreRules()
    }

    private suspend fun loadScoreRules() {
        val editor = matchEditorSequence
        val options = readMatchRuleOptions()
        if (screen != Screen.SCORES || matchEditorSequence != editor) return
        scoreRuleOptions = options
        if (options is MatchRuleOptions.Ready) rules = options.rules
    }

    internal val canAddMatch: Boolean
        get() = standings is StandingsLoad.Ready && players.size >= Seat.entries.size

    internal suspend fun openMemberPicker() {
        if (screen != Screen.PLAYERS || writingPlayer) return
        availablePlayers = null
        memberLoadFailed = false
        memberSaveFailed = false
        screen = Screen.MEMBER_PICKER
        loadMemberOptions()
    }

    internal suspend fun loadMemberOptions() {
        if (screen != Screen.MEMBER_PICKER) return
        val leagueId = checkNotNull(activeLeague).id
        val request = ++memberRequest
        memberLoadFailed = false
        try {
            val options = repository.players().filter { candidate -> players.none { it.id == candidate.id } }
            if (screen == Screen.MEMBER_PICKER && activeLeague?.id == leagueId && request == memberRequest) {
                availablePlayers = options
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (screen == Screen.MEMBER_PICKER && activeLeague?.id == leagueId && request == memberRequest) {
                memberLoadFailed = true
            }
        }
    }

    internal suspend fun addMembers(ids: Set<String>) {
        if (screen != Screen.MEMBER_PICKER || writingPlayer || ids.isEmpty()) return
        val leagueId = checkNotNull(activeLeague).id
        writingPlayer = true
        try {
            memberSaveFailed = !repository.addMembers(leagueId, ids)
            if (!memberSaveFailed) {
                readRoster(leagueId)
                screen = Screen.PLAYERS
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            memberSaveFailed = true
        } finally {
            writingPlayer = false
        }
    }

    val canUseSystemBack: Boolean
        get() = screen in setOf(Screen.STANDINGS, Screen.LEAGUE_NAME, Screen.LEAGUE_RULE, Screen.RULES,
            Screen.PLAYERS, Screen.PLAYER_NAME, Screen.MEMBER_PICKER, Screen.SCORES, Screen.HISTORY)

    internal val matchEditorToken: Int
        get() = if (screen == Screen.SCORES || correction != null || csvExport != null ||
            showDeletionConfirmation || deletionState != null
        ) {
            matchEditorSequence
        } else {
            0
        }

    internal suspend fun backFromMatchEditor(token: Int) {
        if (token != 0 && token == matchEditorToken) back()
    }

    suspend fun back() {
        if (dateEditor != null) {
            dismissDateEditor()
            return
        }
        if (writingPlayer) return
        when (screen) {
            Screen.STANDINGS -> {
                activeLeague = null
                standingsRequest++
                screen = Screen.LEAGUES
                loadLeagues()
            }
            Screen.LEAGUE_NAME -> if (creatingLeague) {
                screen = Screen.LEAGUES
                loadLeagues()
            } else {
                returnToStandings()
            }
            Screen.PLAYERS, Screen.LEAGUE_RULE -> returnToStandings()
            Screen.RULES -> if (ruleManagement.back()) {
                screen = Screen.LEAGUES
                loadLeagues()
            }
            Screen.MEMBER_PICKER, Screen.PLAYER_NAME -> screen = Screen.PLAYERS
            Screen.HISTORY -> backFromHistory()
            Screen.SCORES -> {
                if (showScoreDiscard) return
                val cannotReuseRequest = saveState == SaveState.CONFLICT || saveState == SaveState.DELETED
                if (!canEdit && !cannotReuseRequest) return
                if (seats.any { it != null } || fields.any { it.text.isNotEmpty() } ||
                    specifiedPlayedAtMillis != null || appliedRule?.id != initialRuleId || depositText != "0" ||
                    cannotReuseRequest
                ) {
                    showScoreDiscard = true
                } else {
                    returnToStandings()
                }
            }
            else -> Unit
        }
    }

    internal fun keepScore() {
        showScoreDiscard = false
    }

    internal suspend fun discardScore() {
        if (!showScoreDiscard) return
        resetScore()
        returnToStandings()
    }

    private suspend fun returnToStandings() {
        screen = Screen.STANDINGS
        loadStandings()
    }

    val isShowingStandings: Boolean
        get() = screen == Screen.STANDINGS

    internal suspend fun retryStandings() {
        if (!isShowingStandings || standings != StandingsLoad.Failed) return
        loadStandings()
    }

    private suspend fun loadStandings() {
        val leagueId = checkNotNull(activeLeague).id
        val request = ++standingsRequest
        standings = StandingsLoad.Loading
        defaultRule = null
        scoreOpenFailed = false
        val result = try {
            val source = repository.standingsSource(leagueId)
            val rule = repository.currentRule(leagueId)
            if (isShowingStandings && request == standingsRequest && activeLeague?.id == leagueId) {
                players = source.members
                defaultRule = rule
            }
            StandingsLoad.Ready(calculateLeagueStandings(source))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            StandingsLoad.Failed
        }
        if (isShowingStandings && request == standingsRequest && activeLeague?.id == leagueId) standings = result
    }

    val isShowingHistory: Boolean
        get() = screen == Screen.HISTORY

    internal fun selectHistoryPlayerDisplay(display: HistoryPlayerDisplay) {
        if (historyPlayerDisplay == display) return
        historyPlayerDisplay = display
        historyDisplayStorage?.write?.invoke(display.storedValue)
    }

    internal suspend fun openHistory() {
        if (!isShowingStandings) return
        screen = Screen.HISTORY
        loadHistory()
    }

    internal suspend fun retryHistory() {
        if (!isShowingHistory || history != HistoryLoad.Failed) return
        loadHistory()
    }

    private suspend fun loadHistory() {
        val leagueId = checkNotNull(activeLeague).id
        val request = ++historyRequest
        history = HistoryLoad.Loading
        val result = try {
            readHistory(leagueId)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            HistoryLoad.Failed
        }
        if (isShowingHistory && request == historyRequest && activeLeague?.id == leagueId) {
            if (result is HistoryLoad.Ready) resolveDeletionReturn(result)
            history = result
        }
    }

    private suspend fun readHistory(leagueId: String): HistoryLoad.Ready {
        val timeZone = historyTimeZone()
        val source = repository.standingsSource(leagueId)
        return HistoryLoad.Ready(buildMatchHistory(source.matches, timeZone), source.members)
    }

    internal fun openHistoryMatch(id: String, position: HistoryListPosition) {
        if (!isShowingHistory || selectedHistoryMatch != null || csvExport != null) return
        val ready = history as? HistoryLoad.Ready ?: return
        val match = ready.days.asSequence().flatMap { it.matches }.firstOrNull { it.id == id } ?: return
        historyListPosition = position
        historyReturnMatchId = null
        deletionReturnCandidates = null
        correctionSaved = false
        deletionSucceeded = false
        selectedHistoryMatch = match
    }

    internal fun openCsvExport(date: LocalDate, position: HistoryListPosition) {
        if (!isShowingHistory || selectedHistoryMatch != null || csvExport != null) return
        val league = activeLeague ?: return
        val ready = history as? HistoryLoad.Ready ?: return
        val day = ready.days.firstOrNull { it.date == date } ?: return
        historyListPosition = position
        historyReturnMatchId = null
        matchEditorSequence++
        csvExport = CsvExportState(league, day, ready.members, csvOrderStorage)
    }

    internal fun cancelCsvExport() {
        if (csvExport?.sharing == false) csvExport = null
    }

    internal fun finishHistoryReturn(matchId: String) {
        if (historyReturnMatchId == matchId) {
            historyReturnMatchId = null
            deletionReturnCandidates = null
        }
    }

    internal fun openDeletionConfirmation() {
        if (selectedHistoryMatch == null || correction != null || showDeletionConfirmation) return
        if (deletionState != null && deletionState != DeletionState.RETRY) return
        matchEditorSequence++
        showDeletionConfirmation = true
    }

    internal fun dismissDeletionConfirmation() {
        showDeletionConfirmation = false
    }

    internal suspend fun deleteHistoryMatch() {
        val match = selectedHistoryMatch ?: return
        if (!showDeletionConfirmation) return
        val record = match.saved.toMatchRecord()
        pendingDeletion = record
        showDeletionConfirmation = false
        deletionState = DeletionState.DELETING
        applyDeletionResult(match, repository.deleteMatch(record))
    }

    internal suspend fun reconcileDeletion() {
        val match = selectedHistoryMatch ?: return
        if (deletionState != DeletionState.UNKNOWN) return
        val record = checkNotNull(pendingDeletion)
        deletionState = DeletionState.CHECKING
        applyDeletionResult(match, repository.reconcileDeletion(record))
    }

    private suspend fun applyDeletionResult(match: HistoryMatch, result: DeletionResult) {
        if (result != DeletionResult.UNKNOWN) pendingDeletion = null
        when (result) {
            DeletionResult.DELETED, DeletionResult.MISSING -> {
                returnFromDeletion(match, deleted = result == DeletionResult.DELETED)
            }
            DeletionResult.RETRY -> deletionState = DeletionState.RETRY
            DeletionResult.UNKNOWN -> deletionState = DeletionState.UNKNOWN
            DeletionResult.CONFLICT -> deletionState = DeletionState.CONFLICT
        }
    }

    internal suspend fun reopenAfterDeletionConflict() {
        val match = selectedHistoryMatch ?: return
        if (deletionState != DeletionState.CONFLICT && deletionState != DeletionState.RELOAD_FAILED) return
        deletionState = DeletionState.RELOADING
        val ready = try {
            readHistory(match.saved.leagueId)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            deletionState = DeletionState.RELOAD_FAILED
            return
        }
        val latest = ready.days.asSequence().flatMap { it.matches }.firstOrNull { it.id == match.id }
        if (latest == null) {
            deletionReturnCandidates = returnCandidates(match, includeTarget = false)
            resolveDeletionReturn(ready)
        }
        history = ready
        selectedHistoryMatch = latest
        correctionSaved = false
        deletionState = null
    }

    private suspend fun returnFromDeletion(match: HistoryMatch, deleted: Boolean = false, includeTarget: Boolean = false) {
        deletionReturnCandidates = returnCandidates(match, includeTarget)
        selectedHistoryMatch = null
        pendingDeletion = null
        deletionState = null
        correctionSaved = false
        deletionSucceeded = deleted
        loadHistory()
    }

    private fun returnCandidates(match: HistoryMatch, includeTarget: Boolean): List<String> {
        val matches = (history as HistoryLoad.Ready).days.flatMap { it.matches }
        val index = matches.indexOfFirst { it.id == match.id }
        val below = matches.getOrNull(index + 1)
        val above = matches.getOrNull(index - 1)
        return listOfNotNull(
            match.takeIf { includeTarget },
            below?.takeIf { it.date == match.date },
            above?.takeIf { it.date == match.date },
            below,
            above,
        ).map { it.id }.distinct()
    }

    private fun resolveDeletionReturn(history: HistoryLoad.Ready) {
        val candidates = deletionReturnCandidates ?: return
        val remainingIds = history.days.flatMap { day -> day.matches.map { it.id } }.toSet()
        historyReturnMatchId = candidates.firstOrNull { it in remainingIds }
        if (historyReturnMatchId == null) {
            historyListPosition = HistoryListPosition()
            deletionReturnCandidates = null
        }
    }

    internal fun dismissDeletionSuccess() {
        deletionSucceeded = false
    }

    internal suspend fun openCorrection() {
        val match = selectedHistoryMatch ?: return
        if (correction != null || deletionState != null || showDeletionConfirmation) return
        val timeZone = historyTimeZone()
        val original = buildMatchHistory(historyRecords(), timeZone)
            .flatMap { it.matches }.first { it.id == match.id }
        correctionSaved = false
        matchEditorSequence++
        val editor = MatchCorrectionState(original, (history as HistoryLoad.Ready).members, timeZone)
        correction = editor
        editor.ruleOptions = readMatchRuleOptions()
    }

    internal suspend fun retryCorrectionRules() {
        val editor = correction ?: return
        if (!editor.canEdit || editor.ruleOptions != MatchRuleOptions.Failed) return
        editor.ruleOptions = MatchRuleOptions.Loading
        editor.ruleOptions = readMatchRuleOptions()
    }

    private suspend fun readMatchRuleOptions(): MatchRuleOptions =
        try {
            MatchRuleOptions.Ready(repository.rules())
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            MatchRuleOptions.Failed
        }

    private fun historyRecords(): List<SavedMatch> =
        (history as HistoryLoad.Ready).days.flatMap { day -> day.matches.map { it.saved } }

    internal val specifiedDateLabel: String?
        get() = specifiedPlayedAtMillis?.matchLocalTime(historyTimeZone())?.matchDateLabel()

    internal fun openDateEditor() {
        if (dateEditor != null) return
        val editor = correction
        if (editor != null) {
            if (editor.canEdit) dateEditor = MatchDateEditor(editor.timeZone, editor.playedAtMillis, true)
        } else if (canSave) {
            val specified = specifiedPlayedAtMillis
            dateEditor = MatchDateEditor(historyTimeZone(), specified ?: now(), specified != null)
        }
    }

    internal fun dismissDateEditor() {
        dateEditor = null
    }

    internal fun applyDate(date: LocalDate?, hour: String, minute: String) {
        val millis = dateEditor?.apply(date, hour, minute, now()) ?: return
        val editor = correction
        if (editor != null) {
            editor.changeDate(millis)
        } else {
            specifiedPlayedAtMillis = millis
            dateSaveError = false
        }
        dismissDateEditor()
    }

    internal fun clearSpecifiedDate() {
        if (!canSave || dateEditor != null) return
        specifiedPlayedAtMillis = null
        dateSaveError = false
    }

    internal suspend fun saveCorrection() {
        val editor = correction ?: return
        if (dateEditor != null || !editor.canSave) return
        if (editor.dateChanged && !editor.checkDateForSave(now())) return
        if (!editor.preparePenalties()) return
        val request = editor.request()
        val original = request.original
        if (request.seats == original.seats && request.ruleId == original.ruleId &&
            request.playedAtMillis == original.playedAtMillis
        ) {
            editor.clearDepartingPenaltyInputs()
            return
        }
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

    private suspend fun applyCorrectionResult(editor: MatchCorrectionState, request: MatchCorrection, result: CorrectionResult) {
        if (result != CorrectionResult.UNKNOWN) editor.pending = null
        when (result) {
            CorrectionResult.SAVED -> {
                val days = buildMatchHistory(historyRecords().map { match ->
                    if (match.id == request.original.id) {
                        match.copy(
                            playedAtMillis = request.playedAtMillis,
                            rule = editor.savedRule(request),
                            seats = editor.savedSeats(request),
                        )
                    } else {
                        match
                    }
                }, editor.timeZone)
                val savedHistory = (history as HistoryLoad.Ready).copy(days = days)
                val savedMatch = days.asSequence().flatMap { it.matches }.first { it.id == request.original.id }
                history = savedHistory
                selectedHistoryMatch = savedMatch
                correctionSaved = true
                correction = null
                refreshHistoryRuleNames(savedHistory)
            }
            CorrectionResult.RETRY -> editor.state = CorrectionState.RETRY
            CorrectionResult.UNKNOWN -> editor.state = CorrectionState.UNKNOWN
            CorrectionResult.CONFLICT -> editor.state = CorrectionState.CONFLICT
        }
    }

    private suspend fun refreshHistoryRuleNames(savedHistory: HistoryLoad.Ready) {
        val currentRules = try {
            repository.rules()
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            return
        }
        if (!isShowingHistory || history !== savedHistory || correction != null) return
        val selected = selectedHistoryMatch

        rules = currentRules
        val namesByVersion = currentRules.associate { it.id to it.name }
        val days = savedHistory.days.map { day ->
            day.copy(matches = day.matches.map { match ->
                val rule = match.saved.rule
                val name = namesByVersion[rule.id]
                if (name == null || name == rule.name) match
                else match.copy(saved = match.saved.copy(rule = rule.copy(name = name)))
            })
        }
        history = savedHistory.copy(days = days)
        if (selected != null) {
            selectedHistoryMatch = days.asSequence().flatMap { it.matches }.first { it.id == selected.id }
        }
    }

    internal suspend fun reopenCorrection() {
        val editor = correction ?: return
        if (editor.state != CorrectionState.CONFLICT && editor.state != CorrectionState.RELOAD_FAILED) return
        val id = checkNotNull(selectedHistoryMatch).id
        editor.state = CorrectionState.RELOADING
        val ready = try {
            readHistory(checkNotNull(activeLeague).id)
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

    internal suspend fun backFromHistory() {
        if (!isShowingHistory) return
        if (csvExport != null) {
            cancelCsvExport()
            return
        }
        val editor = correction
        if (editor != null) {
            if (editor.showPenaltyConfirmation) {
                editor.dismissPenalties()
            } else if (editor.canEdit) {
                if (editor.hasChanges) editor.showDiscard = true else correction = null
            }
            return
        }
        val match = selectedHistoryMatch
        if (match != null) {
            if (showDeletionConfirmation) {
                dismissDeletionConfirmation()
                return
            }
            if (deletionState?.isBusy == true) return
            if (deletionState == DeletionState.UNKNOWN || deletionState == DeletionState.CONFLICT ||
                deletionState == DeletionState.RELOAD_FAILED
            ) {
                returnFromDeletion(match, includeTarget = true)
                return
            }
            deletionState = null
            historyReturnMatchId = match.id
            correctionSaved = false
            selectedHistoryMatch = null
        } else {
            history = HistoryLoad.Loading
            historyListPosition = HistoryListPosition()
            historyReturnMatchId = null
            deletionReturnCandidates = null
            deletionSucceeded = false
            returnToStandings()
        }
    }

    internal suspend fun writePlayer(name: String) {
        if (screen != Screen.PLAYER_NAME || writingPlayer) return
        writingPlayer = true
        val leagueId = checkNotNull(activeLeague).id
        try {
            nameResult = repository.writePlayer(editingPlayer?.id, name.trim(), leagueId)
            if (nameResult == NameResult.SAVED) {
                readRoster(leagueId)
                editingPlayer = null
                screen = Screen.PLAYERS
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            nameResult = NameResult.FAILED
        } finally {
            writingPlayer = false
        }
    }

    internal suspend fun retryRoster() {
        if (screen != Screen.PLAYERS || writingPlayer) return
        writingPlayer = true
        try {
            readRoster(checkNotNull(activeLeague).id)
        } finally {
            writingPlayer = false
        }
    }

    private suspend fun readRoster(leagueId: String) {
        try {
            players = repository.leaguePlayers(leagueId)
            rosterReadFailed = false
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            rosterReadFailed = true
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

    internal fun selectAppliedRule(rule: MatchRule) {
        val candidates = scoreRuleOptions as? MatchRuleOptions.Ready ?: return
        if (screen != Screen.SCORES || !canEdit || rule !in candidates.rules || rule.id == appliedRule?.id) return
        appliedRule = rule
        confirmedRuleId = null
        confirmation = visibleConfirmation.copy(
            rows = emptyList(),
            calculationError = null,
            depositError = null,
        )
    }

    internal fun changeDeposit(text: String) {
        if (screen != Screen.SCORES || !canEdit || appliedRule?.calculation?.usesDeposits != true ||
            text == depositText || !isDepositInput(text)
        ) return
        depositText = text
        confirmedRuleId = null
        confirmation = visibleConfirmation.copy(rows = emptyList(), calculationError = null, depositError = null)
    }

    internal fun confirm() {
        if (screen != Screen.SCORES || !canEdit) return
        val scores = fields.map { it.text.toString() }
        val names = players.associate { it.id to it.name }
        val rule = checkNotNull(appliedRule)
        val deposit = depositText.takeIf { rule.calculation.usesDeposits }
        confirmedRuleId = null
        confirmedSeats = emptyList()
        confirmedTexts = scores
        editedPlayers = List(Seat.entries.size) { false }
        fields.forEach { it.undoState.clearHistory() }
        val input = confirmScoreFields(scores, seats, deposit)
        if (input != null) {
            confirmation = input
            return
        }

        val parsedScores = scores.map(String::toInt)
        val result = confirmValidScores(parsedScores, seats, names, rule.points, rule.calculation, deposit?.toInt())
        confirmation = result
        if (result.rows.isNotEmpty()) {
            confirmedRuleId = rule.id
            confirmedSeats = Seat.entries.mapIndexed { index, seat ->
                SeatScore(seat, checkNotNull(seats[index]), parsedScores[index])
            }
        }
    }

    internal suspend fun save() {
        if (!canSave || dateEditor != null) return
        if (!penalties.validate(confirmedSeats.map { it.playerId })) return
        val previous = pending
        val specified = specifiedPlayedAtMillis
        val current = if (previous == null || specified != null) now() else previous.savedAtMillis
        dateSaveError = specified != null && specified > current
        if (dateSaveError) return
        val savedAt = previous?.savedAtMillis ?: current
        val record = MatchRecord(
            id = previous?.id ?: newId(),
            savedAtMillis = savedAt,
            leagueId = previous?.leagueId ?: checkNotNull(activeLeague).id,
            ruleId = checkNotNull(confirmedRuleId),
            seats = confirmedSeats.map { it.copy(penaltyInTenths = parsePenalty(penalties.text(it.playerId))) },
            playedAtMillis = specified ?: savedAt,
        )
        pending = record
        saveState = SaveState.WORKING
        applySaveResult(repository.save(record))
    }

    internal suspend fun reconcile() {
        if (screen != Screen.SCORES || saveState != SaveState.UNKNOWN) return
        saveState = SaveState.CHECKING
        applySaveResult(repository.reconcile(checkNotNull(pending)))
    }

    private suspend fun applySaveResult(result: SaveResult) {
        saveState = when (result) {
            SaveResult.MISSING -> SaveState.FAILED
            SaveResult.UNKNOWN -> SaveState.UNKNOWN
            SaveResult.CONFLICT -> SaveState.CONFLICT
            SaveResult.DELETED -> SaveState.DELETED
            SaveResult.SAVED -> {
                resetScore()
                SaveState.SAVED
            }
        }
        if (result == SaveResult.SAVED) returnToStandings()
    }

    private fun resetScore() {
        seats = List(Seat.entries.size) { null }
        penalties.reset()
        editedPlayers = List(Seat.entries.size) { false }
        fields.forEach { field ->
            field.edit { replace(0, length, "") }
            field.undoState.clearHistory()
        }
        confirmation = ScoreConfirmation()
        confirmedTexts = emptyList()
        confirmedRuleId = null
        confirmedSeats = emptyList()
        initialRuleId = null
        appliedRule = null
        scoreRuleOptions = MatchRuleOptions.Loading
        depositText = "0"
        pending = null
        specifiedPlayedAtMillis = null
        dateEditor = null
        dateSaveError = false
        showScoreDiscard = false
        saveState = SaveState.IDLE
    }
}
