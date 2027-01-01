// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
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
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class ChronicleStateTest {
    private val repository = FakeChronicle()
    private var issuedIds = 0
    private var now = 42L
    private var timeZone = TimeZone.of("Asia/Tokyo")
    private var storedHistoryDisplay: String? = null
    private val historyDisplayStorage = HistoryDisplayStorage({ storedHistoryDisplay }, { storedHistoryDisplay = it })
    private val storedCsvOrders = mutableMapOf<String, List<String>>()
    private val state = ChronicleState(
        repository, { "match-${++issuedIds}" }, { now }, historyTimeZone = { timeZone },
        historyDisplayStorage = historyDisplayStorage,
        csvOrderStorage = CsvOrderStorage({ storedCsvOrders[it].orEmpty() }, { id, order -> storedCsvOrders[id] = order }),
    )

    @Test
    fun `system back goes through each level of rule management before returning to leagues`() = immediate {
        state.loadLeagues()
        state.openRuleManagement()
        val manager = state.ruleManagement
        manager.showRule(repository.mLeague.ruleId)
        manager.newRule()
        assertTrue(state.canUseSystemBack)
        state.back()
        assertNull(manager.editor)
        assertEquals(repository.mLeague.ruleId, manager.selectedId)
        assertEquals(Screen.RULES, state.screen)
        state.back()
        assertNull(manager.selectedId)
        assertEquals(Screen.RULES, state.screen)
        state.back()
        assertEquals(Screen.LEAGUES, state.screen)
        assertFalse(state.canUseSystemBack)
    }

    @Test
    fun `copy registration passes the selected preset calculation and edited points to storage`() = immediate {
        val presets = listOf(
            repository.mLeague.copy(id = M_LEAGUE_V2_ID, calculation = calculationFromStorage(M_LEAGUE_V2_CALCULATION), preset = true, number = 2),
            repository.saikouisen.copy(id = WRC_RULE_ID, calculation = calculationFromStorage(WRC_CALCULATION), preset = true),
        )
        for (preset in presets) {
            var written: RuleInput? = null
            val backing = object : ChronicleRepository by repository {
                override suspend fun writeRule(id: String, versionId: String, original: MatchRule?, input: RuleInput): RuleWriteResult {
                    assertNull(original)
                    written = input
                    return RuleWriteResult.SAVED
                }
            }
            val manager = RuleManagementState(backing, { "new" }) {}
            manager.edit(preset)
            manager.copyRule()
            val editor = assertNotNull(manager.editor)
            assertFalse(editor.canChangeCalculation)
            editor.updatePoint(3, "-31")
            manager.save()
            val input = assertNotNull(written)
            assertEquals(preset.calculation, input.calculation)
            assertEquals(preset.points.copy(fourth = -31), input.points)
            assertEquals(preset.id, input.copySourceVersionId)
        }
    }

    @Test
    fun `the calculation picker accepts the same options for new and existing ordinary rules`() {
        val rule = repository.mLeague
        val fresh = RuleEditor("new", original = null, source = null, leagues = emptyList())
        val existing = RuleEditor(rule.id, original = rule, source = rule, leagues = emptyList())
        for (editor in listOf(fresh, existing)) {
            val points = editor.points
            assertTrue(editor.canChangeCalculation)
            assertEquals(tableSettledCalculation, editor.calculation)
            editor.selectCalculation(tableDepositCalculation)
            assertEquals(tableDepositCalculation, editor.calculation)
            editor.selectCalculation(calculationFromStorage(WRC_CALCULATION))
            assertEquals(tableDepositCalculation, editor.calculation)
            assertEquals(points, editor.points)
        }
    }

    @Test
    fun `a saved rule cannot be edited from stale data until the rule list is refreshed`() = immediate {
        val first = repository.mLeague
        var stored = first
        var visible = listOf(first)
        var failRead = true
        var writes = 0
        val backing = object : ChronicleRepository by repository {
            override suspend fun rules(): List<MatchRule> {
                check(!failRead) { "could not read rules" }
                return listOf(stored)
            }
            override suspend fun leaguesUsingRule(ruleId: String) = emptyList<String>()
            override suspend fun writeRule(id: String, versionId: String, original: MatchRule?, input: RuleInput): RuleWriteResult {
                assertEquals(stored, original)
                stored = stored.copy(id = versionId, number = stored.number + 1, points = input.points)
                writes++
                return RuleWriteResult.SAVED
            }
        }
        val manager = RuleManagementState(backing, { "second" }) { visible = it }
        manager.showRule(first.ruleId)
        manager.edit(first)
        assertNotNull(manager.editor).updatePoint(0, "60")
        manager.save()
        assertTrue(manager.readFailed)
        assertEquals(first.ruleId, manager.savedRuleAwaitingRefresh)
        assertEquals(listOf(first), visible)
        manager.edit(first)
        assertNull(manager.editor)
        manager.reload()
        assertEquals(first.ruleId, manager.savedRuleAwaitingRefresh)
        assertEquals(1, writes)

        failRead = false
        manager.reload()
        assertFalse(manager.readFailed)
        assertNull(manager.savedRuleAwaitingRefresh)
        assertEquals(first.ruleId, manager.selectedId)
        assertEquals(listOf(stored), visible)
        manager.edit(stored)
        assertEquals(stored, manager.editor?.original)
        assertEquals(1, writes)
    }

    @Test
    fun `exports only the selected league and date and restores history on cancel`() = immediate {
        loadRoster()
        val position = HistoryListPosition(3, 10)
        val target = LocalDate(2026, 12, 7)
        val previous = LocalDate(2026, 12, 6)
        val boundary = millis("2026-12-06T15:00:00Z")
        val first = historyMatch("day-match").copy(
            savedAtMillis = boundary + 180_000L, playedAtMillis = boundary + 60_000L,
        )
        val second = first.copy(
            id = "later-match", savedAtMillis = boundary + 120_000L, playedAtMillis = boundary + 120_000L,
        )
        val prior = first.copy(id = "previous", playedAtMillis = boundary - 60_000L)
        val sameDayElsewhere = correctionMatch().copy(
            id = "other-match", leagueId = "other", playedAtMillis = first.playedAtMillis,
        )
        repository.historyMatches = listOf(second, prior, sameDayElsewhere, first)
        state.openHistory()
        state.openCsvExport(LocalDate(2026, 12, 8), position)
        assertNull(state.csvExport)
        state.openCsvExport(target, position)
        val export = assertNotNull(state.csvExport)
        assertEquals(listOf("later-match", "day-match"), export.day.matches.map { it.id })
        export.move("D", 0)
        state.back()
        assertNull(state.csvExport)
        assertEquals(Screen.HISTORY, state.screen)
        assertEquals(position, state.historyListPosition)
        assertTrue(storedCsvOrders.isEmpty())

        state.openCsvExport(target, position)
        assertNotNull(state.csvExport).share { csv ->
            assertEquals("Initial_2026-12-07.csv", csv.name)
            assertEquals(
                listOf(
                    "1,00:01,東,20100,-19.9,,南,50000,70.0,,西,-1100,-61.1,,北,31000,11.0,",
                    "2,00:02,東,20100,-19.9,,南,50000,70.0,,西,-1100,-61.1,,北,31000,11.0,",
                ),
                csv.bytes.decodeToString().split("\r\n").drop(1),
            )
            CsvShareResult.OPENED
        }
        state.back()
        state.openCsvExport(previous, position)
        val priorDay = assertNotNull(state.csvExport)
        assertEquals(listOf("previous"), priorDay.day.matches.map { it.id })
        priorDay.move("C", 0)
        priorDay.share { csv ->
            assertEquals("Initial_2026-12-06.csv", csv.name)
            assertEquals(
                listOf("1,23:59,西,-1100,-61.1,,東,20100,-19.9,,南,50000,70.0,,北,31000,11.0,"),
                csv.bytes.decodeToString().split("\r\n").drop(1),
            )
            CsvShareResult.OPENED
        }
        state.back()
        state.back()
        state.back()
        state.openLeague("other")
        state.openHistory()
        state.openCsvExport(target, position)
        val otherLeague = assertNotNull(state.csvExport)
        assertEquals("other", otherLeague.league.id)
        assertEquals(listOf("other-match"), otherLeague.day.matches.map { it.id })
        assertEquals(listOf("A", "B", "C", "D"), otherLeague.players.map { it.id })
        otherLeague.share { csv ->
            assertEquals("Other_2026-12-07.csv", csv.name)
            assertEquals(
                listOf("1,00:01,東,35000,15.0,,南,40000,60.0,,西,15000,-25.0,,北,10000,-50.0,"),
                csv.bytes.decodeToString().split("\r\n").drop(1),
            )
            CsvShareResult.OPENED
        }
        assertEquals(listOf("C", "A", "B", "D"), storedCsvOrders[INITIAL_LEAGUE_ID])
    }

    @Test
    fun `rejects a future date without allocating a match ID or setting the save time`() = immediate {
        now = millis("2026-12-07T00:00:00Z")
        prepareMatch()
        applyDate(LocalDate(2026, 12, 7), "08", "59")
        now = millis("2026-12-06T14:59:00Z")
        state.save()
        assertTrue(state.dateSaveError)
        assertEquals(0, issuedIds)
        assertTrue(repository.saves.isEmpty())
        assertNull(state.taskDraft().pending)

        now = millis("2026-12-06T15:01:00Z")
        state.clearSpecifiedDate()
        state.save()
        val request = repository.saves.single()
        assertEquals(now, request.savedAtMillis)
        assertEquals(now, request.playedAtMillis)
    }

    @Test
    fun `keeps the original save time when a retry changes or clears the played date`() = immediate {
        now = millis("2026-12-07T14:59:00Z")
        prepareMatch()
        applyDate(LocalDate(2026, 12, 6), "21", "43")
        repository.saveResult = SaveResult.UNKNOWN
        state.save()
        val first = repository.saves.single()
        assertEquals(millis("2026-12-06T12:43:00Z"), first.playedAtMillis)
        assertEquals(now, first.savedAtMillis)

        now = first.playedAtMillis - 1
        repository.lookup = SaveResult.MISSING
        state.reconcile()
        assertEquals(listOf(first), repository.lookups)
        state.save()
        assertTrue(state.dateSaveError)
        assertEquals(listOf(first), repository.saves)

        now = millis("2026-12-07T15:01:00Z")
        applyDate(LocalDate(2026, 12, 6), "21", "44")
        repository.saveResult = SaveResult.MISSING
        state.save()
        assertEquals(first.copy(playedAtMillis = first.playedAtMillis + 60_000L), repository.saves.last())
        state.clearSpecifiedDate()
        repository.saveResult = SaveResult.SAVED
        state.save()
        assertEquals(first.copy(playedAtMillis = first.savedAtMillis), repository.saves.last())
        state.showScores()
        assertNull(state.specifiedPlayedAtMillis)
    }

    @Test
    fun `keeps the applied date when closing the date dialog or editing scores`() = immediate {
        now = millis("2026-12-07T00:00:00Z")
        prepareMatch()
        val date = LocalDate(2026, 12, 6)
        state.openDateEditor()
        state.applyDate(date, "24", "00")
        assertNotNull(state.dateEditor?.error)
        assertNull(state.specifiedPlayedAtMillis)
        state.applyDate(date, "21", "43")
        val played = assertNotNull(state.specifiedPlayedAtMillis)
        state.openDateEditor()
        state.back()
        assertNull(state.dateEditor)
        assertFalse(state.showScoreDiscard)

        state.fields[0].setTextAndPlaceCursorAtEnd("20200")
        state.fields[1].setTextAndPlaceCursorAtEnd("49900")
        state.openDateEditor()
        assertNull(state.dateEditor)
        assertFalse(state.canSave)
        state.confirm()
        assertEquals(played, state.specifiedPlayedAtMillis)
        state.openDateEditor()
        assertEquals(43, assertNotNull(state.dateEditor).initial.minute)
    }

    @Test
    fun `regroups and renumbers history in the correction editor time zone after changing only the date`() = immediate {
        now = millis("2026-12-07T03:00:00Z")
        loadRoster()
        repository.historyMatches = listOf(
            historyMatch("earlier").copy(playedAtMillis = millis("2026-12-06T21:00:00Z")),
            historyMatch("move").copy(playedAtMillis = millis("2026-12-07T02:00:00Z")),
        )
        state.openHistory()
        state.openHistoryMatch("move", HistoryListPosition())
        assertEquals(2, state.selectedHistoryMatch?.number)
        timeZone = TimeZone.UTC
        state.openCorrection()
        val editor = assertNotNull(state.correction)
        assertEquals(1, editor.originalNumber)
        timeZone = TimeZone.of("Asia/Tokyo")
        applyDate(LocalDate(2026, 12, 6), "23", "30")
        assertTrue(editor.canSave)
        assertTrue(editor.visibleConfirmation.rows.isEmpty())
        state.saveCorrection()
        val request = repository.corrections.single()
        assertEquals(request.original.seats, request.seats)
        assertEquals(millis("2026-12-06T23:30:00Z"), request.playedAtMillis)
        val moved = assertNotNull(state.selectedHistoryMatch)
        assertEquals(LocalDate(2026, 12, 6), moved.date)
        assertEquals("23:30", moved.time)
        assertEquals(2, moved.number)
        state.backFromHistory()
        assertEquals("move", state.historyReturnMatchId)
    }

    @Test
    fun `rejects future dates when writing a correction but still reconciles pending writes`() = immediate {
        now = millis("2026-12-07T03:00:00Z")
        loadRoster()
        val editor = openCorrection(correctionMatch())
        val date = LocalDate(2026, 12, 7)
        applyDate(date, "11", "59")
        now = millis("2026-12-07T02:58:00Z")
        state.saveCorrection()
        assertTrue(editor.dateSaveError)
        assertTrue(repository.corrections.isEmpty())
        correctScores(editor)
        state.saveCorrection()
        assertTrue(repository.corrections.isEmpty())

        now = millis("2026-12-07T03:01:00Z")
        repository.correctionResult = CorrectionResult.UNKNOWN
        state.saveCorrection()
        val request = repository.corrections.single()
        now = millis("2026-12-07T02:58:00Z")
        repository.correctionLookupResult = CorrectionResult.RETRY
        state.reconcileCorrection()
        assertEquals(listOf(request), repository.correctionLookups)
        assertEquals(CorrectionState.RETRY, editor.state)
        val confirmation = editor.visibleConfirmation
        state.saveCorrection()
        assertEquals(listOf(request), repository.corrections)
        assertTrue(editor.dateSaveError)
        assertEquals(request.playedAtMillis, editor.playedAtMillis)
        assertEquals(confirmation, editor.visibleConfirmation)

        now = millis("2026-12-07T03:01:00Z")
        state.saveCorrection()
        now = millis("2026-12-07T02:58:00Z")
        repository.correctionLookupResult = CorrectionResult.SAVED
        state.reconcileCorrection()
        assertEquals(repository.corrections, repository.correctionLookups)
        assertNull(state.correction)
    }

    private fun applyDate(date: LocalDate, hour: String, minute: String) {
        state.openDateEditor()
        assertNotNull(state.dateEditor)
        state.applyDate(date, hour, minute)
        assertNull(state.dateEditor)
    }

    private fun millis(value: String) = Instant.parse(value).toEpochMilliseconds()

    @Test
    fun `opens score entry after registering four distinct players and starts at the league list on reopening`() = immediate {
        state.loadLeagues()
        assertEquals(Screen.LEAGUES, state.screen)
        state.openLeague(INITIAL_LEAGUE_ID)
        assertEquals(Screen.STANDINGS, state.screen)
        assertFalse(state.canAddMatch)
        state.openHistory()
        assertEquals(Screen.HISTORY, state.screen)
        state.backFromHistory()
        state.showPlayers()
        state.openPlayerName(null)
        state.writePlayer(" A ")
        state.openPlayerName(null)
        state.writePlayer("A")
        assertEquals(NameResult.DUPLICATE, state.nameResult)
        assertEquals(Screen.PLAYER_NAME, state.screen)
        state.back()
        assertEquals(listOf("A"), state.players.map { it.name })
        listOf("B", "C", "D").forEach {
            state.openPlayerName(null)
            state.writePlayer(it)
        }
        state.back()
        state.showScores()
        assertEquals(Screen.SCORES, state.screen)
        val reopened = ChronicleState(repository, { error("unexpected ID") }, { 42L })
        reopened.loadLeagues()
        assertEquals(Screen.LEAGUES, reopened.screen)
    }

    @Test
    fun `returns to the roster and keeps the player ID after renaming a player`() = immediate {
        state.loadLeagues()
        state.openLeague(INITIAL_LEAGUE_ID)
        state.showPlayers()
        state.openPlayerName(null)
        state.writePlayer("A")
        assertEquals(Screen.PLAYERS, state.screen)
        state.openPlayerName(state.players.single())
        state.writePlayer("A changed")
        assertEquals(Screen.PLAYERS, state.screen)
        assertEquals(Player("A", "A changed"), state.players.single())
    }

    @Test
    fun `reuses the original match ID and save time when retrying with edited input`() = immediate {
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
    fun `keeps confirmed input locked when the first save reports a conflict`() = immediate {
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
    fun `keeps using the pending save request until reconciliation succeeds`() = immediate {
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
    fun `locks the confirmed input and prevents another write when reconciliation reports a conflict`() = immediate {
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
    fun `blocks retry and allows discarding the input when a pending save was deleted`() = immediate {
        prepareMatch()
        repository.saveResult = SaveResult.UNKNOWN
        repository.lookup = SaveResult.DELETED
        state.save()
        state.reconcile()
        assertEquals(SaveState.DELETED, state.saveState)
        assertEquals(listOf(repository.saves.single()), repository.lookups)
        assertFalse(state.canSave)
        state.save()
        assertEquals(1, repository.saves.size)
        state.back()
        assertTrue(state.showScoreDiscard)
        state.discardScore()
        assertEquals(Screen.STANDINGS, state.screen)
    }

    @Test
    fun `ignores a concurrent save and retries with the original request and confirmed rule`() = immediate {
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
    fun `allows retrying the standings read and returning to the league list after a read fails`() = immediate {
        state.loadLeagues()
        repository.pauseResults = true
        val read = start { state.openLeague(INITIAL_LEAGUE_ID) }
        assertEquals(StandingsLoad.Loading, state.standings)
        repository.resultsRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        read.check()
        assertEquals(StandingsLoad.Failed, state.standings)
        val retried = start { state.retryStandings() }
        repository.resultsRequests.removeAt(0).resume(LeagueStandingsSource(repository.roster, emptyList()))
        retried.check()
        assertEquals(0, assertIs<StandingsLoad.Ready>(state.standings).result.matchCount)
        state.back()
        assertEquals(Screen.LEAGUES, state.screen)
    }

    @Test
    fun `keeps the newer standings when an earlier read succeeds or fails later`() = immediate {
        repository.roster.addAll(listOf("A", "B", "C", "D").map { Player(it, it) })
        state.loadLeagues()
        repository.pauseResults = true
        for (failed in listOf(false, true)) {
            val earlier = start { state.openLeague(INITIAL_LEAGUE_ID) }
            state.back()
            val newer = start { state.openLeague("other") }
            val current = LeagueStandingsSource(repository.roster, listOf(historyMatch("current")))
            repository.resultsRequests.removeAt(1).resume(current)
            newer.check()
            val expected = StandingsLoad.Ready(calculateLeagueStandings(current))
            assertEquals(expected, state.standings)
            val old = repository.resultsRequests.removeAt(0)
            if (failed) old.resumeWithException(IllegalStateException("old read failed"))
            else old.resume(LeagueStandingsSource(repository.roster, emptyList()))
            earlier.check()
            assertEquals(expected, state.standings)
            state.back()
        }
    }

    @Test
    fun `restores the current score editor from a draft while an earlier standings read is still pending`() = immediate {
        loadRoster()
        val restored = ChronicleState(repository, { "unused" }, { now }, state.taskDraft())
        repository.pauseResults = true
        val restoring = start { restored.loadLeagues() }
        val oldRead = repository.resultsRequests.removeAt(0)
        restored.back()
        repository.pauseResults = false
        restored.openLeague("other")
        restored.showScores()
        restored.select(0, "A")
        restored.fields[0].setTextAndPlaceCursorAtEnd("45000")
        val draft = restored.taskDraft()
        assertEquals("other", draft.leagueId)
        assertEquals(true, draft.showingScores)
        val restoredAgain = ChronicleState(repository, { "unused" }, { now }, draft)
        restoredAgain.loadLeagues()
        assertEquals("other", restoredAgain.activeLeague?.id)
        assertEquals(Screen.SCORES, restoredAgain.screen)
        assertEquals("45000", restoredAgain.fields[0].text.toString())
        val currentOptions = assertIs<MatchRuleOptions.Ready>(restored.scoreRuleOptions)
        repository.pauseRules = true
        oldRead.resume(LeagueStandingsSource(repository.roster, emptyList()))
        assertTrue(repository.ruleReads.isEmpty())
        restoring.check()
        assertEquals(Screen.SCORES, restored.screen)
        assertEquals(currentOptions, restored.scoreRuleOptions)
    }

    @Test
    fun `defaults to top players when the history display preference is absent or unknown`() {
        assertEquals(HistoryPlayerDisplay.TOP, state.historyPlayerDisplay)
        storedHistoryDisplay = "unknown"
        val restored = ChronicleState(repository, { "unused" }, { now }, historyDisplayStorage = historyDisplayStorage)
        assertEquals(HistoryPlayerDisplay.TOP, restored.historyPlayerDisplay)
    }

    @Test
    fun `restores the last player display choice from preferences when recreating state`() {
        for (display in HistoryPlayerDisplay.entries) {
            state.selectHistoryPlayerDisplay(display)
            assertEquals(display, state.historyPlayerDisplay)
            val restored = ChronicleState(repository, { "unused" }, { now }, historyDisplayStorage = historyDisplayStorage)
            assertEquals(display, restored.historyPlayerDisplay)
        }
    }

    @Test
    fun `uses the latest display preference when pending history finishes loading`() = immediate {
        loadRoster()
        repository.pauseResults = true
        val pending = start { state.openHistory() }

        state.selectHistoryPlayerDisplay(HistoryPlayerDisplay.HIDDEN)
        assertEquals(HistoryPlayerDisplay.HIDDEN, state.historyPlayerDisplay)
        state.selectHistoryPlayerDisplay(HistoryPlayerDisplay.ALL)
        repository.resultsRequests.single().resume(LeagueStandingsSource(repository.roster.toList(), listOf(historyMatch("pending"))))
        pending.check()

        assertEquals(HistoryPlayerDisplay.ALL, state.historyPlayerDisplay)
        val match = assertIs<HistoryLoad.Ready>(state.history).days.single().matches.single()
        assertEquals(listOf("B", "D", "A", "C"), match.playerRows(state.historyPlayerDisplay).map { it.name })
        assertTrue(repository.saves.isEmpty())
        assertTrue(repository.corrections.isEmpty())
    }

    @Test
    fun `distinguishes loading from empty history and lets a failed read be retried`() = immediate {
        loadRoster()
        repository.pauseResults = true
        val empty = start { state.openHistory() }
        assertEquals(HistoryLoad.Loading, state.history)
        repository.resultsRequests.removeAt(0).resume(LeagueStandingsSource(repository.roster.toList(), emptyList()))
        empty.check()
        assertEquals(HistoryLoad.Ready(emptyList(), repository.roster), state.history)
        repository.pauseResults = false
        state.backFromHistory()
        assertEquals(Screen.STANDINGS, state.screen)

        repository.pauseResults = true
        val failure = start { state.openHistory() }
        repository.resultsRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        failure.check()
        assertEquals(HistoryLoad.Failed, state.history)
        val retried = start { state.retryHistory() }
        assertEquals(HistoryLoad.Loading, state.history)
        repository.resultsRequests.removeAt(0).resume(LeagueStandingsSource(repository.roster.toList(), listOf(historyMatch("retry"))))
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
        repository.pauseResults = false
        state.backFromHistory()
        assertFalse(state.canSave)
        assertEquals(HistoryListPosition(), state.historyListPosition)
        assertNull(state.historyReturnMatchId)
    }

    @Test
    fun `opens history and exports the remaining matches when rule candidates cannot be loaded`() = immediate {
        loadRoster()
        val first = historyMatch("first")
        val second = first.copy(id = "second", playedAtMillis = first.playedAtMillis + 60_000L)
        repository.historyMatches = listOf(first, second)
        repository.failRules = true

        state.openHistory()
        assertIs<HistoryLoad.Ready>(state.history)
        state.openHistoryMatch(second.id, HistoryListPosition())
        assertEquals(second, state.selectedHistoryMatch?.saved)
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()

        val day = assertIs<HistoryLoad.Ready>(state.history).days.single()
        assertEquals(first, day.matches.single().saved)
        state.openCsvExport(day.date, HistoryListPosition())
        assertNotNull(state.csvExport).share { csv ->
            assertEquals(2, csv.bytes.decodeToString().split("\r\n").size)
            CsvShareResult.OPENED
        }
    }

    @Test
    fun `corrects scores with the saved rule and can retry loading rule candidates`() = immediate {
        loadRoster()
        val match = correctionMatch()
        repository.failRules = true
        val editor = openCorrection(match)
        assertEquals(MatchRuleOptions.Failed, editor.ruleOptions)
        assertEquals(match.rule, editor.rule)
        editor.selectRule(repository.saikouisen)
        assertEquals(match.rule, editor.rule)
        correctScores(editor)
        state.saveCorrection()
        assertEquals(match.rule.id, repository.corrections.single().ruleId)
        assertEquals(match.rule, state.selectedHistoryMatch?.saved?.rule)

        state.openCorrection()
        val reopened = assertNotNull(state.correction)
        assertEquals("45000", reopened.fields.first().text.toString())
        assertEquals(MatchRuleOptions.Failed, reopened.ruleOptions)
        reopened.fields.first().setTextAndPlaceCursorAtEnd("45100")
        repository.failRules = false
        state.retryCorrectionRules()
        assertIs<MatchRuleOptions.Ready>(reopened.ruleOptions)
        assertEquals("45100", reopened.fields.first().text.toString())
        reopened.selectRule(repository.saikouisen)
        assertEquals(repository.saikouisen, reopened.rule)
    }

    @Test
    fun `returns from failed history without retrying the read`() = immediate {
        loadRoster()
        repository.pauseResults = true
        val read = start { state.openHistory() }
        repository.resultsRequests.removeAt(0).resumeWithException(IllegalStateException("read failed"))
        read.check()
        assertEquals(Screen.HISTORY, state.screen)
        assertEquals(HistoryLoad.Failed, state.history)

        repository.pauseResults = false
        state.backFromHistory()
        assertEquals(Screen.STANDINGS, state.screen)
        assertFalse(state.canSave)
    }

    @Test
    fun `stays on standings when a history read completes after closing history`() = immediate {
        loadRoster()
        repository.pauseResults = true
        val closed = start { state.openHistory() }
        repository.pauseResults = false
        state.backFromHistory()
        repository.resultsRequests.removeAt(0).resume(LeagueStandingsSource(repository.roster.toList(), listOf(historyMatch("closed"))))
        closed.check()
        assertEquals(Screen.STANDINGS, state.screen)
        assertFalse(state.canSave)
    }

    @Test
    fun `keeps the reopened history when a previous read fails`() = immediate {
        loadRoster()
        repository.pauseResults = true
        val previous = start { state.openHistory() }
        repository.pauseResults = false
        state.backFromHistory()
        repository.pauseResults = true
        val current = start { state.openHistory() }

        repository.resultsRequests.removeAt(1).resume(LeagueStandingsSource(repository.roster.toList(), listOf(historyMatch("current"))))
        current.check()
        repository.resultsRequests.removeAt(0).resumeWithException(IllegalStateException("old read failed"))
        previous.check()
        val ready = assertIs<HistoryLoad.Ready>(state.history)
        assertEquals("current", ready.days.single().matches.single().id)
    }

    @Test
    fun `blocks leaving while a save is unresolved and allows discarding after a conflict is confirmed`() = immediate {
        prepareMatch()
        repository.saveResult = SaveResult.UNKNOWN
        state.save()
        state.back()
        assertEquals(Screen.SCORES, state.screen)
        assertFalse(state.showScoreDiscard)
        repository.lookup = SaveResult.CONFLICT
        state.reconcile()
        state.back()
        assertTrue(state.showScoreDiscard)
        state.keepScore()
        assertEquals(SaveState.CONFLICT, state.saveState)
        state.back()
        state.discardScore()
        assertEquals(Screen.STANDINGS, state.screen)
        assertEquals(1, repository.saves.size)
        state.showScores()
        assertTrue(state.fields.all { it.text.isEmpty() })
    }

    @Test
    fun `uses the selected league for confirmation and saving and stays in that league after correction`() = immediate {
        repository.roster.addAll(listOf("A", "B", "C", "D", "E").map { Player(it, it) })
        state.loadLeagues()
        state.openLeague("other")
        state.showScores()
        assertEquals(listOf("A", "B", "C", "D"), state.players.map { it.id })
        fillAndConfirmMatch()
        assertEquals("+80.0 pt", state.visibleConfirmation.rows[1].points)
        state.save()
        val saved = repository.saves.single()
        assertEquals("other", saved.leagueId)
        assertEquals("other-rule", saved.ruleId)
        assertEquals(Screen.STANDINGS, state.screen)
        val editor = openCorrection(correctionMatch().copy(leagueId = "other"))
        correctScores(editor)
        state.saveCorrection()
        assertEquals("other", repository.corrections.single().original.leagueId)
        assertEquals("other", state.activeLeague?.id)
    }

    @Test
    fun `keeps confirmed input until the user agrees to discard it`() = immediate {
        prepareMatch()
        state.back()
        assertTrue(state.showScoreDiscard)
        state.keepScore()
        assertTrue(state.canSave)
        assertEquals("20100", state.fields.first().text.toString())
        state.back()
        state.discardScore()
        assertEquals(Screen.STANDINGS, state.screen)
        assertTrue(repository.saves.isEmpty())
        state.showScores()
        assertTrue(state.fields.all { it.text.isEmpty() })
        assertTrue(state.seats.all { it == null })
    }

    @Test
    fun `ignores back gestures from a saved editor on standings and in a replacement editor`() = immediate {
        prepareMatch()
        repository.pause = true
        val saving = start { state.save() }
        val oldEditor = state.matchEditorToken
        assertTrue(oldEditor != 0)
        repository.pending!!.resume(SaveResult.SAVED)
        saving.check()
        state.backFromMatchEditor(oldEditor)
        assertEquals(Screen.STANDINGS, state.screen)

        state.showScores()
        state.select(0, "A")
        state.backFromMatchEditor(oldEditor)
        assertFalse(state.showScoreDiscard)
        state.backFromMatchEditor(state.matchEditorToken)
        assertTrue(state.showScoreDiscard)
    }

    @Test
    fun `uses the saved rule for corrections and requires reconfirmation after score edits`() = immediate {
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
    fun `requires explicit zero deposits and confirmation in the selected rule before saving`() = immediate {
        loadRoster()
        val original = correctionMatch()
        val scores = listOf(26000, 34000, 27000, 13000)
        val match = original.copy(seats = original.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) })
        val editor = openCorrection(match)
        editor.confirm()
        assertEquals(repository.mLeague, editor.rule)
        assertNull(editor.depositText)
        val originalConfirmation = editor.visibleConfirmation
        editor.selectRule(repository.mLeague)
        assertEquals(originalConfirmation, editor.visibleConfirmation)
        editor.selectRule(repository.saikouisen)
        assertEquals(repository.saikouisen, editor.rule)
        assertTrue(editor.visibleConfirmation.rows.isEmpty())
        assertEquals(match.seats.map { it.player.id }, editor.seats)
        assertEquals(match.seats.map { it.score.toString() }, editor.fields.map { it.text.toString() })
        assertEquals(match.playedAtMillis, editor.playedAtMillis)
        assertEquals("", editor.depositText)
        editor.confirm()
        assertNotNull(editor.visibleConfirmation.depositError)
        assertFalse(editor.canSave)
        editor.changeDeposit("0")
        assertNull(editor.visibleConfirmation.depositError)
        editor.confirm()
        assertNotNull(editor.visibleConfirmation.calculationError)
        assertFalse(editor.canSave)
        editor.fields[0].setTextAndPlaceCursorAtEnd("46000")
        editor.confirm()
        assertTrue(editor.canSave)
        val confirmed = editor.visibleConfirmation
        editor.selectRule(repository.saikouisen)
        assertEquals(confirmed, editor.visibleConfirmation)
        state.saveCorrection()
        assertEquals(SAIKOUISEN_RULE_ID, repository.corrections.single().ruleId)
        assertEquals(repository.saikouisen, state.selectedHistoryMatch?.saved?.rule)
        assertEquals(0, state.selectedHistoryMatch?.saved?.remainingDeposits)
        assertEquals(listOf("A"), assertIs<HistoryLoad.Ready>(state.history).days.single().matches.single().leaders)
    }

    @Test
    fun `asks before discarding a rule only change`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val editor = openCorrection(match)
        editor.selectRule(repository.saikouisen)
        state.backFromHistory()
        assertTrue(editor.showDiscard)
        state.dismissCorrectionDiscard()
        assertEquals(repository.saikouisen, editor.rule)
        state.backFromHistory()
        state.discardCorrection()
        assertNull(state.correction)
        assertEquals(match, state.selectedHistoryMatch?.saved)
        assertTrue(repository.corrections.isEmpty())
    }

    @Test
    fun `keeps the deposit draft while its field is hidden and ignores it when closing`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val editor = openCorrection(match)
        editor.selectRule(repository.saikouisen)
        editor.changeDeposit("1")
        editor.selectRule(repository.mLeague)
        assertNull(editor.depositText)
        editor.selectRule(repository.saikouisen)
        assertEquals("1", editor.depositText)
        editor.selectRule(repository.mLeague)
        state.backFromHistory()
        assertFalse(editor.showDiscard)
        assertNull(state.correction)
        assertEquals(match, state.selectedHistoryMatch?.saved)
    }

    @Test
    fun `saves a date only correction after restoring the saved rule without restoring confirmation`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val editor = openCorrection(match)
        editor.confirm()
        assertTrue(editor.visibleConfirmation.rows.isNotEmpty())
        editor.selectRule(repository.saikouisen)
        editor.changeDeposit("1")
        editor.confirm()
        assertNotNull(editor.visibleConfirmation.calculationError)
        editor.selectRule(repository.mLeague)
        assertNull(editor.visibleConfirmation.calculationError)
        assertTrue(editor.visibleConfirmation.rows.isEmpty())
        assertFalse(editor.canSave)
        val date = match.playedAtMillis - 60_000L
        editor.changeDate(date)
        assertTrue(editor.canSave)
        state.saveCorrection()
        val request = repository.corrections.single()
        assertEquals(INITIAL_RULE_ID, request.ruleId)
        assertEquals(request.original.seats, request.seats)
        assertEquals(date, request.playedAtMillis)
    }

    @Test
    fun `restores saved deposits and validates the M League total when changing back`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val scores = listOf(45000, 34000, 27000, 13000)
        val editor = openCorrection(match.copy(
            rule = repository.saikouisen,
            seats = match.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) },
        ))
        assertEquals(repository.saikouisen, editor.rule)
        assertEquals("1", editor.depositText)
        editor.confirm()
        assertTrue(editor.visibleConfirmation.rows.isNotEmpty())
        editor.selectRule(repository.mLeague)
        assertNull(editor.depositText)
        assertTrue(editor.visibleConfirmation.rows.isEmpty())
        editor.confirm()
        assertNotNull(editor.visibleConfirmation.calculationError)
        assertFalse(editor.canSave)
        editor.fields[0].setTextAndPlaceCursorAtEnd("26000")
        val date = match.playedAtMillis - 60_000L
        editor.changeDate(date)
        state.saveCorrection()
        assertTrue(repository.corrections.isEmpty())
        editor.confirm()
        assertEquals(listOf("-14.0 pt", "+54.0 pt", "+7.0 pt", "-47.0 pt"), editor.visibleConfirmation.rows.map { it.points })
        assertTrue(editor.canSave)
        state.saveCorrection()
        val request = repository.corrections.single()
        assertEquals(INITIAL_RULE_ID, request.ruleId)
        assertEquals(date, request.playedAtMillis)
        assertEquals(listOf(26000, 34000, 27000, 13000), request.seats.map { it.score })
        assertEquals(repository.mLeague, state.selectedHistoryMatch?.saved?.rule)
        assertNull(state.selectedHistoryMatch?.saved?.remainingDeposits)
    }

    @Test
    fun `updates the history detail and list after a correction and keeps the league selected on return`() = immediate {
        loadRoster()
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
        assertEquals(Screen.STANDINGS, state.screen)
        assertEquals(INITIAL_LEAGUE_ID, state.activeLeague?.id)
    }

    @Test
    fun `keeps the saved match details when discarding a correction`() = immediate {
        loadRoster()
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
        assertEquals(Screen.STANDINGS, state.screen)
    }

    @Test
    fun `keeps the original correction request and only retries after reconciliation`() = immediate {
        loadRoster()
        val editor = openCorrection(correctionMatch())
        editor.selectRule(repository.saikouisen)
        listOf("45000", "34000", "27000", "13000").forEachIndexed { index, score ->
            editor.fields[index].setTextAndPlaceCursorAtEnd(score)
        }
        editor.changeDeposit("1")
        editor.confirm()
        assertTrue(editor.canSave)
        assertEquals(listOf("+45.0 pt", "+14.0 pt", "-13.0 pt", "-47.0 pt"), editor.visibleConfirmation.rows.map { it.points })
        val confirmation = editor.visibleConfirmation
        repository.pauseCorrection = true
        val saving = start { state.saveCorrection() }
        assertEquals(CorrectionState.SAVING, editor.state)
        state.saveCorrection()
        state.backFromHistory()
        assertFalse(editor.showDiscard)
        val request = repository.corrections.single()
        assertEquals(INITIAL_RULE_ID, request.original.ruleId)
        assertEquals(SAIKOUISEN_RULE_ID, request.ruleId)
        assertNotNull(repository.correctionRequest).resume(CorrectionResult.UNKNOWN)
        saving.check()
        assertEquals(CorrectionState.UNKNOWN, editor.state)
        editor.selectRule(repository.mLeague)
        assertEquals(repository.saikouisen, editor.rule)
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
        assertEquals(List(3) { request }, repository.correctionLookups)
        assertEquals(repository.saikouisen, state.selectedHistoryMatch?.saved?.rule)
        assertEquals(1, state.selectedHistoryMatch?.saved?.remainingDeposits)
        assertEquals(listOf("A"), state.selectedHistoryMatch?.leaders)
    }

    @Test
    fun `returns to details before refreshing renamed rules after reconciliation`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val other = match.copy(id = "another", playedAtMillis = match.playedAtMillis + 60_000L)
        repository.historyMatches = listOf(match, other)
        state.openHistory()
        state.openHistoryMatch(match.id, HistoryListPosition())
        state.openCorrection()
        correctScores(assertNotNull(state.correction))
        repository.correctionResult = CorrectionResult.UNKNOWN
        state.saveCorrection()
        val request = repository.corrections.single()
        val renamed = repository.mLeague.copy(name = "改名後")
        repository.correctionLookupResult = CorrectionResult.SAVED
        repository.pauseRules = true
        val reconciled = start { state.reconcileCorrection() }

        assertEquals(listOf(request), repository.correctionLookups)
        assertNull(state.correction)
        assertTrue(state.correctionSaved)
        assertEquals(match.rule, state.selectedHistoryMatch?.saved?.rule)
        assertEquals(45_000, state.selectedHistoryMatch?.saved?.seats?.first()?.score)
        repository.ruleReads.single().resume(listOf(renamed))
        reconciled.check()

        assertEquals(renamed, state.selectedHistoryMatch?.saved?.rule)
        val matches = assertIs<HistoryLoad.Ready>(state.history).days.flatMap { it.matches }
        assertEquals(renamed, matches.single { it.id == other.id }.saved.rule)
    }

    @Test
    fun `saves with rule reads pending and refreshes names without switching the open match`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val other = match.copy(id = "another", playedAtMillis = match.playedAtMillis + 60_000L)
        repository.historyMatches = listOf(match, other)
        state.openHistory()
        state.openHistoryMatch(match.id, HistoryListPosition())

        repository.pauseRules = true
        val opening = start { state.openCorrection() }
        val editor = assertNotNull(state.correction)
        assertEquals(MatchRuleOptions.Loading, editor.ruleOptions)
        correctScores(editor)
        val saved = start { state.saveCorrection() }
        assertEquals(match.rule.id, repository.corrections.single().ruleId)
        assertNull(state.correction)
        assertTrue(state.correctionSaved)
        assertEquals(match.id, state.selectedHistoryMatch?.id)
        assertEquals(45_000, state.selectedHistoryMatch?.saved?.seats?.first()?.score)

        state.backFromHistory()
        state.openHistoryMatch(other.id, HistoryListPosition())
        val selected = assertNotNull(state.selectedHistoryMatch)
        val renamed = match.rule.copy(name = "改名後")
        assertEquals(2, repository.ruleReads.size)
        repository.ruleReads[1].resume(listOf(renamed))
        repository.ruleReads[0].resume(listOf(renamed))
        saved.check()
        opening.check()
        assertEquals(selected.copy(saved = other.copy(rule = renamed)), state.selectedHistoryMatch)
        val matches = assertIs<HistoryLoad.Ready>(state.history).days.flatMap { it.matches }
        assertTrue(matches.all { it.saved.rule == renamed })
        assertEquals(45_000, matches.single { it.id == match.id }.saved.seats.first().score)
        assertFalse(state.correctionSaved)
    }

    @Test
    fun `opens the latest match after a correction conflict or returns to refreshed history if it is gone`() = immediate {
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
        repository.pauseResults = true
        val reopening = start { state.reopenCorrection() }
        state.reopenCorrection()
        state.backFromHistory()
        assertEquals(CorrectionState.RELOADING, editor.state)
        assertEquals(1, repository.resultsRequests.size)
        repository.resultsRequests.single().resumeWithException(IllegalStateException("read failed"))
        reopening.check()
        assertEquals(CorrectionState.RELOAD_FAILED, editor.state)
        repository.pauseResults = false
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

    @Test
    fun `cancels deletion and deletes only the confirmed duplicate before refreshing standings`() = immediate {
        val matches = openDeletionFixture()
        state.openDeletionConfirmation()
        assertTrue(state.showDeletionConfirmation)
        state.dismissDeletionConfirmation()
        state.deleteHistoryMatch()
        assertTrue(repository.deletions.isEmpty())
        assertEquals(matches[1].id, state.selectedHistoryMatch?.id)
        val before = calculateLeagueStandings(LeagueStandingsSource(repository.roster, matches))

        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        state.deleteHistoryMatch()
        val request = repository.deletions.single()
        assertEquals(matches[1].id, request.id)
        assertEquals(matches[1].playedAtMillis, request.playedAtMillis)
        assertEquals(INITIAL_LEAGUE_ID, request.leagueId)
        assertEquals(matches[1].rule.id, request.ruleId)
        assertEquals(matches[1].seats.map { SeatScore(it.seat, it.player.id, it.score) }, request.seats)
        assertNull(state.selectedHistoryMatch)
        assertTrue(state.deletionSucceeded)
        assertEquals(matches[0].id, state.historyReturnMatchId)
        val days = assertIs<HistoryLoad.Ready>(state.history).days
        assertEquals(listOf(2, 1), days.first().matches.map { it.number })
        assertEquals(listOf(matches[2].id, matches[0].id), days.first().matches.map { it.id })
        state.back()
        val after = assertIs<StandingsLoad.Ready>(state.standings).result
        assertEquals(before.matchCount - 1, after.matchCount)
        assertEquals(calculateLeagueStandings(LeagueStandingsSource(repository.roster, matches - matches[1])), after)
    }

    @Test
    fun `blocks conflicting actions while deleting or checking and requires confirmation to retry`() = immediate {
        val matches = openDeletionFixture()
        state.openDeletionConfirmation()
        repository.pauseDeletion = true
        val deleting = start { state.deleteHistoryMatch() }
        val token = state.matchEditorToken
        assertTrue(token != 0)
        assertEquals(DeletionState.DELETING, state.deletionState)
        state.backFromMatchEditor(token)
        state.back()
        state.openCorrection()
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        state.reconcileDeletion()
        assertNull(state.correction)
        assertEquals(matches[1].id, state.selectedHistoryMatch?.id)
        assertEquals(1, repository.deletions.size)
        assertTrue(repository.deletionLookups.isEmpty())
        assertNotNull(repository.deletionRequest).resume(DeletionResult.UNKNOWN)
        deleting.check()
        assertEquals(DeletionState.UNKNOWN, state.deletionState)

        repository.pauseDeletionLookup = true
        val checking = start { state.reconcileDeletion() }
        assertEquals(DeletionState.CHECKING, state.deletionState)
        state.back()
        state.openCorrection()
        state.reconcileDeletion()
        assertNull(state.correction)
        assertEquals(matches[1].id, state.selectedHistoryMatch?.id)
        assertEquals(repository.deletions, repository.deletionLookups)
        assertNotNull(repository.deletionLookupRequest).resume(DeletionResult.RETRY)
        checking.check()
        assertEquals(DeletionState.RETRY, state.deletionState)
        state.deleteHistoryMatch()
        assertEquals(1, repository.deletions.size)
        repository.pauseDeletion = false
        state.openDeletionConfirmation()
        assertTrue(state.showDeletionConfirmation)
        state.deleteHistoryMatch()
        assertNull(state.selectedHistoryMatch)
        assertEquals(2, repository.deletions.size)
        assertEquals(repository.deletions[0], repository.deletions[1])
        state.backFromMatchEditor(token)
        assertEquals(Screen.HISTORY, state.screen)
    }

    @Test
    fun `reloads the original league on back after an uncertain deletion and restores its row after retry`() = immediate {
        val matches = openDeletionFixture()
        repository.deletionResult = DeletionResult.UNKNOWN
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        state.reconcileDeletion()
        assertEquals(DeletionState.UNKNOWN, state.deletionState)
        repository.failHistory = true
        state.backFromMatchEditor(state.matchEditorToken)
        assertNull(state.selectedHistoryMatch)
        assertIs<HistoryLoad.Failed>(state.history)
        repository.failHistory = false
        state.retryHistory()
        assertEquals(matches[1].id, state.historyReturnMatchId)
        assertEquals(INITIAL_LEAGUE_ID, state.activeLeague?.id)
        assertEquals(1, repository.deletions.size)
        assertFalse(state.deletionSucceeded)
    }

    @Test
    fun `uses the same day neighbor after returning from an uncertain deletion whose target is gone`() = immediate {
        val matches = openDeletionFixture()
        state.back()
        state.openHistoryMatch(matches[0].id, HistoryListPosition())
        repository.deletionResult = DeletionResult.UNKNOWN
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        repository.historyMatches = matches - matches[0]
        repository.failHistory = true
        state.back()
        assertIs<HistoryLoad.Failed>(state.history)
        repository.failHistory = false
        state.retryHistory()
        assertEquals(matches[1].id, state.historyReturnMatchId)
        assertEquals(1, repository.deletions.size)
        assertFalse(state.deletionSucceeded)
    }

    @Test
    fun `announces deletion if reconciliation finds that the original request succeeded`() = immediate {
        val matches = openDeletionFixture()
        repository.deletionResult = DeletionResult.UNKNOWN
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        repository.deletionLookupResult = DeletionResult.DELETED
        state.reconcileDeletion()
        assertEquals(repository.deletions, repository.deletionLookups)
        assertNull(state.selectedHistoryMatch)
        assertEquals(matches[0].id, state.historyReturnMatchId)
        assertTrue(state.deletionSucceeded)
        state.dismissDeletionSuccess()
        assertFalse(state.deletionSucceeded)
    }

    @Test
    fun `opens the latest details when rechecking an uncertain deletion finds a changed record`() = immediate {
        val matches = openDeletionFixture()
        val original = matches[1]
        val latest = original.copy(rule = repository.mLeague.copy(id = "revised"))
        repository.deletionResult = DeletionResult.UNKNOWN
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()

        repository.historyMatches = matches.map { if (it.id == original.id) latest else it }
        repository.deletionLookupResult = DeletionResult.CONFLICT
        state.reconcileDeletion()
        assertEquals(repository.deletions, repository.deletionLookups)
        assertEquals(DeletionState.CONFLICT, state.deletionState)
        assertEquals(original, state.selectedHistoryMatch?.saved)
        state.openDeletionConfirmation()
        assertFalse(state.showDeletionConfirmation)

        state.reopenAfterDeletionConflict()
        assertEquals(latest, state.selectedHistoryMatch?.saved)
        assertNull(state.deletionState)
        state.openDeletionConfirmation()
        assertTrue(state.showDeletionConfirmation)
        assertEquals(1, repository.deletions.size)
    }

    @Test
    fun `refreshes history without announcing deletion when the target is already missing`() = immediate {
        val matches = openDeletionFixture()
        repository.historyMatches = matches - matches[1]
        repository.deletionResult = DeletionResult.MISSING
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        assertNull(state.selectedHistoryMatch)
        assertEquals(matches[0].id, state.historyReturnMatchId)
        assertFalse(state.deletionSucceeded)
    }

    @Test
    fun `retains the adjacent return row when reading history after deletion must be retried`() = immediate {
        val matches = openDeletionFixture()
        state.openDeletionConfirmation()
        repository.failHistory = true
        state.deleteHistoryMatch()
        assertNull(state.selectedHistoryMatch)
        assertIs<HistoryLoad.Failed>(state.history)
        repository.failHistory = false
        state.retryHistory()
        assertEquals(matches[0].id, state.historyReturnMatchId)
        assertEquals(1, repository.deletions.size)
    }

    @Test
    fun `returns to the start after a failed history load if every adjacent match is gone`() = immediate {
        val matches = openDeletionFixture()
        assertEquals(HistoryListPosition(4, 10), state.historyListPosition)
        state.openDeletionConfirmation()
        repository.failHistory = true
        state.deleteHistoryMatch()
        assertIs<HistoryLoad.Failed>(state.history)

        repository.historyMatches = listOf(matches.last())
        repository.failHistory = false
        state.retryHistory()
        assertEquals(matches.last().id, assertIs<HistoryLoad.Ready>(state.history).days.single().matches.single().id)
        assertNull(state.historyReturnMatchId)
        assertEquals(HistoryListPosition(), state.historyListPosition)
    }

    @Test
    fun `requires opening the latest record after a deletion conflict`() = immediate {
        val matches = openDeletionFixture()
        val changed = matches[1].copy(rule = repository.mLeague.copy(id = "revised"))
        repository.deletionResult = DeletionResult.CONFLICT
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        assertEquals(DeletionState.CONFLICT, state.deletionState)
        state.openDeletionConfirmation()
        assertFalse(state.showDeletionConfirmation)
        repository.historyMatches = matches.map { if (it.id == changed.id) changed else it }
        repository.failHistory = true
        state.reopenAfterDeletionConflict()
        assertEquals(DeletionState.RELOAD_FAILED, state.deletionState)
        repository.failHistory = false
        state.reopenAfterDeletionConflict()
        assertEquals(changed, state.selectedHistoryMatch?.saved)
        assertNull(state.deletionState)
        state.openDeletionConfirmation()
        assertTrue(state.showDeletionConfirmation)
        assertEquals(1, repository.deletions.size)
    }

    @Test
    fun `exports a new league member included in history after a conflict reload`() = immediate {
        val matches = openDeletionFixture()
        repository.deletionResult = DeletionResult.CONFLICT
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()

        val newMember = Player("E", "E")
        repository.roster += newMember
        val original = matches[1]
        val east = original.seats.single { it.seat == Seat.EAST }
        val updated = original.copy(seats = original.seats.map { seat ->
            if (seat == east) seat.copy(player = newMember) else seat
        })
        repository.historyMatches = matches.map { if (it.id == updated.id) updated else it }

        state.reopenAfterDeletionConflict()
        val match = assertNotNull(state.selectedHistoryMatch)
        assertEquals(updated, match.saved)
        state.backFromHistory()
        val day = assertIs<HistoryLoad.Ready>(state.history).days.single { match in it.matches }
        state.openCsvExport(day.date, HistoryListPosition())
        assertNotNull(state.csvExport).share { csv ->
            val rows = csv.bytes.decodeToString().split("\r\n")
            assertEquals(listOf("E 席", "E 素点", "E 成績ポイント", "E ペナルティ"), rows.first().split(',').takeLast(4))
            val updatedRow = rows.drop(1).single { it.substringBefore(',') == match.number.toString() }
            assertEquals(listOf("東", east.score.toString()), updatedRow.split(',').takeLast(4).take(2))
            CsvShareResult.OPENED
        }
    }

    @Test
    fun `returns to the previous row when deleting the bottom match and removes empty days`() = immediate {
        val matches = openDeletionFixture()
        state.back()
        state.openHistoryMatch(matches.last().id, HistoryListPosition(7, 5))
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        val remaining = assertIs<HistoryLoad.Ready>(state.history).days.single().matches
        assertEquals(matches[0].id, state.historyReturnMatchId)
        assertEquals(matches.take(3).map { it.id }.toSet(), remaining.map { it.id }.toSet())
        for (match in remaining) {
            state.openHistoryMatch(match.id, HistoryListPosition())
            state.openDeletionConfirmation()
            state.deleteHistoryMatch()
        }
        assertTrue(assertIs<HistoryLoad.Ready>(state.history).days.isEmpty())
        assertNull(state.historyReturnMatchId)
    }

    @Test
    fun `returns to the next day when deleting the only match between two days`() = immediate {
        val matches = openDeletionFixture()
        val oldest = matches.last().let { it.copy(id = "oldest", playedAtMillis = it.playedAtMillis - 86_400_000L) }
        repository.historyMatches = matches + oldest
        state.back()
        state.back()
        state.openHistory()
        state.openHistoryMatch(matches.last().id, HistoryListPosition(4, 0))
        state.openDeletionConfirmation()
        state.deleteHistoryMatch()
        assertEquals(oldest.id, state.historyReturnMatchId)
        assertEquals(2, assertIs<HistoryLoad.Ready>(state.history).days.size)
    }

    private suspend fun openDeletionFixture(): List<SavedMatch> {
        loadRoster()
        val time = millis("2026-12-07T03:00:00Z")
        val original = correctionMatch().copy(id = "a", playedAtMillis = time)
        val duplicate = original.copy(id = "b")
        val newer = original.copy(id = "c", playedAtMillis = time + 60_000L)
        val older = original.copy(id = "d", playedAtMillis = time - 86_400_000L)
        val matches = listOf(original, duplicate, newer, older)
        repository.historyMatches = matches
        state.openHistory()
        state.openHistoryMatch(duplicate.id, HistoryListPosition(4, 10))
        return matches
    }

    @Test
    fun `saves penalty only edits without requiring a score confirmation`() = immediate {
        loadRoster()
        val match = correctionMatch()
        val editor = openCorrection(match)
        val east = match.seats.first().player.id

        editor.changePenalty(east, "20.0")
        assertTrue(editor.canSave)
        state.saveCorrection()

        assertEquals(200, repository.corrections.single().seats.first().penaltyInTenths)
        assertEquals(200, assertNotNull(state.selectedHistoryMatch).seatResults.first().saved.penaltyInTenths)
    }

    @Test
    fun `keeps a saved penalty when correcting only scores`() = immediate {
        loadRoster()
        val match = correctionMatch(eastPenaltyInTenths = 200)
        val editor = openCorrection(match)

        correctScores(editor)
        state.saveCorrection()

        val penalized = repository.corrections.single().seats.single { it.penaltyInTenths != null }
        assertEquals("A", penalized.playerId)
        assertEquals(45000, penalized.score)
        assertEquals(200, penalized.penaltyInTenths)
    }

    @Test
    fun `keeps a saved penalty with its player when swapping seats`() = immediate {
        loadRoster()
        val match = correctionMatch(eastPenaltyInTenths = 200)
        val editor = openCorrection(match)

        editor.select(0, "B")
        editor.confirm()
        state.saveCorrection()

        val penalized = repository.corrections.single().seats.single { it.penaltyInTenths != null }
        assertEquals("A", penalized.playerId)
        assertEquals(Seat.SOUTH, penalized.seat)
        assertEquals(200, penalized.penaltyInTenths)
    }

    @Test
    fun `asks how to handle newly entered penalties when replacing players`() = immediate {
        loadRoster()
        repository.roster.add(Player("E", "E"))
        val match = correctionMatch()
        val editor = openCorrection(match)
        val east = match.seats.first().player.id
        editor.changePenalty(east, "20")
        editor.select(0, "E")
        editor.confirm()
        state.saveCorrection()

        assertTrue(editor.showPenaltyConfirmation)
        assertEquals(listOf("E"), editor.penaltyTargets.map { it.id })
        assertTrue(repository.corrections.isEmpty())
        editor.choosePenalty(east, null)
        assertNull(editor.request().seats.first().penaltyInTenths)
        editor.dismissPenalties()
        assertEquals("20", editor.penalties.text(east))
        state.saveCorrection()
        editor.choosePenalty(east, "E")
        assertTrue(editor.confirmPenalties())
        state.saveCorrection()

        val saved = repository.corrections.single().seats.first()
        assertEquals("E", saved.playerId)
        assertEquals(200, saved.penaltyInTenths)
    }

    @Test
    fun `confirms the penalty of a player added and replaced in the same correction`() = immediate {
        loadRoster()
        repository.roster.addAll(listOf(Player("E", "E"), Player("F", "F")))
        val editor = openCorrection(correctionMatch())
        editor.select(0, "E")
        editor.changePenalty("E", "20")
        editor.select(0, "F")
        editor.confirm()
        state.saveCorrection()

        assertTrue(editor.showPenaltyConfirmation)
        assertEquals(listOf(DepartingPenalty(Player("E", "E"), 200, true)), editor.departingPenalties)
        assertEquals(listOf("F"), editor.penaltyTargets.map { it.id })
        assertTrue(repository.corrections.isEmpty())
        editor.choosePenalty("E", null)
        assertNull(editor.request().seats.first().penaltyInTenths)
        editor.choosePenalty("E", "F")
        assertTrue(editor.confirmPenalties())
        state.saveCorrection()

        val saved = repository.corrections.single().seats.first()
        assertEquals("F", saved.playerId)
        assertEquals(200, saved.penaltyInTenths)
    }

    @Test
    fun `blocks saving when an added player leaves with an invalid penalty and the original lineup is restored`() = immediate {
        loadRoster()
        repository.roster.add(Player("E", "E"))
        val match = correctionMatch()
        val editor = openCorrection(match)
        editor.select(0, "E")
        editor.changePenalty("E", "1.23")
        editor.select(0, match.seats.first().player.id)

        assertTrue(editor.hasChanges)
        assertTrue(editor.canSave)
        state.saveCorrection()
        assertTrue(assertNotNull(editor.departingPenaltyError).startsWith("E "))
        assertTrue(repository.corrections.isEmpty())
    }

    @Test
    fun `cancels a temporary penalty without saving an unchanged correction`() = immediate {
        loadRoster()
        repository.roster.add(Player("E", "E"))
        val match = correctionMatch()
        val editor = openCorrection(match)
        editor.select(0, "E")
        editor.changePenalty("E", "20")
        editor.select(0, match.seats.first().player.id)
        state.saveCorrection()

        assertTrue(editor.showPenaltyConfirmation)
        editor.choosePenalty("E", null)
        assertTrue(editor.confirmPenalties())
        state.saveCorrection()

        assertTrue(repository.corrections.isEmpty())
        assertFalse(state.correctionSaved)
        assertEquals(editor, state.correction)
        assertEquals("", editor.penalties.text("E"))
        assertFalse(editor.hasChanges)
        assertFalse(editor.canSave)
    }

    @Test
    fun `saves a date change when also cancelling a temporary penalty`() = immediate {
        loadRoster()
        repository.roster.add(Player("E", "E"))
        val match = correctionMatch()
        val editor = openCorrection(match)
        editor.select(0, "E")
        editor.changePenalty("E", "20")
        editor.select(0, match.seats.first().player.id)
        val newDate = match.playedAtMillis - 60_000L
        editor.changeDate(newDate)
        state.saveCorrection()

        assertTrue(editor.showPenaltyConfirmation)
        editor.choosePenalty("E", null)
        assertTrue(editor.confirmPenalties())
        state.saveCorrection()

        val request = repository.corrections.single()
        assertEquals(newDate, request.playedAtMillis)
        assertEquals(match.toMatchRecord().seats, request.seats)
        assertTrue(state.correctionSaved)
    }

    @Test
    fun `validates the current penalty when saving a confirmed match`() = immediate {
        prepareMatch()
        val east = checkNotNull(state.seats.first())
        for (invalid in listOf("0", "-20", "1.23", "214748364.8")) {
            state.penalties.change(east, invalid)
            state.save()
            assertEquals(setOf(east), state.penalties.invalidPlayers)
            assertTrue(repository.saves.isEmpty())
            assertTrue(state.canSave)
        }
        state.penalties.change(east, "214748364.7")
        state.save()
        assertEquals(Int.MAX_VALUE, repository.saves.single().seats.first().penaltyInTenths)
    }

    private suspend fun openCorrection(match: SavedMatch): MatchCorrectionState {
        repository.historyMatches = listOf(match)
        if (state.screen == Screen.STANDINGS) state.openHistory()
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

    private fun correctionMatch(eastPenaltyInTenths: Int? = null): SavedMatch {
        val match = historyMatch("saved")
        val scores = listOf(35000, 40000, 15000, 10000)
        return match.copy(seats = match.seats.mapIndexed { index, seat ->
            seat.copy(
                score = scores[index],
                penaltyInTenths = if (seat.seat == Seat.EAST) eastPenaltyInTenths else seat.penaltyInTenths,
            )
        })
    }

    private fun historyMatch(id: String): SavedMatch {
        val scores = listOf(20100, 50000, -1100, 31000)
        return SavedMatch(id, now, repository.rule, Seat.entries.mapIndexed { index, seat ->
            SavedMatchSeat(seat, repository.roster[index], scores[index])
        })
    }

    private suspend fun loadRoster() {
        repository.roster.addAll(listOf("A", "B", "C", "D").map { Player(it, it) })
        state.loadLeagues()
        state.openLeague(INITIAL_LEAGUE_ID)
    }

    private suspend fun prepareMatch() {
        loadRoster()
        state.showScores()
        fillAndConfirmMatch()
    }

    private suspend fun fillAndConfirmMatch() {
        listOf("20100", "50000", "-1100", "31000").forEachIndexed { i, score ->
            state.select(i, repository.roster[i].id)
            state.fields[i].setTextAndPlaceCursorAtEnd(score)
        }
        state.confirm()
    }

    @Test
    fun `records a match with the league default while rule candidates are loading`() = immediate {
        loadRoster()
        repository.pauseRules = true
        val opening = start { state.showScores() }
        assertEquals(Screen.SCORES, state.screen)
        assertEquals(repository.mLeague, state.appliedRule)
        assertEquals(MatchRuleOptions.Loading, state.scoreRuleOptions)

        fillAndConfirmMatch()
        state.save()
        assertEquals(repository.mLeague.id, repository.saves.single().ruleId)
        assertEquals(Screen.STANDINGS, state.screen)

        val nextOpening = start { state.showScores() }
        repository.ruleReads[0].resume(listOf(repository.saikouisen))
        opening.check()
        assertEquals(MatchRuleOptions.Loading, state.scoreRuleOptions)
        assertEquals(repository.mLeague, state.appliedRule)
        repository.ruleReads[1].resume(listOf(repository.mLeague, repository.saikouisen))
        nextOpening.check()
        assertIs<MatchRuleOptions.Ready>(state.scoreRuleOptions)
    }

    @Test
    fun `restores confirmed scores with their recorded version when rule candidates fail`() = immediate {
        prepareMatch()
        val draft = state.taskDraft()
        val confirmation = state.visibleConfirmation
        repository.rule = repository.saikouisen
        repository.failRules = true

        val restored = ChronicleState(repository, { "restored-match" }, { now }, draft)
        restored.loadLeagues()
        assertEquals(Screen.SCORES, restored.screen)
        assertEquals(MatchRuleOptions.Failed, restored.scoreRuleOptions)
        assertEquals(repository.mLeague, restored.appliedRule)
        assertEquals(draft.seats, restored.seats)
        assertEquals(confirmation, restored.visibleConfirmation)
        assertTrue(restored.canSave)

        restored.save()
        assertEquals(Screen.STANDINGS, restored.screen)
        assertEquals(repository.mLeague.id, repository.saves.single().ruleId)
    }

    @Test
    fun `restores and reconciles the original save while rule candidates are loading`() = immediate {
        prepareMatch()
        repository.pause = true
        val interrupted = start { state.save() }
        val original = repository.saves.single()
        val draft = state.taskDraft()
        assertEquals(SaveState.WORKING, draft.saveState)
        repository.pending!!.resume(SaveResult.UNKNOWN)
        interrupted.check()

        repository.rule = repository.saikouisen
        repository.pauseRules = true
        repository.lookup = SaveResult.SAVED
        val restored = ChronicleState(repository, { error("unexpected ID") }, { error("unexpected time") }, draft)
        val restoring = start { restored.loadLeagues() }
        assertEquals(Screen.SCORES, restored.screen)
        assertEquals(MatchRuleOptions.Loading, restored.scoreRuleOptions)
        assertEquals(repository.mLeague, restored.appliedRule)
        assertEquals(SaveState.UNKNOWN, restored.saveState)

        restored.reconcile()
        assertEquals(Screen.STANDINGS, restored.screen)
        assertEquals(listOf(original), repository.lookups)
        assertEquals(listOf(original), repository.saves)
        repository.ruleReads.single().resumeWithException(IllegalStateException("rule read failed"))
        restoring.check()
        assertEquals(Screen.STANDINGS, restored.screen)
    }

    @Test
    fun `loads and retries missing default rule candidates after saving a restored match`() = immediate {
        prepareMatch()
        val draft = state.taskDraft()
        repository.pauseRules = true
        val restored = ChronicleState(repository, { "restored-match" }, { now }, draft)
        val restoring = start { restored.loadLeagues() }
        assertEquals(Screen.SCORES, restored.screen)
        restored.save()
        assertEquals(Screen.STANDINGS, restored.screen)

        val opening = start { restored.openLeagueRule() }
        assertEquals(Screen.LEAGUE_RULE, restored.screen)
        assertEquals(repository.mLeague, restored.leagueRuleSelection)
        assertEquals(MatchRuleOptions.Loading, restored.leagueRuleOptions)
        restored.saveLeagueRule()
        assertTrue(repository.leagueRuleUpdates.isEmpty())

        repository.ruleReads[0].resume(listOf(repository.mLeague))
        restoring.check()
        assertEquals(MatchRuleOptions.Loading, restored.leagueRuleOptions)
        repository.ruleReads[1].resumeWithException(IllegalStateException("rule read failed"))
        opening.check()
        assertEquals(MatchRuleOptions.Failed, restored.leagueRuleOptions)
        assertFalse(restored.canSaveLeagueRule)

        repository.pauseRules = false
        restored.retryLeagueRuleOptions()
        assertIs<MatchRuleOptions.Ready>(restored.leagueRuleOptions)
        restored.selectLeagueRule(repository.saikouisen)
        restored.saveLeagueRule()
        assertEquals(listOf(INITIAL_LEAGUE_ID to repository.saikouisen.id), repository.leagueRuleUpdates)
        assertEquals(Screen.STANDINGS, restored.screen)
        assertEquals(repository.saikouisen, restored.defaultRule)
    }

    @Test
    fun `retries loading rule candidates without changing confirmed match input`() = immediate {
        loadRoster()
        repository.failRules = true
        state.showScores()
        assertEquals(Screen.SCORES, state.screen)
        assertFalse(state.scoreOpenFailed)
        assertEquals(MatchRuleOptions.Failed, state.scoreRuleOptions)

        fillAndConfirmMatch()
        val seats = state.seats
        val scores = state.fields.map { it.text.toString() }
        val confirmed = state.visibleConfirmation
        state.selectAppliedRule(repository.saikouisen)
        assertEquals(repository.mLeague, state.appliedRule)
        repository.failRules = false
        state.retryScoreRules()
        assertIs<MatchRuleOptions.Ready>(state.scoreRuleOptions)
        assertEquals(seats, state.seats)
        assertEquals(scores, state.fields.map { it.text.toString() })
        assertEquals(confirmed, state.visibleConfirmation)
        assertTrue(state.canSave)

        state.selectAppliedRule(repository.saikouisen)
        assertEquals(repository.saikouisen, state.appliedRule)
        assertFalse(state.canSave)
    }

    @Test
    fun `keeps the league default captured at opening and applies a rule override only to that match and its retries`() = immediate {
        loadRoster()
        state.showScores()
        assertEquals(INITIAL_RULE_ID, state.appliedRule?.id)
        repository.rule = repository.saikouisen
        fillAndConfirmMatch()
        assertTrue(state.canSave)
        assertEquals("+70.0 pt", state.visibleConfirmation.rows[1].points)

        state.selectAppliedRule(repository.saikouisen)
        assertFalse(state.canSave)
        assertTrue(state.visibleConfirmation.rows.isEmpty())
        listOf("45000", "34000", "27000", "13000").forEachIndexed { index, score ->
            state.fields[index].setTextAndPlaceCursorAtEnd(score)
        }
        state.changeDeposit("")
        state.confirm()
        assertNotNull(state.visibleConfirmation.depositError)
        state.select(0, "B")
        state.fields[3].setTextAndPlaceCursorAtEnd("14000")
        assertNotNull(state.visibleConfirmation.depositError)
        state.fields[3].setTextAndPlaceCursorAtEnd("13000")
        state.changeDeposit("1")
        assertNull(state.visibleConfirmation.depositError)
        state.confirm()
        assertTrue(state.canSave)
        state.changeDeposit("2")
        state.changeDeposit("1")
        assertFalse(state.canSave)
        state.confirm()

        repository.rule = repository.mLeague
        repository.saveResult = SaveResult.UNKNOWN
        state.save()
        repository.lookup = SaveResult.MISSING
        state.reconcile()
        repository.saveResult = SaveResult.SAVED
        state.save()
        val saved = repository.saves.first()
        assertEquals(SAIKOUISEN_RULE_ID, saved.ruleId)
        assertEquals(listOf(saved, saved), repository.saves)
        assertEquals(listOf(saved), repository.lookups)

        state.showScores()
        assertEquals(INITIAL_RULE_ID, state.appliedRule?.id)
        assertEquals("0", state.depositText)
    }

    @Test
    fun `asks before discarding a change to only the rule or only the deposits`() = immediate {
        loadRoster()
        state.showScores()
        state.selectAppliedRule(repository.saikouisen)
        state.back()
        assertTrue(state.showScoreDiscard)
        state.keepScore()
        state.changeDeposit("2")
        state.selectAppliedRule(repository.mLeague)
        state.back()
        assertTrue(state.showScoreDiscard)
        state.keepScore()
        state.selectAppliedRule(repository.saikouisen)
        assertEquals("2", state.depositText)
        state.back()
        state.discardScore()
        state.showScores()
        assertEquals(INITIAL_RULE_ID, state.appliedRule?.id)
        assertEquals("0", state.depositText)
    }

    @Test
    fun `keeps draft input across rule changes and counts deposits only when the selected rule uses them`() = immediate {
        now = millis("2026-12-07T00:00:00Z")
        prepareMatch()
        applyDate(LocalDate(2026, 12, 6), "21", "43")
        val date = assertNotNull(state.specifiedPlayedAtMillis)
        val seats = state.seats
        val scores = state.fields.map { it.text.toString() }
        val mLeagueResults = state.visibleConfirmation

        state.selectAppliedRule(repository.mLeague)
        assertEquals(mLeagueResults, state.visibleConfirmation)
        assertTrue(state.canSave)
        state.selectAppliedRule(repository.saikouisen)
        state.save()
        assertTrue(repository.saves.isEmpty())
        assertTrue(state.visibleConfirmation.rows.isEmpty())
        assertEquals(seats, state.seats)
        assertEquals(scores, state.fields.map { it.text.toString() })
        assertEquals(date, state.specifiedPlayedAtMillis)
        state.selectAppliedRule(repository.mLeague)
        state.save()
        assertTrue(repository.saves.isEmpty())
        assertFalse(state.canSave)
        state.confirm()
        assertEquals(mLeagueResults, state.visibleConfirmation)

        state.selectAppliedRule(repository.saikouisen)
        listOf("45000", "34000", "27000", "13000").forEachIndexed { index, score ->
            state.fields[index].setTextAndPlaceCursorAtEnd(score)
        }
        state.changeDeposit("1")
        state.confirm()
        assertTrue(state.canSave)
        state.selectAppliedRule(repository.mLeague)
        scores.forEachIndexed { index, score -> state.fields[index].setTextAndPlaceCursorAtEnd(score) }
        state.confirm()
        assertEquals(mLeagueResults, state.visibleConfirmation)
        assertTrue(state.canSave)
        state.selectAppliedRule(repository.saikouisen)
        assertEquals("1", state.depositText)
        assertFalse(state.canSave)
    }

    @Test
    fun `saves date changes directly and requires balanced scores and confirmation when deposits also change`() = immediate {
        loadRoster()
        val scores = listOf(45_000, 34_000, 27_000, 13_000)
        val match = historyMatch("saikouisen")
        repository.historyMatches = listOf(match.copy(
            rule = repository.saikouisen,
            seats = match.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) },
        ))
        state.openHistory()
        state.openHistoryMatch(match.id, HistoryListPosition())
        state.openCorrection()
        val before = assertNotNull(state.selectedHistoryMatch)
        val dateOnly = assertNotNull(state.correction)
        assertEquals("1", dateOnly.depositText)
        val correctedDate = match.playedAtMillis - 60_000L
        dateOnly.changeDate(correctedDate)
        assertTrue(dateOnly.canSave)
        state.saveCorrection()
        val after = assertNotNull(state.selectedHistoryMatch)
        assertEquals(before.saved.copy(playedAtMillis = correctedDate), after.saved)
        assertEquals(1, after.saved.remainingDeposits)
        assertEquals(before.rows, after.rows)
        val dateRequest = repository.corrections.single()
        assertEquals(dateRequest.original.seats, dateRequest.seats)
        assertEquals(correctedDate, dateRequest.playedAtMillis)

        state.openCorrection()
        val editor = assertNotNull(state.correction)
        editor.changeDate(correctedDate - 60_000L)
        editor.changeDeposit("2")
        assertFalse(editor.canSave)
        editor.confirm()
        assertFalse(editor.canSave)
        editor.fields[3].setTextAndPlaceCursorAtEnd("12000")
        editor.confirm()
        assertTrue(editor.canSave)
        state.saveCorrection()
        val saved = assertNotNull(state.selectedHistoryMatch).saved
        assertEquals(SAIKOUISEN_RULE_ID, saved.rule.id)
        assertEquals(2, saved.remainingDeposits)
    }

    private class FakeChronicle : ChronicleRepository {
        val roster = mutableListOf<Player>()
        val saves = mutableListOf<MatchRecord>()
        val lookups = mutableListOf<MatchRecord>()
        val leagueRuleUpdates = mutableListOf<Pair<String, String>>()
        val corrections = mutableListOf<MatchCorrection>()
        val correctionLookups = mutableListOf<MatchCorrection>()
        val deletions = mutableListOf<MatchRecord>()
        val deletionLookups = mutableListOf<MatchRecord>()
        var deletionResult = DeletionResult.DELETED
        var deletionLookupResult = DeletionResult.UNKNOWN
        var pauseDeletion = false
        var pauseDeletionLookup = false
        var deletionRequest: Continuation<DeletionResult>? = null
        var deletionLookupRequest: Continuation<DeletionResult>? = null
        var failHistory = false
        var failRules = false
        var pauseRules = false
        val ruleReads = mutableListOf<Continuation<List<MatchRule>>>()
        var correctionResult = CorrectionResult.SAVED
        var correctionLookupResult = CorrectionResult.UNKNOWN
        var pauseCorrection = false
        var pauseCorrectionLookup = false
        var correctionRequest: Continuation<CorrectionResult>? = null
        var correctionLookupRequest: Continuation<CorrectionResult>? = null
        var historyMatches = emptyList<SavedMatch>()
        val mLeague = MatchRule(INITIAL_RULE_ID, tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "Mリーグ")
        val saikouisen = MatchRule(SAIKOUISEN_RULE_ID, tableDepositCalculation, PlacementPoints(30, 10, -10, -30), "最高位戦")
        var rule = mLeague
        var saveResult = SaveResult.SAVED
        var lookup = SaveResult.UNKNOWN
        var pause = false
        var pending: Continuation<SaveResult>? = null
        val resultsRequests = mutableListOf<Continuation<LeagueStandingsSource>>()
        var pauseResults = false
        var pauseLookup = false
        var lookupRequest: Continuation<SaveResult>? = null
        override suspend fun players() = roster.toList()
        override suspend fun leagues() = listOf(
            LeagueSummary(INITIAL_LEAGUE_ID, "Initial", roster.size, 0),
            LeagueSummary("other", "Other", 4, 0),
        )
        override suspend fun leaguePlayers(leagueId: String) =
            if (leagueId == "other") roster.take(4) else roster.toList()
        override suspend fun writeLeague(id: String, name: String, create: Boolean, ruleId: String) = error("unexpected league write")
        override suspend fun rules(): List<MatchRule> {
            check(!failRules) { "rule read failed" }
            if (pauseRules) return suspendCoroutine { ruleReads += it }
            return ruleVersions()
        }
        override suspend fun ruleVersion(id: String) = ruleVersions().find { it.id == id }
        private suspend fun ruleVersions() = listOf(mLeague, saikouisen, currentRule("other"))
        override suspend fun leaguesUsingRule(ruleId: String) = error("unexpected rule usage lookup")
        override suspend fun writeRule(id: String, versionId: String, original: MatchRule?, input: RuleInput) = error("unexpected rule write")
        override suspend fun updateLeagueRule(leagueId: String, ruleId: String): Boolean {
            check(leagueId == INITIAL_LEAGUE_ID)
            rule = checkNotNull(ruleVersion(ruleId))
            leagueRuleUpdates += leagueId to ruleId
            return true
        }
        override suspend fun addMembers(leagueId: String, playerIds: Set<String>) = error("unexpected membership write")
        override suspend fun currentRule(leagueId: String) = when {
            leagueId == "other" -> rule.copy(id = "other-rule", points = PlacementPoints(60, 0, -10, -30))
            else -> rule
        }
        override suspend fun history(leagueId: String) = historyMatches.filter { it.leagueId == leagueId }
        override suspend fun standingsSource(leagueId: String): LeagueStandingsSource {
            check(!failHistory) { "read failed" }
            return if (pauseResults) suspendCoroutine { resultsRequests += it }
            else LeagueStandingsSource(leaguePlayers(leagueId), history(leagueId))
        }
        override suspend fun writePlayer(id: String?, name: String, leagueId: String): NameResult {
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
        override suspend fun deleteMatch(record: MatchRecord): DeletionResult {
            deletions += record
            val result = if (pauseDeletion) suspendCoroutine { deletionRequest = it } else deletionResult
            if (result == DeletionResult.DELETED) historyMatches = historyMatches.filterNot { it.id == record.id }
            return result
        }
        override suspend fun reconcileDeletion(record: MatchRecord): DeletionResult {
            deletionLookups += record
            val result = if (pauseDeletionLookup) suspendCoroutine { deletionLookupRequest = it } else deletionLookupResult
            if (result == DeletionResult.DELETED) historyMatches = historyMatches.filterNot { it.id == record.id }
            return result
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
