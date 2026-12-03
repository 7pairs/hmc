// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

class ChronicleStateTest {
    private val repository = FakeChronicle()
    private var issuedIds = 0
    private var now = 42L
    private val state = ChronicleState(
        repository, { "match-${++issuedIds}" }, { now }, historyTimeZone = { TimeZone.of("Asia/Tokyo") },
    )

    @Test
    fun registrationAndStartup() = immediate {
        state.loadPlayers()
        assertEquals(Screen.PLAYERS, state.screen)
        state.writePlayer(null, " A ")
        state.writePlayer(null, "A")
        assertEquals(listOf("A"), state.players.map { it.name })
        listOf("B", "C", "D").forEach { state.writePlayer(null, it) }
        state.showScores()
        assertEquals(Screen.SCORES, state.screen)
        val reopened = ChronicleState(repository, { error("unexpected ID") }, { 42L })
        reopened.loadPlayers()
        assertEquals(Screen.SCORES, reopened.screen)
    }

    @Test
    fun consecutivePlayerSavesHaveDistinctVersionsWithoutObservingTheClearedResult() = immediate {
        state.loadPlayers()
        state.writePlayer(null, "A")
        assertEquals(NameResult.SAVED, state.nameResult)
        val firstVersion = state.playerSaveVersion

        Snapshot.withMutableSnapshot {
            state.clearNameResult()
            state.writePlayer("A", "A changed")
        }
        assertEquals(NameResult.SAVED, state.nameResult)
        val secondVersion = state.playerSaveVersion
        assertEquals(firstVersion + 1, secondVersion)

        state.clearNameResult()
        state.writePlayer(null, "A changed")
        assertEquals(NameResult.DUPLICATE, state.nameResult)
        assertEquals(secondVersion, state.playerSaveVersion)
    }

    @Test
    fun retryWithEditedPayloadUsesFirstIdentity() = immediate {
        prepareMatch()
        repository.saveResult = SaveResult.UNKNOWN
        state.save()
        assertEquals(SaveState.UNKNOWN, state.saveState)
        state.select(0, "B")
        state.save()
        assertEquals("A", state.seats[0])
        assertEquals(1, repository.saves.size)
        repository.lookup = SaveResult.MISSING
        state.reconcile()
        assertEquals(repository.saves, repository.lookups)
        state.select(0, "B")
        state.save()
        assertEquals(1, repository.saves.size)
        state.confirm()
        repository.saveResult = SaveResult.SAVED
        state.save()
        val (first, second) = repository.saves
        assertEquals(first.id, second.id)
        assertEquals(first.savedAtMillis, second.savedAtMillis)
        assertEquals("B", second.seats.first().playerId)
        assertEquals(1, issuedIds)
        assertTrue(state.seats.all { it == null })
        assertTrue(state.fields.all { it.text.isEmpty() })
    }

    @Test
    fun directConflictPreservesInput() = immediate {
        prepareMatch()
        repository.saveResult = SaveResult.CONFLICT
        state.save()
        assertEquals(SaveState.CONFLICT, state.saveState)
        state.select(0, "B")
        state.save()
        assertEquals("A", state.seats[0])
        assertEquals("20100", state.fields[0].text.toString())
        assertEquals(1, repository.saves.size)
        assertEquals(4, state.visibleConfirmation.rows.size)
        assertFalse(state.canEdit)
    }

    @Test
    fun unknownResultsRetainPendingRequestUntilReconciled() = immediate {
        prepareMatch()
        repository.saveResult = SaveResult.UNKNOWN
        state.save()
        state.reconcile()
        assertEquals(SaveState.UNKNOWN, state.saveState)
        assertEquals(4, state.visibleConfirmation.rows.size)
        repository.lookup = SaveResult.SAVED
        state.reconcile()
        assertEquals(SaveState.SAVED, state.saveState)
        assertEquals(List(2) { repository.saves.single() }, repository.lookups)
        assertTrue(state.fields.all { it.text.isEmpty() })
    }

    @Test
    fun reconciledConflictUsesSameStateAsDirectConflict() = immediate {
        prepareMatch()
        repository.saveResult = SaveResult.UNKNOWN
        repository.lookup = SaveResult.CONFLICT
        state.save()
        state.reconcile()
        assertEquals(SaveState.CONFLICT, state.saveState)
        state.save()
        assertEquals(1, repository.saves.size)
        assertEquals(4, state.visibleConfirmation.rows.size)
        assertFalse(state.canEdit)
    }

    @Test
    fun renamePreservesConfirmationAndDoesNotChangeTheAssignedPlayerId() = immediate {
        prepareMatch()
        state.showPlayers()
        state.writePlayer("A", "A changed")
        state.writePlayer(null, "E")
        state.showScores()
        assertEquals("A", state.seats.first())
        assertEquals("A changed", state.visibleConfirmation.rows.first().name)
        assertTrue(state.canSave)
        assertEquals(5, state.players.size)
    }

    @Test
    fun parallelSaveIsIgnoredAndConfirmedRuleIsPreserved() = immediate {
        prepareMatch()
        repository.rule = repository.rule.copy(id = "rule-b")
        repository.pause = true
        val first = start { state.save() }
        assertEquals(SaveState.WORKING, state.saveState)
        state.openHistory()
        assertEquals(Screen.SCORES, state.screen)
        assertEquals(SaveState.WORKING, state.saveState)
        state.save()
        assertEquals(1, repository.saves.size)
        assertEquals(INITIAL_RULE_ID, repository.saves.single().ruleId)
        repository.pending!!.resume(SaveResult.MISSING)
        first.check()
        assertEquals(SaveState.FAILED, state.saveState)
        repository.pause = false
        repository.saveResult = SaveResult.SAVED
        state.save()
        assertEquals(repository.saves.first(), repository.saves.last())
    }

    @Test
    fun historyOpensBeforeConfirmationAndPreservesPartialInput() = immediate {
        loadRoster()
        assertEquals(Screen.SCORES, state.screen)
        assertTrue(state.seats.all { it == null })
        assertTrue(state.fields.all { it.text.isEmpty() })
        state.openHistory()
        assertEquals(Screen.HISTORY, state.screen)
        state.backFromHistory()
        assertEquals(Screen.SCORES, state.screen)

        state.select(0, "A")
        state.select(1, "B")
        state.fields[0].setTextAndPlaceCursorAtEnd("20100")
        state.openHistory()
        assertEquals(Screen.HISTORY, state.screen)
        state.backFromHistory()
        assertEquals(Screen.SCORES, state.screen)
        assertEquals(listOf("A", "B", null, null), state.seats)
        assertEquals(listOf("20100", "", "", ""), state.fields.map { it.text.toString() })
        assertFalse(state.canSave)
    }

    @Test
    fun returningFromHistoryPreservesTheFirstSaveRequestAcrossMidnight() = immediate {
        prepareMatch()
        val firstTime = Instant.parse("2026-11-28T14:59:00Z").toEpochMilliseconds()
        now = firstTime
        repository.saveResult = SaveResult.MISSING
        state.save()

        state.openHistory()
        assertEquals(Screen.HISTORY, state.screen)
        state.backFromHistory()
        assertEquals(Screen.SCORES, state.screen)
        assertEquals(SaveState.FAILED, state.saveState)
        assertEquals(4, state.visibleConfirmation.rows.size)
        assertTrue(state.canSave)

        now = Instant.parse("2026-11-28T15:01:00Z").toEpochMilliseconds()
        repository.saveResult = SaveResult.SAVED
        state.save()
        assertEquals(2, repository.saves.size)
        assertEquals(firstTime, repository.saves.first().savedAtMillis)
        assertEquals(repository.saves.first(), repository.saves.last())
        assertEquals(1, issuedIds)
        assertEquals(SaveState.SAVED, state.saveState)
    }

    @Test
    fun standingsFailureAllowsReturningWithTheDraftAndRetryingTheRead() = immediate {
        loadRoster()
        state.select(0, "A")
        state.fields[0].setTextAndPlaceCursorAtEnd("45000")
        repository.pauseStandings = true
        val read = start { state.openStandings() }
        assertEquals(StandingsLoad.Loading, state.standings)
        repository.standingsRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        read.check()
        assertEquals(StandingsLoad.Failed, state.standings)
        state.backFromStandings()
        assertEquals(Screen.SCORES, state.screen)
        assertEquals("A", state.seats[0])
        assertEquals("45000", state.fields[0].text.toString())
        state.confirm()
        val invalid = state.visibleConfirmation
        assertTrue(invalid.fieldErrors.any { it != null })

        val reopened = start { state.openStandings() }
        repository.standingsRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        reopened.check()
        val retried = start { state.retryStandings() }
        assertEquals(StandingsLoad.Loading, state.standings)
        repository.standingsRequests.removeAt(0).resume(LeagueStandingsSource(repository.roster, emptyList()))
        retried.check()
        assertEquals(0, assertIs<StandingsLoad.Ready>(state.standings).result.matchCount)
        state.backFromStandings()
        assertEquals(invalid, state.visibleConfirmation)
    }

    @Test
    fun standingsKeepTheNewerResultWhenAnEarlierReadCompletes() = immediate {
        loadRoster()
        repository.pauseStandings = true
        for (failed in listOf(false, true)) {
            val earlier = start { state.openStandings() }
            state.backFromStandings()
            val newer = start { state.openStandings() }
            val current = LeagueStandingsSource(repository.roster, listOf(historyMatch("current")))
            repository.standingsRequests.removeAt(1).resume(current)
            newer.check()
            val expected = StandingsLoad.Ready(calculateLeagueStandings(current))
            assertEquals(expected, state.standings)
            val old = repository.standingsRequests.removeAt(0)
            if (failed) old.resumeWithException(IllegalStateException("old read failed"))
            else old.resume(LeagueStandingsSource(repository.roster, emptyList()))
            earlier.check()
            assertEquals(expected, state.standings)
            state.backFromStandings()
        }
    }

    @Test
    fun standingsPreserveTheConfirmedMatchAndPendingSaveRequest() = immediate {
        prepareMatch()
        val confirmation = state.visibleConfirmation
        state.openStandings()
        state.backFromStandings()
        assertEquals(confirmation, state.visibleConfirmation)
        assertTrue(state.canSave)
        repository.saveResult = SaveResult.MISSING
        state.save()
        assertEquals(SaveState.FAILED, state.saveState)
        assertNotNull(repository.saves.single())
        state.openStandings()
        assertEquals(Screen.STANDINGS, state.screen)
        state.backFromStandings()
        assertEquals(confirmation, state.visibleConfirmation)
        now++
        repository.saveResult = SaveResult.SAVED
        state.save()
        assertEquals(2, repository.saves.size)
        assertEquals(repository.saves.first(), repository.saves.last())
    }

    @Test
    fun historyDistinguishesLoadingEmptyAndFailureAndCanRetry() = immediate {
        prepareMatch()
        repository.pauseHistory = true
        val empty = start { state.openHistory() }
        assertEquals(HistoryLoad.Loading, state.history)
        repository.historyRequests.removeAt(0).resume(emptyList())
        empty.check()
        assertEquals(HistoryLoad.Ready(emptyList()), state.history)
        state.backFromHistory()
        assertEquals(Screen.SCORES, state.screen)

        val failure = start { state.openHistory() }
        repository.historyRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        failure.check()
        assertEquals(HistoryLoad.Failed, state.history)
        val retried = start { state.retryHistory() }
        assertEquals(HistoryLoad.Loading, state.history)
        repository.historyRequests.removeAt(0).resume(listOf(historyMatch("retry")))
        retried.check()
        val match = assertIs<HistoryLoad.Ready>(state.history).days.single().matches.single()
        assertEquals("retry", match.id)
        val position = HistoryListPosition(index = 1, offset = 12)
        state.openHistoryMatch(match.id, position)
        assertEquals(match, state.selectedHistoryMatch)
        state.backFromHistory()
        assertNull(state.selectedHistoryMatch)
        assertEquals(Screen.HISTORY, state.screen)
        assertEquals(position, state.historyListPosition)
        assertEquals(match.id, state.historyReturnMatchId)
        state.finishHistoryReturn("different-match")
        assertEquals(match.id, state.historyReturnMatchId)
        state.finishHistoryReturn(match.id)
        assertNull(state.historyReturnMatchId)
        state.openHistoryMatch(match.id, position)
        assertNull(state.historyReturnMatchId)
        state.backFromHistory()
        assertEquals(match.id, state.historyReturnMatchId)
        state.backFromHistory()
        assertTrue(state.canSave)
        assertEquals(HistoryListPosition(), state.historyListPosition)
        assertNull(state.historyReturnMatchId)
    }

    @Test
    fun returningFromFailedHistoryDoesNotRequireRetryingTheRead() = immediate {
        prepareMatch()
        repository.pauseHistory = true
        val read = start { state.openHistory() }
        repository.historyRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        read.check()
        assertEquals(Screen.HISTORY, state.screen)
        assertEquals(HistoryLoad.Failed, state.history)

        state.backFromHistory()
        assertEquals(Screen.SCORES, state.screen)
        assertTrue(state.canSave)
    }

    @Test
    fun closingHistoryDuringLoadingIgnoresItsResultOnTheInputScreen() = immediate {
        prepareMatch()
        repository.pauseHistory = true
        val closed = start { state.openHistory() }
        state.backFromHistory()
        repository.historyRequests.removeAt(0).resume(listOf(historyMatch("closed")))
        closed.check()
        assertEquals(Screen.SCORES, state.screen)
        assertTrue(state.canSave)
    }

    @Test
    fun aClosedHistoryFailureCannotOverwriteTheReopenedHistory() = immediate {
        prepareMatch()
        repository.pauseHistory = true
        val previous = start { state.openHistory() }
        state.backFromHistory()
        val current = start { state.openHistory() }

        repository.historyRequests.removeAt(1).resume(listOf(historyMatch("current")))
        current.check()
        repository.historyRequests.removeAt(0).resumeWithException(IllegalStateException("old read failed"))
        previous.check()
        val ready = assertIs<HistoryLoad.Ready>(state.history)
        assertEquals("current", ready.days.single().matches.single().id)
    }

    @Test
    fun historyAndStandingsCannotOpenWhileConfirmingOrWaitingForAnUncertainSave() = immediate {
        loadRoster()
        state.openStandings()
        assertEquals(Screen.STANDINGS, state.screen)
        state.backFromStandings()
        fillAndConfirmMatch()
        repository.pauseRule = true
        val confirming = start { state.confirm() }
        state.openHistory()
        state.openStandings()
        assertEquals(Screen.SCORES, state.screen)
        assertNotNull(repository.ruleRequest).resume(repository.rule)
        confirming.check()

        repository.pause = true
        val saving = start { state.save() }
        state.openHistory()
        state.openStandings()
        assertEquals(SaveState.WORKING, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
        assertNotNull(repository.pending).resume(SaveResult.UNKNOWN)
        saving.check()
        state.openHistory()
        state.openStandings()
        assertEquals(SaveState.UNKNOWN, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
        repository.pauseLookup = true
        val checking = start { state.reconcile() }
        state.openHistory()
        state.openStandings()
        assertEquals(SaveState.CHECKING, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
        assertNotNull(repository.lookupRequest).resume(SaveResult.CONFLICT)
        checking.check()
        state.openHistory()
        state.openStandings()
        assertEquals(SaveState.CONFLICT, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
    }

    @Test
    fun correctionUsesSavedRuleAndInvalidatesEditedConfirmation() = immediate {
        loadRoster()
        val match = correctionMatch()
        repository.rule = repository.rule.copy(id = "new", points = PlacementPoints(60, 0, -10, -30))
        val editor = openCorrection(match)
        editor.confirm()
        assertFalse(editor.canSave)
        editor.select(0, "B")
        assertEquals(listOf("B", "A", "C", "D"), editor.seats)
        assertEquals(listOf("35000", "40000", "15000", "10000"), editor.fields.map { it.text.toString() })
        editor.fields[0].setTextAndPlaceCursorAtEnd("45000")
        editor.confirm()
        assertFalse(editor.canSave)
        assertNotNull(editor.visibleConfirmation.calculationError)
        editor.fields[1].setTextAndPlaceCursorAtEnd("30000")
        editor.confirm()
        assertEquals(listOf("+65.0 pt", "+10.0 pt", "-25.0 pt", "-50.0 pt"), editor.visibleConfirmation.rows.map { it.points })
        assertTrue(editor.canSave)
        editor.fields[0].setTextAndPlaceCursorAtEnd("44000")
        assertTrue(editor.visibleConfirmation.rows.isEmpty())
        assertFalse(editor.canSave)
        state.saveCorrection()
        assertTrue(repository.corrections.isEmpty())
    }

    @Test
    fun correctionUpdatesHistoryAndKeepsUnsavedNextMatch() = immediate {
        prepareMatch()
        val scores = state.fields.map { it.text.toString() }
        val confirmation = state.visibleConfirmation
        repository.saveResult = SaveResult.MISSING
        state.save()
        val pending = repository.saves.single()
        val match = correctionMatch()
        val editor = openCorrection(match)
        val display = assertNotNull(state.selectedHistoryMatch)
        correctScores(editor)
        state.saveCorrection()
        val updated = assertNotNull(state.selectedHistoryMatch)
        assertEquals(display.id, updated.id)
        assertEquals(display.date, updated.date)
        assertEquals(display.time, updated.time)
        assertEquals(display.number, updated.number)
        assertEquals(listOf("A"), updated.leaders)
        assertEquals(listOf("A"), assertIs<HistoryLoad.Ready>(state.history).days.single().matches.single().leaders)
        assertNull(state.correction)
        assertTrue(state.correctionSaved)
        state.backFromHistory()
        assertEquals(match.id, state.historyReturnMatchId)
        state.backFromHistory()
        assertEquals(scores, state.fields.map { it.text.toString() })
        assertEquals(confirmation, state.visibleConfirmation)
        assertTrue(state.canSave)
        now++
        state.save()
        assertEquals(pending, repository.saves.last())
    }

    @Test
    fun savingCorrectionPreservesPartiallyEnteredNextMatch() = immediate {
        loadRoster()
        state.select(1, "C")
        state.fields[1].setTextAndPlaceCursorAtEnd("20000")
        val saved = correctionMatch()
        correctScores(openCorrection(saved))
        state.saveCorrection()
        assertNull(state.correction)
        assertEquals(saved.id, repository.corrections.single().original.id)
        state.backFromHistory()
        state.backFromHistory()

        assertEquals(Screen.SCORES, state.screen)
        assertEquals(listOf(null, "C", null, null), state.seats)
        assertEquals(listOf("", "20000", "", ""), state.fields.map { it.text.toString() })
        assertFalse(state.canSave)
        assertTrue(repository.saves.isEmpty())
        state.select(0, "A")
        state.fields[0].setTextAndPlaceCursorAtEnd("45000")
        assertEquals(listOf("A", "C", null, null), state.seats)
        assertEquals(listOf("45000", "20000", "", ""), state.fields.map { it.text.toString() })
    }

    @Test
    fun savingCorrectionKeepsConfirmedNextMatchReadyForFirstSave() = immediate {
        prepareMatch()
        val seats = state.seats
        val scores = state.fields.map { it.text.toString() }
        val confirmation = state.visibleConfirmation
        val saved = correctionMatch()
        correctScores(openCorrection(saved))
        state.saveCorrection()
        assertNull(state.correction)
        assertEquals(saved.id, repository.corrections.single().original.id)
        state.backFromHistory()
        state.backFromHistory()

        assertEquals(Screen.SCORES, state.screen)
        assertEquals(seats, state.seats)
        assertEquals(scores, state.fields.map { it.text.toString() })
        assertEquals(confirmation, state.visibleConfirmation)
        assertTrue(state.canSave)
        assertTrue(repository.saves.isEmpty())
        now++
        state.save()
        val record = repository.saves.single()
        assertEquals("match-1", record.id)
        assertEquals(now, record.savedAtMillis)
        assertEquals(INITIAL_RULE_ID, record.ruleId)
        assertEquals(seats, record.seats.map { it.playerId })
        assertEquals(scores.map(String::toInt), record.seats.map { it.score })
    }

    @Test
    fun correctionPreservesUnconfirmedInputWhenDiscarded() = immediate {
        loadRoster()
        state.select(1, "C")
        state.fields[1].setTextAndPlaceCursorAtEnd("20000")
        val match = correctionMatch()
        openCorrection(match)
        state.backFromHistory()
        assertNull(state.correction)
        val editor = openCorrection(match)
        editor.select(0, "B")
        state.backFromHistory()
        assertTrue(editor.showDiscard)
        state.dismissCorrectionDiscard()
        assertEquals("B", editor.seats[0])
        state.backFromHistory()
        state.discardCorrection()
        assertNull(state.correction)
        assertEquals("A", state.selectedHistoryMatch?.rows?.first()?.name)
        assertTrue(repository.corrections.isEmpty())
        state.backFromHistory()
        state.backFromHistory()
        assertEquals("C", state.seats[1])
        assertEquals("20000", state.fields[1].text.toString())
        assertFalse(state.canSave)
    }

    @Test
    fun uncertainCorrectionPreservesRequestAndRetriesOnlyAfterReconciliation() = immediate {
        loadRoster()
        val editor = openCorrection(correctionMatch())
        correctScores(editor)
        val confirmation = editor.visibleConfirmation
        repository.pauseCorrection = true
        val saving = start { state.saveCorrection() }
        assertEquals(CorrectionState.SAVING, editor.state)
        state.saveCorrection()
        state.backFromHistory()
        assertFalse(editor.showDiscard)
        assertEquals(1, repository.corrections.size)
        assertNotNull(repository.correctionRequest).resume(CorrectionResult.UNKNOWN)
        saving.check()
        assertEquals(CorrectionState.UNKNOWN, editor.state)
        editor.select(0, "B")
        assertEquals("A", editor.seats[0])
        assertFalse(editor.canEdit)
        assertFalse(editor.canSave)
        state.backFromHistory()
        assertFalse(editor.showDiscard)
        assertEquals(confirmation, editor.visibleConfirmation)

        repository.pauseCorrectionLookup = true
        val checking = start { state.reconcileCorrection() }
        assertEquals(CorrectionState.CHECKING, editor.state)
        state.reconcileCorrection()
        assertEquals(1, repository.correctionLookups.size)
        assertNotNull(repository.correctionLookupRequest).resume(CorrectionResult.UNKNOWN)
        checking.check()
        assertEquals(CorrectionState.UNKNOWN, editor.state)
        repository.pauseCorrectionLookup = false
        repository.correctionLookupResult = CorrectionResult.RETRY
        state.reconcileCorrection()
        assertEquals(CorrectionState.RETRY, editor.state)
        assertTrue(editor.canEdit)
        assertTrue(editor.canSave)
        assertEquals(confirmation, editor.visibleConfirmation)

        repository.pauseCorrection = false
        repository.correctionResult = CorrectionResult.UNKNOWN
        state.saveCorrection()
        assertEquals(repository.corrections.first(), repository.corrections.last())
        assertEquals(List(2) { repository.corrections.first() }, repository.correctionLookups)
        repository.correctionLookupResult = CorrectionResult.SAVED
        state.reconcileCorrection()
        assertNull(state.correction)
        assertEquals(listOf("A"), state.selectedHistoryMatch?.leaders)
    }

    @Test
    fun correctionConflictReopensLatestOrReturnsToRefreshedList() = immediate {
        loadRoster()
        val match = correctionMatch()
        val latestScores = listOf(40000, 35000, 15000, 10000)
        val latest = match.copy(seats = match.seats.mapIndexed { index, seat ->
            seat.copy(score = latestScores[index])
        })
        repository.correctionResult = CorrectionResult.CONFLICT
        var editor = openCorrection(match)
        correctScores(editor)
        state.saveCorrection()
        assertEquals(CorrectionState.CONFLICT, editor.state)
        state.backFromHistory()
        assertFalse(editor.showDiscard)
        state.saveCorrection()
        assertEquals(1, repository.corrections.size)
        repository.pauseHistory = true
        val reopening = start { state.reopenCorrection() }
        state.reopenCorrection()
        state.backFromHistory()
        assertEquals(CorrectionState.RELOADING, editor.state)
        assertEquals(1, repository.historyRequests.size)
        repository.historyRequests.single().resumeWithException(IllegalStateException("read failed"))
        reopening.check()
        assertEquals(CorrectionState.RELOAD_FAILED, editor.state)
        repository.pauseHistory = false
        repository.historyMatches = listOf(latest)
        state.reopenCorrection()
        assertNull(state.correction)
        assertEquals("40,000", state.selectedHistoryMatch?.rows?.first()?.score)
        assertEquals(listOf("A"), assertIs<HistoryLoad.Ready>(state.history).days.single().matches.single().leaders)

        state.openCorrection()
        editor = assertNotNull(state.correction)
        correctScores(editor)
        repository.correctionResult = CorrectionResult.UNKNOWN
        state.saveCorrection()
        repository.correctionLookupResult = CorrectionResult.CONFLICT
        state.reconcileCorrection()
        assertEquals(CorrectionState.CONFLICT, editor.state)
        repository.historyMatches = emptyList()
        state.reopenCorrection()
        assertNull(state.correction)
        assertNull(state.selectedHistoryMatch)
        assertTrue(assertIs<HistoryLoad.Ready>(state.history).days.isEmpty())
    }

    private suspend fun openCorrection(match: SavedMatch): MatchCorrectionState {
        repository.historyMatches = listOf(match)
        if (state.screen == Screen.SCORES) state.openHistory()
        state.openHistoryMatch(match.id, HistoryListPosition())
        state.openCorrection()
        return assertNotNull(state.correction)
    }

    private fun correctScores(editor: MatchCorrectionState) {
        editor.fields[0].setTextAndPlaceCursorAtEnd("45000")
        editor.fields[1].setTextAndPlaceCursorAtEnd("30000")
        editor.confirm()
        assertTrue(editor.canSave)
    }

    private fun correctionMatch(): SavedMatch {
        val match = historyMatch("saved")
        val scores = listOf(35000, 40000, 15000, 10000)
        return match.copy(seats = match.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) })
    }

    private fun historyMatch(id: String): SavedMatch {
        val scores = listOf(20100, 50000, -1100, 31000)
        return SavedMatch(id, now, repository.rule, Seat.entries.mapIndexed { index, seat ->
            SavedMatchSeat(seat, repository.roster[index], scores[index])
        })
    }

    private suspend fun loadRoster() {
        repository.roster.addAll(listOf("A", "B", "C", "D").map { Player(it, it) })
        state.loadPlayers()
    }

    private suspend fun prepareMatch() {
        loadRoster()
        fillAndConfirmMatch()
    }

    private suspend fun fillAndConfirmMatch() {
        listOf("20100", "50000", "-1100", "31000").forEachIndexed { i, score ->
            state.select(i, repository.roster[i].id)
            state.fields[i].setTextAndPlaceCursorAtEnd(score)
        }
        state.confirm()
    }

    private class FakeChronicle : ChronicleRepository {
        val roster = mutableListOf<Player>()
        val saves = mutableListOf<MatchRecord>()
        val lookups = mutableListOf<MatchRecord>()
        val corrections = mutableListOf<MatchCorrection>()
        val correctionLookups = mutableListOf<MatchCorrection>()
        var correctionResult = CorrectionResult.SAVED
        var correctionLookupResult = CorrectionResult.UNKNOWN
        var pauseCorrection = false
        var pauseCorrectionLookup = false
        var correctionRequest: Continuation<CorrectionResult>? = null
        var correctionLookupRequest: Continuation<CorrectionResult>? = null
        var historyMatches = emptyList<SavedMatch>()
        var rule = MatchRule(INITIAL_RULE_ID, M_LEAGUE_CALCULATION, PlacementPoints(50, 10, -10, -30))
        var saveResult = SaveResult.SAVED
        var lookup = SaveResult.UNKNOWN
        var pause = false
        var pending: Continuation<SaveResult>? = null
        var pauseHistory = false
        val historyRequests = mutableListOf<Continuation<List<SavedMatch>>>()
        val standingsRequests = mutableListOf<Continuation<LeagueStandingsSource>>()
        var pauseStandings = false
        var pauseRule = false
        var ruleRequest: Continuation<MatchRule>? = null
        var pauseLookup = false
        var lookupRequest: Continuation<SaveResult>? = null
        override suspend fun players() = roster.toList()
        override suspend fun currentRule() =
            if (pauseRule) suspendCoroutine { ruleRequest = it } else rule
        override suspend fun history(leagueId: String): List<SavedMatch> {
            assertEquals(INITIAL_LEAGUE_ID, leagueId)
            return if (pauseHistory) suspendCoroutine { historyRequests += it } else historyMatches
        }
        override suspend fun standingsSource(leagueId: String): LeagueStandingsSource {
            assertEquals(INITIAL_LEAGUE_ID, leagueId)
            return if (pauseStandings) suspendCoroutine { standingsRequests += it }
            else LeagueStandingsSource(roster.toList(), historyMatches)
        }
        override suspend fun writePlayer(id: String?, name: String): NameResult {
            if (name.isEmpty()) return NameResult.EMPTY
            if (roster.any { it.name == name && it.id != id }) return NameResult.DUPLICATE
            if (id == null) {
                roster.add(Player(name, name))
            } else {
                val index = roster.indexOfFirst { it.id == id }
                roster[index] = Player(id, name)
            }
            return NameResult.SAVED
        }
        override suspend fun save(record: MatchRecord): SaveResult {
            saves += record
            return if (pause) suspendCoroutine { pending = it } else saveResult
        }
        override suspend fun reconcile(record: MatchRecord): SaveResult {
            lookups += record
            return if (pauseLookup) suspendCoroutine { lookupRequest = it } else lookup
        }
        override suspend fun correct(correction: MatchCorrection): CorrectionResult {
            corrections += correction
            return if (pauseCorrection) suspendCoroutine { correctionRequest = it } else correctionResult
        }
        override suspend fun reconcileCorrection(correction: MatchCorrection): CorrectionResult {
            correctionLookups += correction
            return if (pauseCorrectionLookup) suspendCoroutine { correctionLookupRequest = it } else correctionLookupResult
        }
    }

    private fun immediate(block: suspend () -> Unit) = start(block).check()

    private class Completion : Continuation<Unit> {
        override val context = kotlin.coroutines.EmptyCoroutineContext
        private var result: Result<Unit>? = null
        override fun resumeWith(result: Result<Unit>) { this.result = result }
        fun check() { checkNotNull(result).getOrThrow() }
    }

    private fun start(block: suspend () -> Unit): Completion = Completion().also { block.startCoroutine(it) }
}
