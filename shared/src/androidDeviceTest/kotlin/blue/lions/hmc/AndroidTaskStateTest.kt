// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import android.os.Bundle
import android.os.Parcel
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class AndroidTaskStateTest {
    @Test
    fun restoresPenaltyTextByPlayerEvenWhenItIsIncomplete() = runBlocking {
        val repository = TaskRepository()
        val original = repository.newState()
        original.fillAndConfirm()
        original.penalties.toggle()
        original.penalties.change("A", "20.0")
        original.penalties.change("B", "10.")

        val restored = repository.restore(original)
        assertEquals(mapOf("A" to "20.0", "B" to "10."), restored.penalties.texts)
        assertTrue(restored.penalties.expanded)
        assertTrue(restored.canSave)
        restored.save()
        assertEquals(setOf("B"), restored.penalties.invalidPlayers)
        assertTrue(repository.saves.isEmpty())
    }

    @Test
    fun restoresRuleOnlyEditsAndDepositInputAcrossParcelRoundTrips() = runBlocking {
        val repository = TaskRepository()
        val original = repository.newState()
        original.loadLeagues()
        original.openLeague("other")
        original.showScores()
        original.selectAppliedRule(repository.saikouisen)

        val restored = repository.restore(original)
        assertEquals(Screen.SCORES, restored.screen)
        assertEquals(repository.saikouisen, restored.appliedRule)
        restored.back()
        assertTrue(restored.showScoreDiscard)
        restored.keepScore()
        restored.changeDeposit("")
        restored.confirm()
        val restoredEmpty = repository.restore(restored)
        assertEquals("", restoredEmpty.depositText)
        assertNotNull(restoredEmpty.visibleConfirmation.depositError)
        restoredEmpty.changeDeposit("1")
        listOf("45000", "34000", "27000", "13000").forEachIndexed { i, score ->
            restoredEmpty.select(i, restoredEmpty.players[i].id)
            restoredEmpty.fields[i].setTextAndPlaceCursorAtEnd(score)
        }
        restoredEmpty.confirm()
        val confirmed = repository.restore(restoredEmpty)
        assertEquals("1", confirmed.depositText)
        assertEquals(restoredEmpty.visibleConfirmation, confirmed.visibleConfirmation)
        assertTrue(confirmed.canSave)
        confirmed.changeDeposit("2")
        confirmed.changeDeposit("1")
        val invalidated = repository.restore(confirmed)
        assertEquals("1", invalidated.depositText)
        assertFalse(invalidated.canSave)
        assertTrue(invalidated.visibleConfirmation.rows.isEmpty())
    }

    @Test
    fun restoresTheDateSaveErrorAndDefaultsToNoErrorForAnOldBundle() = runBlocking {
        val repository = TaskRepository()
        var now = 42L
        val original = ChronicleState(
            repository, { error("should not allocate a record ID") }, { now }, historyTimeZone = { TimeZone.UTC },
        )
        original.fillAndConfirm()
        original.specifyEpoch()
        now = -1L
        original.save()
        assertTrue(original.dateSaveError)
        assertTrue(repository.saves.isEmpty())

        val restored = repository.restore(original)
        assertTrue(restored.dateSaveError)
        assertEquals(original.specifiedPlayedAtMillis, restored.specifiedPlayedAtMillis)
        assertEquals(original.visibleConfirmation, restored.visibleConfirmation)

        val oldDraft = original.parcelledDraft { it.remove("dateSaveError") }
        val old = ChronicleState(repository, { error("should not save") }, { now }, oldDraft)
        old.loadLeagues()
        assertFalse(old.dateSaveError)
    }

    @Test
    fun restoresTheSelectedDateBeforeSaving() = runBlocking {
        val repository = TaskRepository()
        val original = ChronicleState(repository, { error("not saving yet") }, { 42L }, historyTimeZone = { TimeZone.UTC })
        original.fillAndConfirm()
        original.specifyEpoch()
        val restored = ChronicleState(repository, { "after-restore" }, { 71L }, original.parcelledDraft())
        restored.loadLeagues()
        assertEquals(0L, restored.specifiedPlayedAtMillis)
        restored.save()
        val request = repository.saves.single()
        assertEquals(0L, request.playedAtMillis)
        assertEquals(71L, request.savedAtMillis)
    }

    @Test
    fun restoresConfirmationAndCursorOnlyWhenATaskDraftExists() = runBlocking {
        val repository = TaskRepository()
        val original = repository.newState()
        original.fillAndConfirm()
        original.fields.first().edit { selection = TextRange(2) }
        val restored = repository.restore(original)
        assertEquals(original.seats, restored.seats)
        assertEquals("20100", restored.fields.first().text.toString())
        assertEquals(TextRange(2), restored.fields.first().selection)
        assertEquals(original.visibleConfirmation, restored.visibleConfirmation)
        assertTrue(restored.canSave)
        assertEquals("other", restored.activeLeague?.id)

        // A seat edit followed by a move back still requires reconfirmation.
        original.select(0, "B")
        original.select(0, "A")
        val edited = repository.restore(original)
        assertEquals(original.seats, edited.seats)
        assertTrue(edited.visibleConfirmation.rows.isEmpty())
        assertFalse(edited.canSave)

        val fresh = repository.newState()
        fresh.loadLeagues()
        assertEquals(Screen.LEAGUES, fresh.screen)
        assertEquals(Screen.LEAGUES, repository.restore(fresh).screen)
        assertTrue(fresh.seats.all { it == null })
        assertTrue(fresh.fields.all { it.text.isEmpty() })
        assertFalse(fresh.canSave)
    }

    @Test
    fun restoresLegacyInputToTheInitialLeague() = runBlocking {
        val repository = TaskRepository()
        val original = repository.newState()
        original.loadLeagues()
        original.openLeague(INITIAL_LEAGUE_ID)
        original.showScores()
        original.select(0, "A")
        original.fields.first().setTextAndPlaceCursorAtEnd("20100")

        val legacy = original.saveAndroidTaskState().apply {
            remove("leagueId")
            remove("showingScores")
            remove("initialRuleId")
            remove("appliedRuleId")
            remove("depositText")
        }
        val restored = ChronicleState(repository, { error("unexpected ID") }, { error("unexpected time") }, legacy.toChronicleTaskDraft())
        restored.loadLeagues()
        assertEquals(Screen.SCORES, restored.screen)
        assertEquals(INITIAL_LEAGUE_ID, restored.activeLeague?.id)
        assertEquals("A", restored.seats.first())
        assertEquals("20100", restored.fields.first().text.toString())
    }

    @Test
    fun retriesTheOriginalSaveAfterTaskRestoreOnlyWhenReconciliationFindsNoRecord() = runBlocking {
        val repository = TaskRepository()
        val original = repository.newState()
        original.fillAndConfirm()
        repository.saveGate = CompletableDeferred()
        val saving = launch(start = CoroutineStart.UNDISPATCHED) { original.save() }
        assertEquals(SaveState.WORKING, original.saveState)
        val restored = repository.restore(original)
        saving.cancelAndJoin()
        assertEquals(SaveState.UNKNOWN, restored.saveState)
        assertFalse(restored.canEdit)
        assertEquals(original.visibleConfirmation, restored.visibleConfirmation)
        restored.save()
        val firstRequest = repository.saves.single()

        repository.reconcileResult = SaveResult.MISSING
        restored.reconcile()
        assertEquals(listOf(firstRequest), repository.lookups)
        assertEquals(SaveState.FAILED, restored.saveState)

        repository.saveGate = null
        restored.save()
        assertEquals(listOf(firstRequest, firstRequest), repository.saves)
        assertEquals(SaveState.SAVED, restored.saveState)
    }

    @Test
    fun interruptedLookupOfCommittedSaveDoesNotWriteAgainAfterRestore() = runBlocking {
        val repository = TaskRepository()
        val original = repository.newState()
        original.fillAndConfirm()
        repository.saveResult = SaveResult.UNKNOWN
        original.save()
        repository.reconcileGate = CompletableDeferred()
        val checking = launch(start = CoroutineStart.UNDISPATCHED) { original.reconcile() }
        assertEquals(SaveState.CHECKING, original.saveState)
        val restored = repository.restore(original)
        checking.cancelAndJoin()
        assertEquals(SaveState.UNKNOWN, restored.saveState)
        repository.reconcileGate = null
        repository.reconcileResult = SaveResult.SAVED
        restored.reconcile()
        val firstRequest = repository.saves.single()
        assertEquals(listOf(firstRequest, firstRequest), repository.lookups)
        assertEquals(SaveState.SAVED, restored.saveState)
        assertTrue(restored.fields.all { it.text.isEmpty() })
    }

    @Test
    fun interruptedSaveOrLookupChecksTheRoomRecordBeforeWritingAgain() = runBlocking {
        for (interrupted in listOf(SaveState.WORKING, SaveState.CHECKING)) {
            for (committed in listOf(false, true)) checkInterruptedTask(interrupted, committed)
        }
    }

    @Test
    fun aLegacyPendingRequestKeepsItsRuleAndSavedAtAfterMigration() = runBlocking {
        checkInterruptedTask(SaveState.WORKING, committed = true, legacyVersion = 1)
        checkInterruptedTask(SaveState.WORKING, committed = false, legacyVersion = 1)
    }

    @Test
    fun aVersionFourTaskKeepsItsRuleAndPlayedAtAfterMigration() = runBlocking {
        checkInterruptedTask(SaveState.WORKING, committed = true, legacyVersion = 4)
        checkInterruptedTask(SaveState.WORKING, committed = false, legacyVersion = 4)
    }

    @Test
    fun aVersionSevenTaskRetainsTheSelectedRuleAndDeposits() = runBlocking {
        checkInterruptedTask(SaveState.WORKING, committed = true, ruleOverrideId = M_LEAGUE_V2_ID)
        checkInterruptedTask(SaveState.WORKING, committed = false, ruleOverrideId = M_LEAGUE_V2_ID)
    }

    private suspend fun checkInterruptedTask(
        interrupted: SaveState,
        committed: Boolean,
        legacyVersion: Int? = null,
        ruleOverrideId: String? = if (legacyVersion == null) SAIKOUISEN_RULE_ID else null,
    ) = coroutineScope {
        val legacy = legacyVersion != null
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "restore-" + Uuid.random())
        check(directory.mkdir())
        val path = File(directory, CHRONICLE_FILENAME).absolutePath
        try {
            val (draft, request, initialHistory) = withDatabase(openAndroidChronicle(path, context)) { database ->
                val repository = RoomChronicleRepository(database)
                listOf("A", "B", "C", "D").forEach { assertEquals(NameResult.SAVED, repository.writePlayer(null, it)) }
                val roster = repository.players()
                assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true))
                assertTrue(repository.addMembers("other", roster.map { it.id }.toSet()))
                if (legacy) {
                    val input = RuleInput("旧ルール", tableSettledCalculation, PlacementPoints(60, 10, -10, -40), "")
                    assertEquals(RuleWriteResult.SAVED, repository.writeRule("legacy-other", "legacy-other", null, input))
                    assertTrue(repository.updateLeagueRule("other", "legacy-other"))
                }
                val scores = listOf(35000, 40000, 15000, 10000)
                val initial = MatchRecord(
                    "initial-match", 12L, INITIAL_LEAGUE_ID, INITIAL_RULE_ID,
                    Seat.entries.mapIndexed { index, seat -> SeatScore(seat, roster[index].id, scores[index]) },
                )
                assertEquals(SaveResult.SAVED, repository.save(initial))
                val entered = CompletableDeferred<MatchRecord>()
                val gate = CompletableDeferred<Unit>()
                val interruptedRepository = object : ChronicleRepository by repository {
                    override suspend fun save(record: MatchRecord): SaveResult {
                        if (committed) assertEquals(SaveResult.SAVED, repository.save(record))
                        if (interrupted == SaveState.WORKING) {
                            entered.complete(record)
                            gate.await()
                        }
                        return SaveResult.UNKNOWN
                    }

                    override suspend fun reconcile(record: MatchRecord): SaveResult {
                        entered.complete(record)
                        gate.await()
                        return repository.reconcile(record)
                    }
                }
                val original = ChronicleState(
                    interruptedRepository, { "restored-match" }, { 42L }, historyTimeZone = { TimeZone.UTC },
                )
                original.fillAndConfirm(ruleOverrideId)
                if (!legacy) original.penalties.change(checkNotNull(original.seats.first()), "10.5")
                if (legacyVersion != 1) original.specifyEpoch()
                val operation = launch {
                    original.save()
                    if (interrupted == SaveState.CHECKING) original.reconcile()
                }
                val originalRequest = withTimeout(5_000) { entered.await() }
                assertEquals(interrupted, original.saveState)
                val snapshot = original.parcelledDraft { bundle ->
                    if (legacy) {
                        bundle.remove("penaltyTexts")
                        bundle.remove("penaltiesExpanded")
                    }
                    if (legacyVersion == 1) {
                        bundle.remove("initialRuleId")
                        bundle.remove("appliedRuleId")
                        bundle.remove("depositText")
                        bundle.getBundle("pending")?.remove("playedAtMillis")
                    }
                }
                operation.cancelAndJoin()
                Triple(snapshot, originalRequest, repository.history(INITIAL_LEAGUE_ID))
            }
            if (legacyVersion != null) recreateLegacyDatabase(path, legacyVersion)
            withDatabase(openAndroidChronicle(path, context)) { database ->
                val repository = RoomChronicleRepository(database)
                if (legacy) assertTrue(repository.updateLeagueRule("other", SAIKOUISEN_RULE_ID))
                assertTrue(repository.currentRule("other").id != request.ruleId)
                val lookups = mutableListOf<MatchRecord>()
                val saves = mutableListOf<MatchRecord>()
                val recordingRepository = object : ChronicleRepository by repository {
                    override suspend fun reconcile(record: MatchRecord): SaveResult {
                        lookups += record
                        return repository.reconcile(record)
                    }

                    override suspend fun save(record: MatchRecord): SaveResult {
                        saves += record
                        return repository.save(record)
                    }
                }
                val restored = ChronicleState(recordingRepository, { error("new ID") }, { 99L }, draft)
                restored.loadLeagues()
                assertEquals("other", restored.activeLeague?.id)
                assertEquals(request.ruleId, restored.appliedRule?.id)
                val expectedDeposits = when (ruleOverrideId) {
                    M_LEAGUE_V2_ID -> "2"
                    SAIKOUISEN_RULE_ID -> "1"
                    else -> "0"
                }
                assertEquals(expectedDeposits, restored.depositText)
                val firstPlayer = request.seats.first().playerId
                assertEquals(if (legacy) "" else "10.5", restored.penalties.text(firstPlayer))
                assertEquals(if (legacy) null else 105, request.seats.first().penaltyInTenths)
                assertEquals(request.seats.map { it.score.toString() }, restored.fields.map { it.text.toString() })
                assertEquals(SaveState.UNKNOWN, restored.saveState)
                val expectedCount = if (committed) 1 else 0
                assertEquals(expectedCount, repository.history("other").size)
                assertTrue(lookups.isEmpty())
                assertTrue(saves.isEmpty())
                restored.reconcile()
                assertEquals(listOf(request), lookups)
                assertEquals(expectedCount, repository.history("other").size)
                assertEquals(initialHistory, repository.history(INITIAL_LEAGUE_ID))
                if (committed) {
                    assertEquals(Screen.STANDINGS, restored.screen)
                } else {
                    assertEquals(SaveState.FAILED, restored.saveState)
                    restored.save()
                    assertEquals(SaveState.SAVED, restored.saveState)
                }
                assertEquals(if (committed) emptyList() else listOf(request), saves)
                assertEquals(listOf(request.id), repository.history("other").map { it.id })
                val saved = repository.history("other").single()
                val expectedPlayedAt = if (legacyVersion == 1) request.savedAtMillis else 0L
                assertEquals(request.copy(playedAtMillis = expectedPlayedAt), saved.toMatchRecord())
                assertEquals(SaveResult.SAVED, repository.reconcile(request))
                assertEquals(initialHistory, repository.history(INITIAL_LEAGUE_ID))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private suspend fun <T> withDatabase(database: ChronicleDatabase, block: suspend (ChronicleDatabase) -> T): T =
        try {
            block(database)
        } finally {
            database.close()
        }

    private suspend fun ChronicleState.fillAndConfirm(ruleOverrideId: String? = null) {
        loadLeagues()
        openLeague("other")
        showScores()
        if (ruleOverrideId != null) selectAppliedRule(rules.single { it.id == ruleOverrideId })
        val scores = when (ruleOverrideId) {
            M_LEAGUE_V2_ID -> {
                changeDeposit("2")
                listOf("10700", "29100", "29100", "29100")
            }
            SAIKOUISEN_RULE_ID -> {
                changeDeposit("1")
                listOf("45000", "34000", "27000", "13000")
            }
            else -> listOf("20100", "50000", "-1100", "31000")
        }
        scores.forEachIndexed { i, score ->
            select(i, players[i].id)
            fields[i].setTextAndPlaceCursorAtEnd(score)
        }
        confirm()
    }

    private fun ChronicleState.specifyEpoch() {
        openDateEditor()
        applyDate(LocalDate(1970, 1, 1), "00", "00")
        assertNull(dateEditor)
        assertEquals(0L, specifiedPlayedAtMillis)
    }

    private class TaskRepository : ChronicleRepository {
        val saikouisen = MatchRule(SAIKOUISEN_RULE_ID, tableDepositCalculation, PlacementPoints(30, 10, -10, -30), "最高位戦")
        val saves = mutableListOf<MatchRecord>()
        val lookups = mutableListOf<MatchRecord>()
        var saveGate: CompletableDeferred<SaveResult>? = null
        var reconcileGate: CompletableDeferred<SaveResult>? = null
        var saveResult = SaveResult.SAVED
        var reconcileResult = SaveResult.UNKNOWN

        override suspend fun players() = listOf("A", "B", "C", "D").map { Player(it, it) }
        override suspend fun leagues() = listOf(
            LeagueSummary(INITIAL_LEAGUE_ID, "Initial", 4, 0),
            LeagueSummary("other", "Other", 4, 0),
        )
        override suspend fun leaguePlayers(leagueId: String) = players()
        override suspend fun writeLeague(id: String, name: String, create: Boolean, ruleId: String) = error("unexpected league write")
        override suspend fun rules() = listOf(currentRule(INITIAL_LEAGUE_ID), saikouisen)
        override suspend fun ruleVersion(id: String) = rules().find { it.id == id }
        override suspend fun leaguesUsingRule(ruleId: String) = error("unexpected rule usage lookup")
        override suspend fun writeRule(id: String, versionId: String, original: MatchRule?, input: RuleInput) = error("unexpected rule write")
        override suspend fun updateLeagueRule(leagueId: String, ruleId: String): Boolean = error("unexpected rule change")
        override suspend fun addMembers(leagueId: String, playerIds: Set<String>) = error("unexpected membership write")
        override suspend fun writePlayer(id: String?, name: String, leagueId: String) = error("unexpected write")
        override suspend fun currentRule(leagueId: String) =
            MatchRule(INITIAL_RULE_ID, tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "Mリーグ")
        override suspend fun history(leagueId: String) = emptyList<SavedMatch>()
        override suspend fun standingsSource(leagueId: String) = LeagueStandingsSource(players(), emptyList())
        override suspend fun correct(correction: MatchCorrection) = error("unexpected correction")
        override suspend fun reconcileCorrection(correction: MatchCorrection) = error("unexpected correction lookup")
        override suspend fun deleteMatch(record: MatchRecord) = error("unexpected deletion")
        override suspend fun reconcileDeletion(record: MatchRecord) = error("unexpected deletion lookup")

        override suspend fun save(record: MatchRecord): SaveResult {
            saves.add(record)
            return saveGate?.await() ?: saveResult
        }

        override suspend fun reconcile(record: MatchRecord): SaveResult {
            lookups.add(record)
            return reconcileGate?.await() ?: reconcileResult
        }

        fun newState() = ChronicleState(this, { "original" }, { 42L })

        suspend fun restore(original: ChronicleState): ChronicleState {
            val restored = ChronicleState(this, { error("unexpected ID") }, { error("unexpected time") }, original.parcelledDraft())
            restored.loadLeagues()
            return restored
        }
    }
}

private fun ChronicleState.parcelledDraft(editBundle: (Bundle) -> Unit = {}): ChronicleTaskDraft {
    val parcel = Parcel.obtain()
    return try {
        parcel.writeBundle(saveAndroidTaskState().also(editBundle))
        parcel.setDataPosition(0)
        checkNotNull(parcel.readBundle()).toChronicleTaskDraft()
    } finally {
        parcel.recycle()
    }
}
