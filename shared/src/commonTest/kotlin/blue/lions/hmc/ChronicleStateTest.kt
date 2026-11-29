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
        state.backFromHistory()
        assertTrue(state.canSave)
        assertEquals(HistoryListPosition(), state.historyListPosition)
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
    fun historyCannotOpenWhileConfirmingOrWaitingForAnUncertainSave() = immediate {
        prepareMatch()
        repository.pauseRule = true
        val confirming = start { state.confirm() }
        state.openHistory()
        assertEquals(Screen.SCORES, state.screen)
        assertNotNull(repository.ruleRequest).resume(repository.rule)
        confirming.check()

        repository.saveResult = SaveResult.UNKNOWN
        state.save()
        state.openHistory()
        assertEquals(SaveState.UNKNOWN, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
        repository.pauseLookup = true
        val checking = start { state.reconcile() }
        state.openHistory()
        assertEquals(SaveState.CHECKING, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
        assertNotNull(repository.lookupRequest).resume(SaveResult.CONFLICT)
        checking.check()
        state.openHistory()
        assertEquals(SaveState.CONFLICT, state.saveState)
        assertEquals(Screen.SCORES, state.screen)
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
        var rule = MatchRule(INITIAL_RULE_ID, M_LEAGUE_CALCULATION, PlacementPoints(50, 10, -10, -30))
        var saveResult = SaveResult.SAVED
        var lookup = SaveResult.UNKNOWN
        var pause = false
        var pending: Continuation<SaveResult>? = null
        var pauseHistory = false
        val historyRequests = mutableListOf<Continuation<List<SavedMatch>>>()
        var pauseRule = false
        var ruleRequest: Continuation<MatchRule>? = null
        var pauseLookup = false
        var lookupRequest: Continuation<SaveResult>? = null
        override suspend fun players() = roster.toList()
        override suspend fun currentRule() =
            if (pauseRule) suspendCoroutine { ruleRequest = it } else rule
        override suspend fun history(leagueId: String): List<SavedMatch> {
            assertEquals(INITIAL_LEAGUE_ID, leagueId)
            return if (pauseHistory) suspendCoroutine { historyRequests += it } else emptyList()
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
