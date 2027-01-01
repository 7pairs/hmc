// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.TimeZone
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

private const val expectedMuLeagueId = "mu-league-v1"
private const val expectedRmuId = "rmu-a1-v1"
private const val expectedNpmId = "npm-a1-v1"
private val expectedPresetVersionIds = listOf(
    INITIAL_RULE_ID, M_LEAGUE_V2_ID, expectedNpmId, SAIKOUISEN_RULE_ID, expectedMuLeagueId, expectedRmuId, WRC_RULE_ID,
)

internal class ChroniclePersistenceChecks(private val path: String, private val open: () -> ChronicleDatabase) {
    suspend fun migratesVersionTenWithoutChangingHistoryStandingsOrCsv() {
        val (original, standings, csv) = withDatabase { _, repository ->
            val roster = registerPlayers(repository)
            val original = match("legacy-penalty", roster)
            assertEquals(SaveResult.SAVED, repository.save(original))
            val history = buildMatchHistory(repository.history(INITIAL_LEAGUE_ID), TimeZone.UTC)
            Triple(original, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)),
                buildReconciliationCsv("リーグ", history.single(), roster).bytes.decodeToString())
        }
        recreateLegacyDatabase(path, 10)
        withDatabase { db, repository ->
            assertEquals(11, db.intQuery("PRAGMA user_version"))
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(original, saved.toMatchRecord())
            assertEquals(standings, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)))
            val history = buildMatchHistory(listOf(saved), TimeZone.UTC)
            assertEquals(csv, buildReconciliationCsv("リーグ", history.single(), repository.players()).bytes.decodeToString())
            val withPenalty = original.seats.map { if (it.seat == Seat.EAST) it.copy(penaltyInTenths = 105) else it }
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(original, withPenalty)))
        }
        withDatabase { _, repository ->
            assertEquals(105, repository.history(INITIAL_LEAGUE_ID).single().seats.first { it.seat == Seat.EAST }.penaltyInTenths)
        }
    }

    suspend fun reconcilesPenaltiesAndRollsBackChangesToPlayersAndPenalties() {
        val original = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val unpenalized = match("penalty", roster)
            val original = unpenalized.copy(seats = unpenalized.seats.map {
                if (it.seat == Seat.EAST) it.copy(penaltyInTenths = 200) else it
            })
            assertEquals(SaveResult.SAVED, repository.save(original))
            assertEquals(SaveResult.SAVED, repository.reconcile(original))
            assertEquals(SaveResult.CONFLICT, repository.reconcile(unpenalized))

            val reassigned = original.seats.map {
                if (it.seat == Seat.EAST) it.copy(playerId = roster.last().id, penaltyInTenths = 105) else it
            }
            db.execute("CREATE TRIGGER reject_north BEFORE INSERT ON match_seats WHEN NEW.seat = 'NORTH' BEGIN SELECT RAISE(ABORT, 'test'); END")
            val correction = MatchCorrection(original, reassigned, playedAtMillis = original.playedAtMillis - 1)
            assertEquals(CorrectionResult.RETRY, repository.correct(correction))
            original
        }

        val correction = MatchCorrection(original, original.seats.map {
            if (it.seat == Seat.EAST) it.copy(penaltyInTenths = 105) else it
        })
        withDatabase { _, repository ->
            assertEquals(original, repository.history(INITIAL_LEAGUE_ID).single().toMatchRecord())
            assertEquals(CorrectionResult.RETRY, repository.correct(correction))
        }

        val third = withDatabase { db, repository ->
            assertEquals(original, repository.history(INITIAL_LEAGUE_ID).single().toMatchRecord())
            db.execute("DROP TRIGGER reject_north")
            var committed = false
            val losingResult = RoomChronicleRepository(db) {
                committed = true
                error("Commit result lost")
            }
            assertEquals(CorrectionResult.SAVED, losingResult.correct(correction))
            assertTrue(committed)
            assertEquals(CorrectionResult.CONFLICT, repository.correct(correction))
            assertEquals(DeletionResult.CONFLICT, repository.deleteMatch(original))

            val updated = original.copy(seats = correction.seats)
            val third = updated.copy(seats = updated.seats.map {
                if (it.seat == Seat.EAST) it.copy(penaltyInTenths = 300) else it
            })
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(updated, third.seats)))
            assertEquals(CorrectionResult.CONFLICT, repository.reconcileCorrection(correction))
            db.execute("CREATE TRIGGER reject_delete BEFORE DELETE ON matches BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(DeletionResult.RETRY, repository.deleteMatch(third))
            third
        }
        withDatabase { db, repository ->
            assertEquals(third, repository.history(INITIAL_LEAGUE_ID).single().toMatchRecord())
            db.execute("DROP TRIGGER reject_delete")
            assertEquals(DeletionResult.DELETED, repository.deleteMatch(third))
            assertEquals(0, db.count("match_seats"))
        }
        withDatabase { _, repository -> assertTrue(repository.history(INITIAL_LEAGUE_ID).isEmpty()) }
    }

    suspend fun registersNpmInNewDatabases() {
        repeat(2) {
            withDatabase { db, repository ->
                assertNpmPreset(db, repository)
                assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            }
        }
    }

    suspend fun addsNpmWhenMigratingVersionsNineAndEight() {
        val record = withDatabase { _, repository ->
            val match = match("before-npm", registerPlayers(repository), WRC_RULE_ID)
                .withScores(listOf(32_000, 32_000, 32_000, 23_000))
            assertEquals(SaveResult.SAVED, repository.save(match))
            repository.history(INITIAL_LEAGUE_ID).single()
        }
        for (version in listOf(9, 8)) {
            recreateLegacyDatabase(path, version)
            repeat(2) {
                withDatabase { db, repository ->
                    assertNpmPreset(db, repository)
                    assertRmuPreset(db, repository)
                    assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
                    assertEquals(record, repository.history(INITIAL_LEAGUE_ID).single())
                }
            }
        }
    }

    suspend fun keepsBothUserRulesWhenReservingTheOfficialNpmName() {
        val (record, originalRules, standings) = withDatabase { _, repository ->
            repository.registerRule("custom", "移行前")
            repository.registerRule("other-user", "日本プロ麻雀協会（ユーザー）")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "custom"))
            val first = repository.currentRule()
            val saved = match("before-npm-collision", registerPlayers(repository), first.id)
            assertEquals(SaveResult.SAVED, repository.save(saved))
            val revised = RuleInput(first.name, first.calculation, PlacementPoints(55, 5, -10, -50), "新版")
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(first.ruleId, "custom-v2", first, revised))
            Triple(
                saved,
                repository.rules().filterNot { it.preset },
                calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)),
            )
        }
        recreateLegacyDatabase(path, 9)
        BundledSQLiteDriver().open(path).use {
            it.execSQL("UPDATE rules SET name = '日本プロ麻雀協会' WHERE id = 'custom'")
        }
        val renamedVersions = originalRules.filter { it.ruleId == "custom" }
            .map { it.copy(name = "日本プロ麻雀協会（ユーザー2）") }
        repeat(2) {
            withDatabase { db, repository ->
                assertNpmPreset(db, repository)
                val rules = repository.rules()
                assertEquals(
                    originalRules.filter { it.ruleId == "other-user" },
                    rules.filter { it.ruleId == "other-user" },
                )
                assertEquals(renamedVersions, rules.filter { it.ruleId == "custom" })
                assertEquals(renamedVersions.last(), repository.currentRule())
                val saved = repository.history(INITIAL_LEAGUE_ID).single()
                assertEquals(record, saved.toMatchRecord())
                assertEquals(renamedVersions.first(), saved.rule)
                assertEquals(standings, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)))
            }
        }
    }

    suspend fun usesNpmForTheFiveExamplesAndRestoresDeposits() {
        data class Example(
            val scores: List<Int>,
            val deposits: Int,
            val places: List<Int>,
            val pointsInTenths: List<Long>,
        )

        val examples = listOf(
            Example(listOf(33_400, 32_900, 16_500, 16_200), 1, listOf(1, 2, 3, 4), listOf(534, 129, -235, -438)),
            Example(listOf(30_000, 30_000, 22_000, 18_000), 0, listOf(1, 1, 3, 4), listOf(300, 300, -180, -420)),
            Example(listOf(30_000, 30_000, 30_000, 10_000), 0, listOf(1, 1, 1, 4), listOf(167, 167, 166, -500)),
            Example(listOf(37_000, 21_000, 21_000, 21_000), 0, listOf(1, 2, 2, 2), listOf(570, -190, -190, -190)),
            Example(List(4) { 25_000 }, 0, List(4) { 1 }, List(4) { 0L }),
        )
        withDatabase { _, repository ->
            val npm = assertNotNull(repository.ruleVersion(expectedNpmId))
            val roster = registerPlayers(repository)
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, npm.id))
            assertEquals(npm, repository.currentRule())
            for ((index, example) in examples.withIndex()) {
                val result = assertIs<MatchResult.Success>(
                    calculateMatchResults(example.scores.toRawScores(), npm.points, npm.calculation, example.deposits),
                )
                assertEquals(example.places, result.players.map { it.place })
                assertEquals(example.pointsInTenths, result.players.map { it.pointsInTenths })
                assertEquals(example.scores.map(Int::toLong), result.players.map { it.score })
                assertEquals(-10L * example.deposits, result.players.sumOf { it.pointsInTenths })
                val record = match("npm-example-$index", roster, npm.id).withScores(example.scores)
                assertEquals(SaveResult.SAVED, repository.save(record))
            }
            for ((scores, deposits) in listOf(
                examples.first().scores to 0,
                listOf(33_400, 32_900, 16_500, 17_100) to 0,
                listOf(34_400, 32_900, 16_500, 17_200) to 0,
                listOf(33_400, 33_400, 17_000, 17_200) to 0,
                List(4) { 25_000 } to 1,
            )) {
                assertEquals(
                    MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL),
                    calculateMatchResults(scores.toRawScores(), npm.points, npm.calculation, deposits),
                )
            }
            for (deposits in listOf(null, -1)) {
                assertEquals(
                    MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
                    calculateMatchResults(examples.first().scores.toRawScores(), npm.points, npm.calculation, deposits),
                )
            }
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, M_LEAGUE_V2_ID))
        }
        withDatabase { _, repository ->
            assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            val history = buildMatchHistory(repository.history(INITIAL_LEAGUE_ID), TimeZone.UTC).single().matches
            assertEquals(examples.size, history.size)
            for ((index, example) in examples.withIndex()) {
                val record = history.single { it.id == "npm-example-$index" }
                assertEquals(expectedNpmId, record.saved.rule.id)
                assertEquals(example.deposits, record.saved.remainingDeposits)
                assertEquals(example.pointsInTenths, record.seatResults.map { it.result.pointsInTenths })
                assertEquals(example.scores.map(Int::toLong), record.seatResults.map { it.result.score })
            }
        }
    }

    suspend fun keepsNpmCalculationWhenCopyingAndEditingPlacementPoints() {
        val (source, originalCopy) = withDatabase { _, repository ->
            val preset = assertNotNull(repository.ruleVersion(expectedNpmId))
            val input = RuleInput("協会のコピー", preset.calculation, preset.points, "")
            val before = repository.rules()
            assertEquals(RuleWriteResult.FAILED, repository.writeRule("blocked", "blocked", null, input))
            repository.registerRule("ordinary", "通常のルール")
            val ordinary = assertNotNull(repository.ruleVersion("ordinary"))
            assertEquals(RuleWriteResult.FAILED, repository.writeRule(ordinary.ruleId, "blocked-v2", ordinary, input))
            assertEquals(before + ordinary, repository.rules())

            val state = ChronicleState(repository, { kotlin.uuid.Uuid.random().toString() }, { 0L })
            state.loadLeagues()
            state.openRuleManagement()
            val manager = state.ruleManagement
            manager.showRule(preset.ruleId)
            manager.edit(preset)
            manager.copyRule()
            val editor = assertNotNull(manager.editor)
            assertFalse(editor.canChangeCalculation)
            assertEquals(preset.calculation, editor.calculation)
            assertEquals(listOf("50", "10", "-10", "-30"), editor.points)
            manager.save()
            val copied = repository.rules().single { it.name == "日本プロ麻雀協会のコピー" }
            assertFalse(copied.preset)
            assertEquals(preset.calculation, copied.calculation)
            assertEquals(preset.points, copied.points)

            val scores = listOf(30_000, 30_000, 30_000, 9_000)
            val record = match("npm-copy", registerPlayers(repository), copied.id).withScores(scores)
            assertEquals(SaveResult.SAVED, repository.save(record))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, copied.id))
            val edited = input.copy(name = copied.name, points = copied.points.copy(first = 51))
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(copied.ruleId, "npm-copy-v2", copied, edited))
            preset to copied
        }
        withDatabase { _, repository ->
            assertEquals(source, repository.ruleVersion(source.id))
            val latest = repository.currentRule()
            assertEquals("npm-copy-v2", latest.id)
            assertEquals(source.calculation, latest.calculation)
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(originalCopy, saved.rule)
            assertEquals(1, saved.remainingDeposits)
            val history = buildMatchHistory(listOf(saved), TimeZone.UTC).single().matches.single()
            assertEquals(listOf(167L, 167L, 166L, -510L), history.seatResults.map { it.result.pointsInTenths })
            val result = assertIs<MatchResult.Success>(
                calculateMatchResults(RawScores(30_000, 30_000, 30_000, 9_000), latest.points, latest.calculation, 1),
            )
            assertEquals(listOf(170L, 170L, 170L, -510L), result.players.map { it.pointsInTenths })
        }
    }

    suspend fun keepsTheRecordedNpmVersionInCorrectionsStandingsAndCsv() {
        val totalError = "4人の素点と残り供託の合計を100,000点にしてください。"
        withDatabase { _, repository ->
            listOf("A", "B", "C", "D").forEach { assertEquals(NameResult.SAVED, repository.writePlayer(null, it)) }
            val players = repository.players()
            val mLeague = match("m-league", players, M_LEAGUE_V2_ID)
                .copy(playedAtMillis = 14 * 3_600_000L)
                .withScores(listOf(29_500, 30_000, 20_900, 19_600))
            assertEquals(SaveResult.SAVED, repository.save(mLeague))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, expectedNpmId))
            val state = ChronicleState(repository, { "npm" }, { 16 * 3_600_000L })
            state.loadLeagues()
            state.openLeague(INITIAL_LEAGUE_ID)
            state.showScores()
            val scores = listOf(30_100, 29_800, 20_000, 19_100)
            players.forEachIndexed { index, player ->
                state.select(index, player.id)
                state.fields[index].setTextAndPlaceCursorAtEnd(scores[index].toString())
            }
            for (deposits in listOf("0", "2")) {
                state.changeDeposit(deposits)
                state.confirm()
                assertEquals(totalError, state.visibleConfirmation.calculationError)
                assertFalse(state.canSave)
                state.save()
            }
            assertEquals(mLeague, repository.history(INITIAL_LEAGUE_ID).single().toMatchRecord())
            state.changeDeposit("1")
            state.confirm()
            assertTrue(state.canSave)
            state.save()
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, M_LEAGUE_V2_ID))
        }
        withDatabase { _, repository ->
            val history = buildMatchHistory(repository.history(INITIAL_LEAGUE_ID), TimeZone.UTC).single()
            val npm = history.matches.single { it.id == "npm" }
            assertEquals(expectedNpmId, npm.saved.rule.id)
            assertEquals(listOf(501L, 98L, -200L, -409L), npm.seatResults.map { it.result.pointsInTenths })
            val editor = MatchCorrectionState(npm, repository.players(), TimeZone.UTC)
            assertEquals("1", editor.depositText)
            editor.fields[0].setTextAndPlaceCursorAtEnd("30000")
            editor.fields[1].setTextAndPlaceCursorAtEnd("29900")
            for (deposits in listOf("0", "2")) {
                editor.changeDeposit(deposits)
                editor.confirm()
                assertEquals(totalError, editor.visibleConfirmation.calculationError)
                assertFalse(editor.canSave)
            }
            editor.changeDeposit("1")
            editor.confirm()
            assertEquals(listOf(1, 2, 3, 4), editor.visibleConfirmation.rows.map { it.place })
            assertEquals(listOf("+50.0 pt", "+9.9 pt", "-20.0 pt", "-40.9 pt"), editor.visibleConfirmation.rows.map { it.points })
            assertTrue(editor.canSave)
            assertEquals(expectedNpmId, editor.request().ruleId)
            assertEquals(CorrectionResult.SAVED, repository.correct(editor.request()))
        }
        withDatabase { _, repository ->
            assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            val source = repository.standingsSource(INITIAL_LEAGUE_ID)
            val standings = calculateLeagueStandings(source)
            assertEquals(2, standings.matchCount)
            assertEquals(listOf("B", "A", "C", "D"), standings.rows.map { it.player.name })
            assertEquals(listOf(599L, 595L, -391L, -813L), standings.rows.map { it.pointsInTenths })
            assertTrue(standings.rows.all { it.appearances == 2 })
            val day = buildMatchHistory(source.matches, TimeZone.UTC).single()
            val npm = day.matches.single { it.id == "npm" }
            assertEquals(expectedNpmId, npm.saved.rule.id)
            assertEquals(1, npm.saved.remainingDeposits)
            assertEquals(listOf(500L, 99L, -200L, -409L), npm.seatResults.map { it.result.pointsInTenths })
            val csv = buildReconciliationCsv("初期リーグ", day, source.members)
            assertEquals(
                listOf(
                    "1,14:00,東,29500,9.5,,南,30000,50.0,,西,20900,-19.1,,北,19600,-40.4,",
                    "2,16:00,東,30000,50.0,,南,29900,9.9,,西,20000,-20.0,,北,19100,-40.9,",
                ),
                csv.bytes.decodeToString().split("\r\n").drop(1),
            )
        }
    }

    private suspend fun assertNpmPreset(db: ChronicleDatabase, repository: ChronicleRepository) {
        val preset = assertNotNull(
            repository.ruleVersion(expectedNpmId),
            "Missing Japan Professional Mahjong Association preset",
        )
        assertEquals(
            MatchRule(
                expectedNpmId,
                MatchCalculation(25_000, 30_000, true, DepositSettlement.LEAVE_ON_TABLE, maxTieSize = 4),
                PlacementPoints(50, 10, -10, -30),
                "日本プロ麻雀協会",
                preset = true,
                label = "第25期雀王戦A1リーグ",
            ),
            preset,
        )
        assertEquals(expectedPresetVersionIds, repository.rules().filter { it.preset }.map { it.id })
        assertEquals(11, db.intQuery("PRAGMA user_version"))
        assertEquals(1, db.intQuery("SELECT count(*) FROM rules WHERE id = '$expectedNpmId'"))
        assertEquals(
            1,
            db.intQuery("SELECT count(*) FROM rule_versions WHERE ruleId = '$expectedNpmId' AND calculation = 'npm-v1'"),
        )
    }

    suspend fun registersRmuInNewDatabases() {
        repeat(2) {
            withDatabase { db, repository ->
                assertRmuPreset(db, repository)
                assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            }
        }
    }

    suspend fun addsRmuWhenMigratingVersionsEightAndSeven() {
        val existing = withDatabase { _, repository ->
            val record = match("before-rmu", registerPlayers(repository), WRC_RULE_ID)
                .withScores(listOf(32_000, 32_000, 32_000, 23_000))
            assertEquals(SaveResult.SAVED, repository.save(record))
            repository.history(INITIAL_LEAGUE_ID).single()
        }
        for (version in listOf(8, 7)) {
            recreateLegacyDatabase(path, version)
            repeat(2) {
                withDatabase { db, repository ->
                    assertRmuPreset(db, repository)
                    assertMuLeaguePreset(db, repository)
                    assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
                    assertEquals(existing, repository.history(INITIAL_LEAGUE_ID).single())
                }
            }
        }
    }

    suspend fun keepsUserRuleVersionsWhenReservingTheOfficialRmuName() {
        val (record, versions, standings) = withDatabase { _, repository ->
            repository.registerRule("custom", "移行前")
            repository.registerRule("other-user", "RMU（ユーザー）")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "custom"))
            val first = repository.currentRule()
            val saved = match("before-rmu-collision", registerPlayers(repository), first.id)
            assertEquals(SaveResult.SAVED, repository.save(saved))
            val revised = RuleInput(first.name, first.calculation, PlacementPoints(55, 5, -10, -50), "新版")
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(first.ruleId, "custom-v2", first, revised))
            Triple(
                saved,
                repository.rules().filter { it.ruleId == first.ruleId },
                calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)),
            )
        }
        recreateLegacyDatabase(path, 8)
        BundledSQLiteDriver().open(path).use {
            it.execSQL("UPDATE rules SET name = 'RMU' WHERE id = 'custom'")
        }
        repeat(2) {
            withDatabase { db, repository ->
                assertRmuPreset(db, repository)
                val rules = repository.rules()
                assertEquals("RMU（ユーザー）", rules.single { it.ruleId == "other-user" }.name)
                val expectedVersions = versions.map { it.copy(name = "RMU（ユーザー2）") }
                assertEquals(expectedVersions, rules.filter { it.ruleId == "custom" })
                assertEquals(expectedVersions.last(), repository.currentRule())
                val saved = repository.history(INITIAL_LEAGUE_ID).single()
                assertEquals(record, saved.toMatchRecord())
                assertEquals(expectedVersions.first(), saved.rule)
                assertEquals(standings, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)))
            }
        }
    }

    suspend fun usesRmuPresetForTheSixExamplesAndRestoresTheRecordedVersion() {
        data class Example(
            val scores: List<Int>,
            val deposits: Int,
            val places: List<Int>,
            val pointsInTenths: List<Long>,
        )

        val examples = listOf(
            Example(listOf(27_000, 45_100, 13_900, 34_000), 0, listOf(3, 1, 4, 2), listOf(-80, 301, -311, 90)),
            Example(listOf(27_000, 45_100, 13_000, 33_900), 1, listOf(3, 1, 4, 2), listOf(-80, 301, -320, 89)),
            Example(listOf(40_000, 25_000, 40_000, 15_000), 0, listOf(1, 3, 1, 4), listOf(200, -100, 200, -300)),
            Example(listOf(35_000, 14_000, 35_000, 35_000), 1, listOf(1, 4, 1, 1), listOf(100, -310, 100, 100)),
            Example(listOf(45_000, 25_000, 25_000, 25_000), 0, listOf(1, 2, 2, 2), listOf(300, -100, -100, -100)),
            Example(listOf(29_500, 29_500, 29_500, 29_500), 2, listOf(1, 1, 1, 1), listOf(-5, -5, -5, -5)),
        )
        withDatabase { _, repository ->
            val rmu = assertNotNull(repository.ruleVersion(expectedRmuId), "Missing RMU preset")
            val wrc = assertNotNull(repository.ruleVersion(WRC_RULE_ID))
            val roster = registerPlayers(repository)
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, rmu.id))
            assertEquals(rmu, repository.currentRule())
            for ((index, example) in examples.withIndex()) {
                val scores = example.scores.toRawScores()
                val result = assertIs<MatchResult.Success>(
                    calculateMatchResults(scores, rmu.points, rmu.calculation, example.deposits),
                )
                assertEquals(example.places, result.players.map { it.place })
                assertEquals(example.pointsInTenths, result.players.map { it.pointsInTenths })
                assertEquals(example.scores.map(Int::toLong), result.players.map { it.score })
                assertEquals(-10L * example.deposits, result.players.sumOf { it.pointsInTenths })
                assertEquals(result, calculateMatchResults(scores, wrc.points, wrc.calculation, example.deposits))
                for (rule in listOf(rmu, wrc)) {
                    val record = match("${rule.id}-example-$index", roster, rule.id).withScores(example.scores)
                    assertEquals(SaveResult.SAVED, repository.save(record))
                }
            }
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, SAIKOUISEN_RULE_ID))
            val scores = examples[3].scores.toRawScores()
            for (deposits in listOf(null, -1)) {
                assertEquals(
                    MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
                    calculateMatchResults(scores, rmu.points, rmu.calculation, deposits),
                )
            }
            assertEquals(
                MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL),
                calculateMatchResults(scores, rmu.points, rmu.calculation, 0),
            )
        }
        withDatabase { _, repository ->
            assertEquals(SAIKOUISEN_RULE_ID, repository.currentRule().id)
            val saved = repository.history(INITIAL_LEAGUE_ID)
            val history = buildMatchHistory(saved, TimeZone.UTC).single().matches
            assertEquals(examples.size * 2, saved.size)
            for ((index, example) in examples.withIndex()) {
                for (ruleId in listOf(expectedRmuId, WRC_RULE_ID)) {
                    val id = "$ruleId-example-$index"
                    val record = saved.single { it.id == id }
                    assertEquals(ruleId, record.rule.id)
                    assertEquals(example.deposits, record.remainingDeposits)
                    val results = history.single { it.id == id }.seatResults.map { it.result }
                    assertEquals(example.places, results.map { it.place })
                    assertEquals(example.pointsInTenths, results.map { it.pointsInTenths })
                    assertEquals(example.scores.map(Int::toLong), results.map { it.score })
                }
            }
        }
    }

    suspend fun copiesRmuWithItsCalculationAndPlacementPoints() {
        val (preset, copied) = withDatabase { _, repository ->
            val source = assertNotNull(repository.ruleVersion(expectedRmuId), "Missing RMU preset")
            val state = ChronicleState(repository, { kotlin.uuid.Uuid.random().toString() }, { 0L })
            state.loadLeagues()
            state.openRuleManagement()
            val manager = state.ruleManagement
            manager.showRule(source.ruleId)
            manager.edit(source)
            assertEquals(source, manager.copySource)
            manager.copyRule()
            val editor = assertNotNull(manager.editor)
            assertEquals("RMUのコピー", editor.name)
            assertEquals(source.calculation, editor.calculation)
            assertFalse(editor.canChangeCalculation)
            assertEquals(listOf("15", "5", "-5", "-15"), editor.points)
            manager.save()
            source to repository.rules().single { it.name == "RMUのコピー" }
        }
        withDatabase { _, repository ->
            val copy = assertNotNull(repository.ruleVersion(copied.id))
            assertEquals(copied, copy)
            assertFalse(copy.preset)
            assertTrue(copy.ruleId != preset.ruleId)
            assertEquals(1, copy.number)
            assertEquals(preset.calculation, copy.calculation)
            assertEquals(preset.points, copy.points)
            val scores = RawScores(35_000, 14_000, 35_000, 35_000)
            val originalResult = assertIs<MatchResult.Success>(
                calculateMatchResults(scores, preset.points, preset.calculation, deposits = 1),
            )
            assertEquals(originalResult, calculateMatchResults(scores, copy.points, copy.calculation, 1))
            assertEquals(-10L, originalResult.players.sumOf { it.pointsInTenths })
            assertEquals(preset, repository.ruleVersion(preset.id))
        }
    }

    private suspend fun assertRmuPreset(db: ChronicleDatabase, repository: ChronicleRepository) {
        val presets = repository.rules().filter { it.preset }
        val rmu = assertNotNull(presets.singleOrNull { it.id == expectedRmuId }, "Missing RMU preset")
        assertEquals(
            MatchRule(
                expectedRmuId,
                MatchCalculation(30_000, 30_000, true, DepositSettlement.LEAVE_ON_TABLE, maxTieSize = 4),
                PlacementPoints(15, 5, -5, -15),
                "RMU",
                preset = true,
                label = "第18期令昭位戦A1リーグ",
            ),
            rmu,
        )
        assertEquals(expectedPresetVersionIds, presets.map { it.id })
        assertEquals(11, db.intQuery("PRAGMA user_version"))
        assertEquals(1, db.intQuery("SELECT count(*) FROM rules WHERE id = '$expectedRmuId'"))
        assertEquals(
            1,
            db.intQuery("SELECT count(*) FROM rule_versions WHERE ruleId = '$expectedRmuId' AND calculation = 'wrc-v1'"),
        )
    }

    suspend fun registersMuLeagueInNewDatabases() {
        repeat(2) {
            withDatabase { db, repository ->
                assertMuLeaguePreset(db, repository)
                assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            }
        }
    }

    suspend fun addsMuLeagueWhenMigratingVersionSeven() {
        val existing = withDatabase { _, repository ->
            val record = match("before-mu-league", registerPlayers(repository), WRC_RULE_ID)
                .withScores(listOf(32_000, 32_000, 32_000, 23_000))
            assertEquals(SaveResult.SAVED, repository.save(record))
            repository.history(INITIAL_LEAGUE_ID).single()
        }
        recreateLegacyDatabase(path, 7)
        repeat(2) {
            withDatabase { db, repository ->
                assertMuLeaguePreset(db, repository)
                assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
                assertEquals(existing, repository.history(INITIAL_LEAGUE_ID).single())
            }
        }
    }

    suspend fun keepsUserRuleVersionsWhenReservingTheOfficialMuLeagueName() {
        val (record, versions, standings) = withDatabase { _, repository ->
            repository.registerRule("custom", "移行前")
            repository.registerRule("other-user", "麻将連合（ユーザー）")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "custom"))
            val first = repository.currentRule()
            val saved = match("before-mu-league-collision", registerPlayers(repository), first.id)
            assertEquals(SaveResult.SAVED, repository.save(saved))
            val revised = RuleInput(first.name, first.calculation, PlacementPoints(55, 5, -10, -50), "新版")
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(first.ruleId, "custom-v2", first, revised))
            Triple(
                saved,
                repository.rules().filter { it.ruleId == first.ruleId },
                calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)),
            )
        }
        recreateLegacyDatabase(path, 7)
        BundledSQLiteDriver().open(path).use {
            it.execSQL("UPDATE rules SET name = '麻将連合' WHERE id = 'custom'")
        }
        repeat(2) {
            withDatabase { db, repository ->
                assertMuLeaguePreset(db, repository)
                val rules = repository.rules()
                assertEquals("麻将連合（ユーザー）", rules.single { it.ruleId == "other-user" }.name)
                val expectedVersions = versions.map { it.copy(name = "麻将連合（ユーザー2）") }
                assertEquals(expectedVersions, rules.filter { it.ruleId == "custom" })
                assertEquals(expectedVersions.last(), repository.currentRule())
                val saved = repository.history(INITIAL_LEAGUE_ID).single()
                assertEquals(record, saved.toMatchRecord())
                assertEquals(expectedVersions.first(), saved.rule)
                assertEquals(standings, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)))
            }
        }
    }

    suspend fun restoresSavedMuLeagueDepositsAndResultsAfterReopening() {
        val record = withDatabase { _, repository ->
            val match = match("mu-league-with-deposit", registerPlayers(repository), expectedMuLeagueId)
                .withScores(listOf(32_000, 32_000, 32_000, 23_000))
            assertEquals(SaveResult.SAVED, repository.save(match))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, WRC_RULE_ID))
            match
        }
        withDatabase { _, repository ->
            assertEquals(WRC_RULE_ID, repository.currentRule().id)
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(record, saved.toMatchRecord())
            assertEquals(1, saved.remainingDeposits)
            val history = buildMatchHistory(listOf(saved), TimeZone.UTC).single().matches.single()
            assertEquals(
                listOf(
                    PlayerResult(1, 60, 32_000), PlayerResult(1, 60, 32_000),
                    PlayerResult(1, 60, 32_000), PlayerResult(4, -190, 23_000),
                ),
                history.seatResults.map { it.result },
            )
        }
    }

    suspend fun copiesMuLeagueWithItsCalculationAndPlacementPoints() {
        val (preset, copied) = withDatabase { _, repository ->
            val source = assertNotNull(repository.ruleVersion(expectedMuLeagueId), "Missing Mahjong Union preset")
            val state = ChronicleState(repository, { kotlin.uuid.Uuid.random().toString() }, { 0L })
            state.loadLeagues()
            state.openRuleManagement()
            val manager = state.ruleManagement
            manager.showRule(source.ruleId)
            manager.edit(source)
            assertEquals(source, manager.copySource)
            manager.copyRule()
            val editor = assertNotNull(manager.editor)
            assertEquals("麻将連合のコピー", editor.name)
            assertEquals(source.calculation, editor.calculation)
            assertFalse(editor.canChangeCalculation)
            assertEquals(listOf("12", "4", "-4", "-12"), editor.points)
            manager.save()
            source to repository.rules().single { it.name == "麻将連合のコピー" }
        }
        withDatabase { _, repository ->
            val copy = assertNotNull(repository.ruleVersion(copied.id))
            assertEquals(copied, copy)
            assertFalse(copy.preset)
            assertTrue(copy.ruleId != preset.ruleId)
            assertEquals(1, copy.number)
            assertEquals(preset.calculation, copy.calculation)
            assertEquals(preset.points, copy.points)
            val scores = RawScores(32_000, 32_000, 32_000, 23_000)
            val originalResult = assertIs<MatchResult.Success>(
                calculateMatchResults(scores, preset.points, preset.calculation, deposits = 1),
            )
            val copyResult = calculateMatchResults(scores, copy.points, copy.calculation, 1)
            assertEquals(originalResult, copyResult)
            assertEquals(preset, repository.ruleVersion(preset.id))
        }
    }

    private suspend fun assertMuLeaguePreset(db: ChronicleDatabase, repository: ChronicleRepository) {
        val presets = repository.rules().filter { it.preset }
        val muLeague = assertNotNull(presets.singleOrNull { it.id == expectedMuLeagueId }, "Missing Mahjong Union preset")
        assertEquals(
            MatchRule(
                expectedMuLeagueId,
                MatchCalculation(30_000, 30_000, true, DepositSettlement.LEAVE_ON_TABLE, maxTieSize = 4),
                PlacementPoints(12, 4, -4, -12),
                "麻将連合",
                preset = true,
                label = "第24期μリーグ",
            ),
            muLeague,
        )
        assertEquals(expectedPresetVersionIds, presets.map { it.id })
        assertEquals(11, db.intQuery("PRAGMA user_version"))
        assertEquals(1, db.intQuery("SELECT count(*) FROM rules WHERE id = '$expectedMuLeagueId'"))
        assertEquals(
            1,
            db.intQuery("SELECT count(*) FROM rule_versions WHERE ruleId = '$expectedMuLeagueId' AND calculation = 'wrc-v1'"),
        )
    }

    suspend fun addsWrcWhenOpeningVersionFiveWithoutANameCollision() {
        val (freshRules, existing) = withDatabase { _, repository ->
            val freshRules = repository.rules()
            repository.registerRule("custom", "既存ユーザールール")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "custom"))
            val saved = match("before-wrc", registerPlayers(repository), "custom")
            assertEquals(SaveResult.SAVED, repository.save(saved))
            freshRules to repository.history(INITIAL_LEAGUE_ID).single()
        }
        recreateLegacyDatabase(path, 5)
        repeat(2) {
            withDatabase { _, repository ->
                assertEquals(freshRules + existing.rule, repository.rules())
                assertEquals(existing.rule, repository.currentRule())
                assertEquals(existing, repository.history(INITIAL_LEAGUE_ID).single())
            }
        }
    }

    suspend fun migratesVersionFiveAndReservesTheOfficialWrcName() {
        val original = withDatabase { _, repository ->
            val roster = registerPlayers(repository)
            repository.registerRule("custom", "移行前")
            repository.registerRule("other-user", "${WRC_RULE_NAME}（ユーザー）")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "custom"))
            val record = match("before-wrc", roster, "custom")
            assertEquals(SaveResult.SAVED, repository.save(record))
            val first = repository.currentRule()
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(first.ruleId, "custom-v2", first,
                RuleInput(first.name, first.calculation, PlacementPoints(55, 5, -10, -50), "新版")))
            val versions = repository.rules().filter { it.ruleId == "custom" }
            Triple(record, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)), versions)
        }
        recreateLegacyDatabase(path, 5)
        BundledSQLiteDriver().open(path).use {
            it.execSQL("UPDATE rules SET name = '$WRC_RULE_NAME' WHERE id = 'custom'")
        }
        withDatabase { _, repository ->
            val (record, standings, versions) = original
            val rules = repository.rules()
            assertEquals(expectedPresetVersionIds, rules.filter { it.preset }.map { it.id })
            assertEquals("${WRC_RULE_NAME}（ユーザー）", rules.single { it.id == "other-user" }.name)
            val wrc = rules.single { it.id == WRC_RULE_ID }
            assertEquals(WRC_RULE_NAME, wrc.name)
            assertEquals("2025", wrc.label)
            assertEquals(PlacementPoints(15, 5, -5, -15), wrc.points)
            val expectedVersions = versions.map { it.copy(name = "${WRC_RULE_NAME}（ユーザー2）") }
            assertEquals(expectedVersions.last(), repository.currentRule())
            assertEquals(expectedVersions, rules.filter { it.ruleId == "custom" })
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(record, saved.toMatchRecord())
            assertEquals("${WRC_RULE_NAME}（ユーザー2）", saved.rule.name)
            assertEquals(standings, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)))
        }
        withDatabase { _, repository -> assertEquals(1, repository.rules().count { it.id == WRC_RULE_ID }) }
    }

    suspend fun keepsWrcCalculationWhenCopyingAndEditingUserRules() {
        val copied = withDatabase { _, repository ->
            val original = repository.rules()
            val wrc = original.single { it.id == WRC_RULE_ID }
            val input = RuleInput("WRC方式のユーザールール", wrc.calculation, wrc.points, "")
            assertEquals(RuleWriteResult.FAILED, repository.writeRule("blocked", "blocked-v1", null, input))
            assertEquals(original, repository.rules())

            val state = ChronicleState(repository, { kotlin.uuid.Uuid.random().toString() }, { 0L })
            state.loadLeagues()
            state.openRuleManagement()
            val manager = state.ruleManagement
            manager.showRule(wrc.ruleId)
            manager.edit(wrc)
            assertEquals(wrc, manager.copySource)
            manager.copyRule()
            val editor = assertNotNull(manager.editor)
            assertEquals(wrc.calculation, editor.calculation)
            assertFalse(editor.canChangeCalculation)
            assertEquals(listOf("15", "5", "-5", "-15"), editor.points)
            manager.save()
            val copied = repository.rules().single { it.name == editor.name }
            assertEquals(wrc.points, copied.points)
            assertEquals(wrc.calculation, copied.calculation)
            val beforeEdit = repository.rules()
            assertEquals(RuleWriteResult.FAILED, repository.writeRule(
                copied.ruleId, "blocked-v2", copied, input.copy(calculation = tableDepositCalculation),
            ))
            assertEquals(beforeEdit, repository.rules())

            val roster = registerPlayers(repository)
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, wrc.id))
            state.back()
            state.back()
            state.openLeague(INITIAL_LEAGUE_ID)
            state.showScores()
            roster.take(4).forEachIndexed { index, player ->
                state.select(index, player.id)
                state.fields[index].setTextAndPlaceCursorAtEnd("29500")
            }
            state.changeDeposit("2")
            state.confirm()
            assertTrue(state.canSave)
            assertEquals(List(4) { "-0.5 pt" }, state.visibleConfirmation.rows.map { it.points })

            state.selectAppliedRule(copied)
            assertFalse(state.canSave)
            assertTrue(state.visibleConfirmation.rows.isEmpty())
            state.confirm()
            assertTrue(state.canSave)
            assertEquals(List(4) { "-0.5 pt" }, state.visibleConfirmation.rows.map { it.points })
            state.save()
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(copied.id, saved.rule.id)
            assertEquals(2, saved.remainingDeposits)
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, copied.id))
            val edited = input.copy(name = copied.name, points = copied.points.copy(third = -4))
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(copied.ruleId, "wrc-copy-v2", copied, edited))
            copied
        }
        withDatabase { _, repository ->
            val latest = repository.currentRule()
            assertEquals("wrc-copy-v2", latest.id)
            assertEquals(copied.calculation, latest.calculation)
            assertEquals(-4, latest.points.third)
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(copied, saved.rule)
            assertEquals(2, saved.remainingDeposits)
            val result = assertIs<MatchResult.Success>(calculateMatchResults(
                RawScores(30_000, 30_000, 30_000, 29_000), latest.points, latest.calculation, deposits = 1,
            ))
            assertEquals(listOf(54L, 53L, 53L, -160L), result.players.map { it.pointsInTenths })
        }
    }

    suspend fun usesRecordedRulesForWrcStandingsCorrectionsAndCsvAfterReopening() {
        val (wrc, saikouisen) = withDatabase { _, repository ->
            listOf("A", "B", "C", "D").forEach { assertEquals(NameResult.SAVED, repository.writePlayer(null, it)) }
            val roster = repository.players()
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, WRC_RULE_ID))
            val wrc = match("wrc-tie", roster, WRC_RULE_ID).withScores(listOf(29_500, 29_500, 29_500, 29_500))
            val saikouisen = match("existing-saikouisen", roster, SAIKOUISEN_RULE_ID)
                .copy(playedAtMillis = 60_000L).withScores(listOf(45_000, 34_000, 27_000, 14_000))
            assertEquals(SaveResult.SAVED, repository.save(wrc))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, SAIKOUISEN_RULE_ID))
            wrc to saikouisen
        }
        withDatabase { _, repository ->
            val saved = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(WRC_RULE_ID, saved.rule.id)
            assertEquals(2, saved.remainingDeposits)
            assertEquals(listOf("A", "B", "C", "D"),
                buildMatchHistory(listOf(saved), TimeZone.UTC).single().matches.single().leaders)
            val standings = calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID))
            assertEquals(1, standings.matchCount)
            assertTrue(standings.rows.all { it.appearances == 1 && it.place == 1 && it.pointsInTenths == -5L })

            assertEquals(SaveResult.SAVED, repository.save(saikouisen))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, INITIAL_RULE_ID))
            val editedWrc = wrc.withScores(listOf(29_600, 29_200, 29_600, 29_600))
            val editedSaikouisen = saikouisen.withScores(listOf(45_100, 33_900, 27_000, 14_000))
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(wrc, editedWrc.seats)))
            val wrcOnly = repository.history(INITIAL_LEAGUE_ID).single { it.id == wrc.id }
            val roster = repository.players()
            val correctedStandings = calculateLeagueStandings(LeagueStandingsSource(roster, listOf(wrcOnly)))
            assertEquals(1, correctedStandings.matchCount)
            assertEquals(listOf(1, 1, 1, 4), correctedStandings.rows.map { it.place })
            assertEquals(listOf(46L, 46L, 46L, -158L), correctedStandings.rows.map { it.pointsInTenths })
            assertTrue(correctedStandings.rows.all { it.appearances == 1 })
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(saikouisen, editedSaikouisen.seats)))
        }
        withDatabase { _, repository ->
            val records = repository.history(INITIAL_LEAGUE_ID)
            assertEquals(INITIAL_RULE_ID, repository.currentRule().id)
            assertEquals(WRC_RULE_ID, records.single { it.id == wrc.id }.rule.id)
            assertEquals(SAIKOUISEN_RULE_ID, records.single { it.id == saikouisen.id }.rule.id)
            val standings = calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID))
            assertEquals(2, standings.matchCount)
            assertEquals(listOf(497L, -19L, -84L, -414L), standings.rows.map { it.pointsInTenths })
            assertTrue(standings.rows.all { it.appearances == 2 })
            val day = buildMatchHistory(records, TimeZone.UTC).single()
            val csv = buildReconciliationCsv("初期リーグ", day, repository.players())
            assertEquals(
                listOf(
                    "1,00:00,東,29600,4.6,,南,29200,-15.8,,西,29600,4.6,,北,29600,4.6,",
                    "2,00:01,東,45100,45.1,,南,33900,13.9,,西,27000,-13.0,,北,14000,-46.0,",
                ),
                csv.bytes.decodeToString().split("\r\n").drop(1),
            )
        }
    }

    private fun MatchRecord.withScores(scores: List<Int>): MatchRecord =
        copy(seats = seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) })

    suspend fun restoresMLeagueTiesAndSettledScoresAfterReopening() {
        val input = listOf(10_700, 29_100, 29_100, 29_100)
        val corrected = listOf(10_400, 29_200, 29_200, 29_200)
        withDatabase { _, repository ->
            listOf("A", "B", "C", "D").forEach { assertEquals(NameResult.SAVED, repository.writePlayer(null, it)) }
            val players = repository.players()
            val old = match("old", players).withScores(listOf(40_900, 25_000, 20_000, 14_100))
            assertEquals(SaveResult.SAVED, repository.save(old))
            val saves = mutableListOf<MatchRecord>()
            val lookups = mutableListOf<MatchRecord>()
            val interruptedRepository = object : ChronicleRepository by repository {
                override suspend fun save(record: MatchRecord): SaveResult {
                    saves.add(record)
                    return if (saves.size == 1) SaveResult.UNKNOWN else repository.save(record)
                }

                override suspend fun reconcile(record: MatchRecord): SaveResult {
                    lookups.add(record)
                    return repository.reconcile(record)
                }
            }
            val state = ChronicleState(interruptedRepository, { "three-tied" }, { 60_000L })
            state.loadLeagues()
            state.openLeagueName(create = true)
            assertEquals(M_LEAGUE_V2_ID, state.leagueRuleSelection?.id)
            state.back()
            state.openLeague(INITIAL_LEAGUE_ID)
            state.showScores()
            assertEquals(M_LEAGUE_V2_ID, state.appliedRule?.id)
            assertEquals("0", state.depositText)
            players.forEachIndexed { index, player ->
                state.select(index, player.id)
                state.fields[index].setTextAndPlaceCursorAtEnd(input[index].toString())
            }
            state.changeDeposit("2")
            state.confirm()
            assertEquals(listOf("10,700", "29,900", "29,700", "29,700"), state.visibleConfirmation.rows.map { it.score })
            val first = repository.rules().single { it.id == INITIAL_RULE_ID }
            val second = repository.rules().single { it.id == M_LEAGUE_V2_ID }
            state.selectAppliedRule(first)
            state.confirm()
            assertEquals("4人の素点の合計を100,000点にしてください。", state.visibleConfirmation.calculationError)
            state.selectAppliedRule(second)
            assertEquals("2", state.depositText)
            assertFalse(state.canSave)
            assertTrue(state.visibleConfirmation.rows.isEmpty())
            state.confirm()
            assertEquals(listOf(4, 1, 1, 1), state.visibleConfirmation.rows.map { it.place })
            assertTrue(state.canSave)
            state.save()
            assertEquals(SaveState.UNKNOWN, state.saveState)
            val firstRequest = saves.single()
            assertEquals(M_LEAGUE_V2_ID, firstRequest.ruleId)
            assertEquals(input, firstRequest.seats.map { it.score })
            state.reconcile()
            assertEquals(listOf(firstRequest), lookups)
            assertEquals(SaveState.FAILED, state.saveState)
            assertTrue(repository.history(INITIAL_LEAGUE_ID).none { it.id == firstRequest.id })
            state.save()
            assertEquals(listOf(firstRequest, firstRequest), saves)
            assertEquals(firstRequest, repository.history(INITIAL_LEAGUE_ID).single { it.id == firstRequest.id }.toMatchRecord())

            val four = match("four-tied", players, second.id).withScores(List(4) { 24_500 })
                .copy(playedAtMillis = 120_000L)
            assertEquals(SaveResult.SAVED, repository.save(four))
        }
        withDatabase { _, repository ->
            val records = repository.history(INITIAL_LEAGUE_ID)
            val day = buildMatchHistory(records, TimeZone.UTC).single()
            val three = day.matches.single { it.id == "three-tied" }
            val four = day.matches.single { it.id == "four-tied" }
            assertEquals(INITIAL_RULE_ID, records.single { it.id == "old" }.rule.id)
            assertEquals(M_LEAGUE_V2_ID, three.saved.rule.id)
            assertEquals(input, three.saved.toMatchRecord().seats.map { it.score })
            assertEquals(2, three.saved.remainingDeposits)
            assertEquals(2, four.saved.remainingDeposits)
            assertEquals(listOf("B", "C", "D"), three.leaders)
            assertEquals(listOf("A", "B", "C", "D"), four.leaders)
            assertEquals(List(4) { "25,000" }, four.rows.map { it.score })

            val standings = calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID))
            assertEquals(listOf(216L, 116L, -36L, -296L), standings.rows.map { it.pointsInTenths })
            assertTrue(standings.rows.all { it.appearances == 3 })
            val players = repository.players()
            val csv = buildReconciliationCsv("初期リーグ", day, players)
            assertEquals(
                "2,00:01,東,10700,-49.3,,南,29900,16.6,,西,29700,16.4,,北,29700,16.3,",
                csv.bytes.decodeToString().split("\r\n")[2],
            )

            val correction = MatchCorrectionState(three, players, TimeZone.UTC)
            val rules = repository.rules()
            correction.ruleOptions = MatchRuleOptions.Ready(rules)
            assertEquals(input.map(Int::toString), correction.fields.map { it.text.toString() })
            correction.confirm()
            correction.selectRule(rules.single { it.id == INITIAL_RULE_ID })
            assertNull(correction.depositText)
            correction.confirm()
            assertEquals("4人の素点の合計を100,000点にしてください。", correction.visibleConfirmation.calculationError)
            correction.selectRule(three.saved.rule)
            assertEquals("2", correction.depositText)
            assertTrue(correction.visibleConfirmation.rows.isEmpty())
            assertFalse(correction.canSave)
            correction.confirm()
            assertEquals(listOf(4, 1, 1, 1), correction.visibleConfirmation.rows.map { it.place })
            correction.fields.forEachIndexed { index, field ->
                field.setTextAndPlaceCursorAtEnd(corrected[index].toString())
            }
            correction.confirm()
            assertTrue(correction.canSave)
            assertEquals(CorrectionResult.SAVED, repository.correct(correction.request()))
        }
        withDatabase { _, repository ->
            val saved = repository.history(INITIAL_LEAGUE_ID).single { it.id == "three-tied" }
            assertEquals(M_LEAGUE_V2_ID, saved.rule.id)
            assertEquals(2, saved.remainingDeposits)
            assertEquals(corrected, saved.toMatchRecord().seats.map { it.score })
            val result = buildMatchHistory(listOf(saved), TimeZone.UTC).single().matches.single()
            assertEquals(listOf("-49.6 pt", "+16.7 pt", "+16.5 pt", "+16.4 pt"), result.rows.map { it.points })
        }
    }

    suspend fun migratesVersionFourRulesAndKeepsTheirReferences() {
        val original = withDatabase { _, repository ->
            val roster = registerPlayers(repository)
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", true, SAIKOUISEN_RULE_ID))
            assertTrue(repository.addMembers("other", roster.map { it.id }.toSet()))
            val first = match("legacy-m", roster)
            val scores = listOf(45_000, 34_000, 27_000, 13_000)
            val second = first.copy(id = "legacy-s", leagueId = "other", ruleId = SAIKOUISEN_RULE_ID, playedAtMillis = -60L,
                seats = first.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) })
            for (record in listOf(first, second)) assertEquals(SaveResult.SAVED, repository.save(record))
            val deleted = first.copy(id = "legacy-deleted")
            assertEquals(SaveResult.SAVED, repository.save(deleted))
            assertEquals(DeletionResult.DELETED, repository.deleteMatch(deleted))
            val standings = listOf(INITIAL_LEAGUE_ID, "other").associateWith {
                calculateLeagueStandings(repository.standingsSource(it))
            }
            Triple(listOf(first, second), deleted, standings)
        }
        recreateLegacyDatabase(path, 4)
        withDatabase { _, repository ->
            val (records, deleted, standings) = original
            for (record in records) {
                assertEquals(record.ruleId, repository.currentRule(record.leagueId).id)
                assertEquals(SaveResult.SAVED, repository.reconcile(record))
                assertEquals(standings.getValue(record.leagueId), calculateLeagueStandings(repository.standingsSource(record.leagueId)))
            }
            assertEquals(1, repository.history("other").single().remainingDeposits)
            assertEquals(SaveResult.DELETED, repository.reconcile(deleted))
        }
    }

    suspend fun userRuleEditsKeepSavedVersionsAndRejectStaleWrites() {
        val original = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val input = RuleInput("流王戦", tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "")
            assertEquals(RuleWriteResult.DUPLICATE, repository.writeRule("r", "r1", null, input.copy(name = " Mリーグ ")))
            assertEquals(RuleWriteResult.SAVED, repository.writeRule("r", "r1", null, input))
            val first = repository.rules().single { it.id == "r1" }
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, first.id))
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", true, first.id))
            assertEquals(listOf("初期リーグ", "Other"), repository.leaguesUsingRule(first.ruleId))
            val match = match("initial-version", roster, first.id)
            assertEquals(SaveResult.SAVED, repository.save(match))
            val before = repository.standingsSource(INITIAL_LEAGUE_ID)
            val dayBefore = buildMatchHistory(before.matches, TimeZone.UTC).single()
            val csvBefore = buildReconciliationCsv("初期リーグ", dayBefore, before.members).bytes

            val newPoints = PlacementPoints(60, 10, -20, -30)
            db.execute("CREATE TRIGGER reject_new_version BEFORE INSERT ON rule_versions BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(RuleWriteResult.FAILED, repository.writeRule("r", "r2", first, input.copy(name = "失敗", points = newPoints)))
            assertEquals(first, repository.currentRule())
            assertEquals(RuleWriteResult.FAILED, repository.writeRule("uncommitted-rule", "uncommitted-version", null, input.copy(name = "未確定")))
            assertEquals(7, db.count("rules"))
            db.execute("DROP TRIGGER reject_new_version")

            assertEquals(RuleWriteResult.SAVED, repository.writeRule("r", "r2", first, input.copy(points = newPoints, label = " 2027年度 ")))
            assertEquals(RuleWriteResult.STALE, repository.writeRule("r", "stale", first, input.copy(name = "競合")))
            assertEquals("r2", repository.currentRule().id)
            assertEquals("r2", repository.currentRule("other").id)
            assertEquals(first, repository.history(INITIAL_LEAGUE_ID).single().rule)
            val after = repository.standingsSource(INITIAL_LEAGUE_ID)
            assertEquals(calculateLeagueStandings(before), calculateLeagueStandings(after))
            val dayAfter = buildMatchHistory(after.matches, TimeZone.UTC).single()
            assertTrue(csvBefore.contentEquals(buildReconciliationCsv("初期リーグ", dayAfter, after.members).bytes))
            match
        }
        withDatabase { _, repository ->
            val latest = repository.currentRule()
            assertEquals("2027年度", latest.label)
            assertEquals(2, latest.number)
            val correction = MatchCorrection(original, original.seats, ruleId = latest.id)
            // Model the caller losing the successful response before looking up the same request.
            assertEquals(CorrectionResult.SAVED, repository.correct(correction))
            val rename = RuleInput("流王戦リーグ", latest.calculation, latest.points, "")
            assertEquals(RuleWriteResult.SAVED, repository.writeRule("r", "unused-version", latest, rename))
            assertEquals(CorrectionResult.SAVED, repository.reconcileCorrection(correction))
            val saved = repository.history(INITIAL_LEAGUE_ID).single().rule
            assertEquals(latest.copy(name = rename.name), saved)
            assertEquals(listOf("r1", "r2"), repository.rules().filter { it.ruleId == "r" }.map { it.id })
        }
    }

    suspend fun switchesBetweenOrdinaryCalculationsAndRejectsPresetOnlyEdits() {
        val points = PlacementPoints(30, 10, -10, -30)
        val input = RuleInput("ユーザールール", tableDepositCalculation, points, "")
        withDatabase { _, repository ->
            assertEquals(RuleWriteResult.SAVED, repository.writeRule("user", "user-v1", null, input))
            val first = assertNotNull(repository.ruleVersion("user-v1"))
            assertEquals(tableDepositCalculation, first.calculation)
            val wrc = assertNotNull(repository.ruleVersion(WRC_RULE_ID))
            assertEquals(RuleWriteResult.FAILED, repository.writeRule(
                "user", "forbidden-wrc", first, input.copy(name = "失敗", calculation = wrc.calculation),
            ))
            assertEquals(listOf(first), repository.rules().filter { it.ruleId == "user" })

            val switched = input.copy(calculation = tableSettledCalculation)
            assertEquals(RuleWriteResult.SAVED, repository.writeRule("user", "user-v2", first, switched))
            val second = assertNotNull(repository.ruleVersion("user-v2"))
            assertEquals(tableSettledCalculation, second.calculation)
            val mLeague = assertNotNull(repository.ruleVersion(M_LEAGUE_V2_ID))
            assertEquals(RuleWriteResult.FAILED, repository.writeRule(
                "user", "forbidden-m-league", second, switched.copy(name = "失敗", calculation = mLeague.calculation),
            ))
            assertEquals(listOf(first, second), repository.rules().filter { it.ruleId == "user" })
            assertEquals(RuleWriteResult.SAVED, repository.writeRule("user", "user-v3", second, input))
        }
        withDatabase { _, repository ->
            val versions = repository.rules().filter { it.ruleId == "user" }
            assertEquals(listOf("user-v1", "user-v2", "user-v3"), versions.map { it.id })
            assertEquals(listOf(tableDepositCalculation, tableSettledCalculation, tableDepositCalculation), versions.map { it.calculation })
            assertTrue(versions.all { it.points == points && it.name == input.name })
        }
    }

    suspend fun copiesPresetOnlyWhenSavedThroughRuleManagement() {
        val (original, preset) = withDatabase { _, repository ->
            val state = ChronicleState(repository, { kotlin.uuid.Uuid.random().toString() }, { 1L })
            state.loadLeagues()
            val preset = state.rules.single { it.id == M_LEAGUE_V2_ID }
            state.openRuleManagement()
            val manager = state.ruleManagement
            manager.showRule(preset.ruleId)
            manager.edit(preset)
            manager.dismissCopy()
            assertEquals(expectedPresetVersionIds, repository.rules().map { it.id })
            manager.edit(preset)
            manager.copyRule()
            val draft = assertNotNull(manager.editor)
            assertEquals("Mリーグのコピー", draft.name)
            assertEquals(listOf("50", "10", "-10", "-30"), draft.points)
            state.back()
            assertEquals(expectedPresetVersionIds, repository.rules().map { it.id })

            manager.edit(preset)
            manager.copyRule()
            val copy = assertNotNull(manager.editor)
            copy.updatePoint(3, "-40")
            manager.save()
            val registered = state.rules.single { it.name == copy.name }
            assertTrue(!registered.preset)
            assertEquals(1, registered.number)
            assertEquals(-40, registered.points.fourth)
            assertEquals(preset.calculation, registered.calculation)
            val rejectedInput = RuleInput(registered.name, preset.calculation, registered.points, "")
            assertEquals(RuleWriteResult.FAILED, repository.writeRule("blocked", "blocked-v1", null, rejectedInput))
            for (sourceId in listOf("missing", registered.id)) {
                assertEquals(RuleWriteResult.FAILED, repository.writeRule(
                    "blocked", "blocked-v1", null, rejectedInput.copy(copySourceVersionId = sourceId),
                ))
            }
            assertEquals(RuleWriteResult.FAILED, repository.writeRule(
                registered.ruleId, "blocked-v2", registered, rejectedInput.copy(calculation = tableSettledCalculation),
            ))
            val edited = rejectedInput.copy(points = registered.points.copy(fourth = -41))
            assertEquals(RuleWriteResult.SAVED, repository.writeRule(registered.ruleId, "m-copy-v2", registered, edited))
            assertEquals(preset, repository.currentRule())
            registered to preset
        }
        withDatabase { _, repository ->
            val latest = assertNotNull(repository.ruleVersion("m-copy-v2"))
            assertEquals(original, repository.ruleVersion(original.id))
            assertEquals(preset, repository.ruleVersion(preset.id))
            assertEquals(preset.calculation, latest.calculation)
            assertEquals(-41, latest.points.fourth)
            val scores = RawScores(10_700, 29_100, 29_100, 29_100)
            assertEquals(2, latest.calculation.restoreDeposits(scores))
            val result = assertIs<MatchResult.Success>(calculateMatchResults(scores, latest.points, latest.calculation, 2))
            assertEquals(listOf(10_700L, 29_900L, 29_700L, 29_700L), result.players.map { it.score })
            assertEquals(listOf(4, 1, 1, 1), result.players.map { it.place })
            assertEquals(listOf(-603L, 166L, 164L, 163L), result.players.map { it.pointsInTenths })
        }
    }

    suspend fun addsMLeagueVersionTwoWithoutChangingExistingPinnedVersions() {
        val correctedScores = listOf(21_100, 49_000, -1_100, 31_000)
        val savedRule = withDatabase { _, repository ->
            val roster = registerPlayers(repository)
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, INITIAL_RULE_ID))
            assertEquals(SaveResult.SAVED, repository.save(match("before-preset-update", roster)))
            repository.currentRule()
        }
        recreateLegacyDatabase(path, 6)
        withDatabase { _, repository ->
            assertEquals(savedRule, repository.currentRule())
            assertEquals(savedRule, repository.history(INITIAL_LEAGUE_ID).single().rule)
            val revised = repository.rules().single { it.id == M_LEAGUE_V2_ID }
            assertEquals(INITIAL_RULE_ID, revised.ruleId)
            assertEquals(2, revised.number)
            assertEquals(savedRule.points, revised.points)
            assertEquals(RuleWriteResult.STALE, repository.writeRule(revised.ruleId, "unused", revised,
                RuleInput("改名不可", tableSettledCalculation, revised.points, "")))
            val state = ChronicleState(repository, { "match" }, { 1L })
            state.loadLeagues()
            state.openLeague(INITIAL_LEAGUE_ID)
            state.showScores()
            assertEquals(savedRule, state.appliedRule)
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, revised.id))
            assertEquals(savedRule, state.appliedRule)
            state.back()
            state.showScores()
            assertEquals(revised, state.appliedRule)

            val old = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(savedRule, old.rule)
            val history = buildMatchHistory(listOf(old), TimeZone.UTC).single().matches.single()
            val correction = MatchCorrectionState(history, repository.players(), TimeZone.UTC)
            assertEquals(savedRule, correction.rule)
            assertNull(correction.depositText)
            correction.fields.forEachIndexed { index, field ->
                field.setTextAndPlaceCursorAtEnd(correctedScores[index].toString())
            }
            correction.confirm()
            assertTrue(correction.canSave)
            val request = correction.request()
            assertEquals(savedRule.id, request.ruleId)
            assertEquals(CorrectionResult.SAVED, repository.correct(request))
        }
        withDatabase { _, repository ->
            assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            val corrected = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(savedRule, corrected.rule)
            assertEquals(correctedScores, corrected.toMatchRecord().seats.map { it.score })
            val result = buildMatchHistory(listOf(corrected), TimeZone.UTC).single().matches.single()
            assertEquals(listOf("-18.9 pt", "+69.0 pt", "-61.1 pt", "+11.0 pt"), result.rows.map { it.points })
        }
    }

    suspend fun migratesTheVersionOneRecordsWithoutChangingTheirHistory() {
        val expected = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true))
            assertTrue(repository.addMembers("other", roster.map { it.id }.toSet()))
            val time = Instant.parse("2026-12-06T14:59:00Z").toEpochMilliseconds()
            val first = match("before-midnight", roster).copy(savedAtMillis = time, playedAtMillis = time)
            val second = first.copy(id = "after-midnight", savedAtMillis = time + 120_000L, playedAtMillis = time + 120_000L)
            val other = match("other-match", roster).copy(leagueId = "other")
            for (record in listOf(first, second, other)) assertEquals(SaveResult.SAVED, repository.save(record))
            assertEquals(12, db.count("match_seats"))
            listOf(INITIAL_LEAGUE_ID, "other").associateWith { repository.standingsSource(it) }
        }
        recreateLegacyDatabase(path, 1)
        withDatabase { db, repository ->
            for ((leagueId, source) in expected) {
                val restored = repository.standingsSource(leagueId)
                assertEquals(source.members, restored.members)
                assertEquals(source.matches.associateBy { it.id }, restored.matches.associateBy { it.id })
                assertEquals(calculateLeagueStandings(source), calculateLeagueStandings(restored))
            }
            assertEquals(3, db.count("matches"))
            assertEquals(12, db.count("match_seats"))
            assertEquals(expectedPresetVersionIds, repository.rules().map { it.id })
            assertEquals(INITIAL_RULE_ID, repository.currentRule().id)
            assertEquals(INITIAL_RULE_ID, repository.currentRule("other").id)
        }
        checkDefaultRuleWritesAfterReopening(INITIAL_RULE_ID)
    }

    suspend fun migratesVersionTwoThenPreservesMixedRuleResults() {
        val original = withDatabase { _, repository ->
            val roster = registerPlayers(repository)
            val record = match("version-two", roster).copy(playedAtMillis = -60_000L)
            assertEquals(SaveResult.SAVED, repository.save(record))
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true))
            record
        }
        recreateLegacyDatabase(path, 2)
        withDatabase { _, repository ->
            assertEquals(expectedPresetVersionIds, repository.rules().map { it.id })
            assertEquals(INITIAL_RULE_ID, repository.currentRule().id)
            assertEquals(SaveResult.SAVED, repository.reconcile(original))
        }
        checkDefaultRuleWritesAfterReopening(INITIAL_RULE_ID)

        withDatabase { _, repository ->
            val scores = listOf(45_000, 34_000, 27_000, 13_000)
            val saikouisen = original.copy(
                id = "saikouisen",
                ruleId = SAIKOUISEN_RULE_ID,
                seats = original.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) },
            )
            assertEquals(SaveResult.MISSING, repository.reconcile(saikouisen))
            assertEquals(SaveResult.SAVED, repository.save(saikouisen))
            assertEquals(SaveResult.SAVED, repository.reconcile(saikouisen))
            val saved = repository.history(INITIAL_LEAGUE_ID).single { it.id == saikouisen.id }
            assertEquals(1, saved.remainingDeposits)
            val correctedSeats = saikouisen.seats.map { if (it.seat == Seat.NORTH) it.copy(score = 12_000) else it }
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(saikouisen, correctedSeats)))
        }
        withDatabase { db, repository ->
            assertEquals(6, db.count("rules"))
            assertEquals(SAIKOUISEN_RULE_ID, repository.currentRule().id)
            assertEquals(INITIAL_RULE_ID, repository.currentRule("other").id)
            assertEquals(SaveResult.SAVED, repository.reconcile(original))
            val source = repository.standingsSource(INITIAL_LEAGUE_ID)
            val corrected = source.matches.single { it.id == "saikouisen" }
            assertEquals(SAIKOUISEN_RULE_ID, corrected.rule.id)
            assertEquals(2, corrected.remainingDeposits)
            val standings = calculateLeagueStandings(source)
            assertEquals(2, standings.matchCount)
            assertEquals(-370L, standings.rows.single { it.player.id == original.seats.last().playerId }.pointsInTenths)
            assertTrue(repository.history("other").isEmpty())
        }
    }

    private suspend fun checkDefaultRuleWritesAfterReopening(expectedInitialVersion: String) {
        val leagueId = "created-with-saikouisen"
        val before = withDatabase { _, repository ->
            val existing = repository.leagues().map { it.id }
            val expected = existing.associateWith { id ->
                repository.currentRule(id).id to repository.standingsSource(id)
            }
            assertEquals(expectedInitialVersion, expected.getValue(INITIAL_LEAGUE_ID).first)
            assertEquals(NameResult.SAVED, repository.writeLeague(leagueId, "Created", create = true, ruleId = SAIKOUISEN_RULE_ID))
            assertEquals(SAIKOUISEN_RULE_ID, repository.currentRule(leagueId).id)
            assertEquals(NameResult.SAVED, repository.writeLeague(leagueId, "Renamed", create = false))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, SAIKOUISEN_RULE_ID))
            expected
        }
        withDatabase { _, repository ->
            assertEquals("Renamed", repository.leagues().single { it.id == leagueId }.name)
            assertEquals(SAIKOUISEN_RULE_ID, repository.currentRule(leagueId).id)
            assertTrue(repository.history(leagueId).isEmpty())
            for ((id, expected) in before) {
                val (previousRule, previousSource) = expected
                val rule = if (id == INITIAL_LEAGUE_ID) SAIKOUISEN_RULE_ID else previousRule
                assertEquals(rule, repository.currentRule(id).id)
                val source = repository.standingsSource(id)
                assertEquals(previousSource.members, source.members)
                assertEquals(previousSource.matches.associateBy { it.id }, source.matches.associateBy { it.id })
                assertEquals(calculateLeagueStandings(previousSource), calculateLeagueStandings(source))
            }
        }
    }

    suspend fun comparesPlayedAtAndRollsBackACombinedCorrection() {
        val original = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val original = match("date-correction", roster).copy(playedAtMillis = -60_000L)
            assertEquals(SaveResult.SAVED, repository.save(original))
            val dateOnly = MatchCorrection(original, original.seats, -120_000L)
            val sameOtherFields = original.copy(playedAtMillis = dateOnly.playedAtMillis)
            assertEquals(SaveResult.CONFLICT, repository.save(sameOtherFields))
            assertEquals(SaveResult.CONFLICT, repository.reconcile(sameOtherFields))
            assertEquals(CorrectionResult.RETRY, repository.reconcileCorrection(dateOnly))

            val combined = MatchCorrection(original, correctedSeats(original), -180_000L)
            db.execute("CREATE TRIGGER reject_north BEFORE INSERT ON match_seats WHEN NEW.seat = 'NORTH' BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(CorrectionResult.RETRY, repository.correct(combined))
            original
        }
        withDatabase { db, repository ->
            assertEquals(SaveResult.SAVED, repository.reconcile(original))
            assertEquals(1, db.count("matches"))
            assertEquals(4, db.count("match_seats"))
            val dateOnly = MatchCorrection(original, original.seats, -120_000L)
            val losingResult = RoomChronicleRepository(db) { error("Commit result lost") }
            assertEquals(CorrectionResult.SAVED, losingResult.correct(dateOnly))
            assertEquals(CorrectionResult.SAVED, repository.reconcileCorrection(dateOnly))
            val thirdDate = dateOnly.copy(playedAtMillis = -180_000L)
            assertEquals(CorrectionResult.CONFLICT, repository.correct(thirdDate))
            assertEquals(CorrectionResult.CONFLICT, repository.reconcileCorrection(thirdDate))
            assertEquals(SaveResult.SAVED, repository.reconcile(original.copy(playedAtMillis = dateOnly.playedAtMillis)))
            val history = repository.history(INITIAL_LEAGUE_ID).single()
            assertEquals(dateOnly.playedAtMillis, history.playedAtMillis)
            assertEquals(original.savedAtMillis, history.savedAtMillis)
        }
    }

    suspend fun roundTrip() {
        val expected = withDatabase { db, repository ->
            assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            assertEquals(expectedPresetVersionIds, repository.rules().map { it.id })
            assertEquals(6, db.count("rules"))
            assertEquals(1, db.count("leagues"))
            db.execute("CREATE TRIGGER reject_member BEFORE INSERT ON league_members BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(NameResult.FAILED, repository.writePlayer(null, "Rollback"))
            assertEquals(emptyList(), repository.players())
            db.execute("DROP TRIGGER reject_member")

            val roster = registerPlayers(repository)
            assertEquals(NameResult.DUPLICATE, repository.writePlayer(null, " A "))
            assertEquals(NameResult.DUPLICATE, repository.writePlayer(roster.first().id, "B"))
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true))
            assertTrue(repository.addMembers("other", roster.map { it.id }.toSet()))
            repository.registerRule("A", "A", PlacementPoints(60, 10, -10, -60))
            assertTrue(repository.updateLeagueRule("other", "A"))

            val state = ChronicleState(repository, { "first" }, { 123L })
            state.loadLeagues()
            state.openLeague("other")
            state.showScores()
            val scores = listOf(20100, 50000, -1100, 31000)
            scores.forEachIndexed { index, score ->
                state.select(index, roster[index].id)
                state.fields[index].edit { append(score.toString()) }
            }
            state.confirm()
            assertEquals("+80.0 pt", state.visibleConfirmation.rows[1].points)
            assertTrue(repository.updateLeagueRule("other", INITIAL_RULE_ID))
            state.save()
            assertEquals(SaveState.SAVED, state.saveState)
            assertEquals(0, repository.history(INITIAL_LEAGUE_ID).size)
            val first = match("first", roster, ruleId = "A").copy(leagueId = "other")
            val second = match("second", roster.drop(1).reversed())
            assertEquals(SaveResult.SAVED, repository.save(second))
            assertEquals(NameResult.SAVED, repository.writePlayer(roster.first().id, "A changed"))
            listOf(first, second)
        }

        withDatabase { db, repository ->
            assertEquals(5, db.count("players"))
            assertEquals(10, db.count("league_members"))
            assertEquals(5, db.chronicle().members(INITIAL_LEAGUE_ID, repository.players().map { it.id }).size)
            assertEquals("A changed", repository.players().first().name)
            assertEquals(2, db.count("matches"))
            assertEquals(8, db.count("match_seats"))
            expected.forEach { assertEquals(SaveResult.SAVED, repository.reconcile(it)) }
            assertEquals("A", assertNotNull(db.chronicle().match("first")).ruleId)
            val points = db.useReaderConnection { connection ->
                connection.usePrepared("SELECT first, second, third, fourth FROM rule_versions WHERE id = 'A'") {
                    check(it.step())
                    PlacementPoints(it.getInt(0), it.getInt(1), it.getInt(2), it.getInt(3))
                }
            }
            val savedSeats = db.chronicle().seats("first").associateBy { it.seat }
            val seats = Seat.entries.map { savedSeats.getValue(it.name) }
            val names = repository.players().associate { it.id to it.name }
            val recalculated = confirmValidScores(seats.map { it.score }, seats.map { it.playerId }, names, points)
            assertEquals("+80.0 pt", recalculated.rows[1].points)
        }
        checkDefaultRuleWritesAfterReopening(M_LEAGUE_V2_ID)
    }

    suspend fun atomicityAndParallelSaves() {
        val saved = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val original = match("first", roster)
            assertEquals(SaveResult.SAVED, repository.save(original))
            assertEquals(SaveResult.SAVED, repository.save(original.copy(id = "identical-input")))
            db.execute("CREATE TRIGGER reject_north BEFORE INSERT ON match_seats WHEN NEW.seat = 'NORTH' BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(SaveResult.MISSING, repository.save(original.copy(id = "interrupted")))
            assertNull(db.chronicle().match("interrupted"))
            assertEquals(0, db.chronicle().seats("interrupted").size)
            db.execute("DROP TRIGGER reject_north")

            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true))
            db.execute("INSERT INTO players (id, name) VALUES ('unaffiliated', 'Unaffiliated')")
            val invalid = original.copy(id = "invalid")
            val seats = invalid.seats
            val invalidRecords = listOf(
                invalid.copy(leagueId = "other"),
                invalid.copy(seats = seats.dropLast(1) + seats.last().copy(playerId = "unaffiliated")),
                invalid.copy(seats = seats.dropLast(1)),
                invalid.copy(seats = seats.dropLast(1) + seats.last().copy(seat = Seat.EAST)),
                invalid.copy(seats = seats.dropLast(1) + seats.last().copy(playerId = seats.first().playerId)),
            )
            invalidRecords.forEach { assertEquals(SaveResult.MISSING, repository.save(it)) }

            val same = original.copy(id = "parallel-same")
            val sameResults = coroutineScope {
                val left = async { repository.save(same) }
                val right = async { repository.save(same) }
                listOf(left.await(), right.await())
            }
            assertEquals(listOf(SaveResult.SAVED, SaveResult.SAVED), sameResults)
            val left = original.copy(id = "parallel-different")
            val right = left.copy(seats = left.seats.reversed().mapIndexed { index, seat -> seat.copy(seat = Seat.entries[index]) })
            val results = coroutineScope {
                val a = async { repository.save(left) }
                val b = async { repository.save(right) }
                listOf(a.await(), b.await())
            }
            assertEquals(setOf(SaveResult.SAVED, SaveResult.CONFLICT), results.toSet())
            val winner = if (results.first() == SaveResult.SAVED) left else right
            val loser = if (winner == left) right else left
            assertEquals(SaveResult.CONFLICT, repository.save(loser))
            listOf(original, same, winner)
        }

        withDatabase { db, repository ->
            saved.forEach { assertEquals(SaveResult.SAVED, repository.reconcile(it)) }
            assertEquals(4, db.count("matches"))
            assertEquals(16, db.count("match_seats"))
            assertNull(db.chronicle().match("interrupted"))
            assertNull(db.chronicle().match("invalid"))
        }
    }

    suspend fun matchesForHistory() {
        val expected = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val first = match("first", roster).copy(
                savedAtMillis = Instant.parse("2026-11-28T14:59:00Z").toEpochMilliseconds(),
            )
            val second = match("second", roster.drop(1).reversed()).copy(
                savedAtMillis = Instant.parse("2026-11-28T15:01:00Z").toEpochMilliseconds(),
            )
            assertEquals(SaveResult.SAVED, repository.save(first))
            assertEquals(SaveResult.SAVED, repository.save(second))
            repository.registerRule("new", "New", PlacementPoints(60, 10, -10, -60))
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "new"))
            assertEquals(NameResult.SAVED, repository.writePlayer(roster.first().id, "A changed"))
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true, ruleId = "new"))
            roster.forEach { db.chronicle().insertMember(LeagueMemberEntity("other", it.id)) }
            db.chronicle().insertMatch(MatchEntity("other-match", second.savedAtMillis, "other", "new"))
            db.chronicle().insertSeats(second.seats.map { SeatEntity("other-match", it.seat.name, it.playerId, it.score) })
            listOf(first, second)
        }

        withDatabase { _, repository ->
            assertEquals("new", repository.currentRule().id)
            val loaded = repository.history(INITIAL_LEAGUE_ID).associateBy { it.id }
            assertEquals(setOf("first", "second"), loaded.keys)
            val names = repository.players().associateBy { it.id }
            for (match in expected) {
                val saved = loaded.getValue(match.id)
                assertEquals(match.savedAtMillis, saved.savedAtMillis)
                assertEquals(
                    MatchRule(INITIAL_RULE_ID, tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "Mリーグ", preset = true),
                    saved.rule,
                )
                assertEquals(
                    match.seats.map { SavedMatchSeat(it.seat, names.getValue(it.playerId), it.score) },
                    saved.seats.sortedBy { it.seat },
                )
            }
            assertEquals("A changed", loaded.getValue("first").seats.single { it.seat == Seat.EAST }.player.name)
            assertEquals("other-match", repository.history("other").single().id)
        }
    }

    suspend fun standingsUseEachSavedRuleAndOnlyTheRequestedLeague() {
        val roster = withDatabase { _, repository ->
            val players = registerPlayers(repository)
            val first = match("first", players).let { record ->
                record.copy(seats = record.seats.mapIndexed { index, seat ->
                    seat.copy(score = listOf(35000, 40000, 15000, 10000)[index])
                })
            }
            assertEquals(SaveResult.SAVED, repository.save(first))
            repository.registerRule("new", "New")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "new"))
            val second = first.copy(
                id = "second", savedAtMillis = first.savedAtMillis + 86_400_000L, ruleId = "new",
                seats = first.seats.mapIndexed { index, seat ->
                    seat.copy(score = listOf(30000, 45000, 15000, 10000)[index])
                },
            )
            assertEquals(SaveResult.SAVED, repository.save(second))
            val corrected = first.seats.mapIndexed { index, seat ->
                seat.copy(score = listOf(45000, 30000, 15000, 10000)[index])
            }
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(first, corrected)))
            assertEquals(NameResult.SAVED, repository.writePlayer(players.first().id, "A changed"))

            assertEquals(NameResult.SAVED, repository.writeLeague("other", " Other ", create = true))
            assertEquals(NameResult.EMPTY, repository.writeLeague("third", " ", create = true))
            assertEquals(NameResult.DUPLICATE, repository.writeLeague("third", "Other", create = true))
            assertEquals(NameResult.DUPLICATE, repository.writeLeague(INITIAL_LEAGUE_ID, "Other", create = false))
            assertEquals(NameResult.EMPTY, repository.writeLeague("other", " ", create = false))
            assertEquals(NameResult.SAVED, repository.writeLeague("other", " Other ", create = false))
            assertEquals(INITIAL_RULE_ID, repository.currentRule("other").id)
            assertTrue(repository.updateLeagueRule("other", "new"))
            assertTrue(repository.addMembers("other", players.drop(1).take(3).map { it.id }.toSet()))
            assertEquals(NameResult.SAVED, repository.writePlayer(null, "Guest", "other"))
            val guest = repository.leaguePlayers("other").single { it.name == "Guest" }
            val otherSeats = second.seats.map { if (it.seat == Seat.EAST) it.copy(playerId = guest.id) else it }
            val other = second.copy(id = "other-match", leagueId = "other", seats = otherSeats)
            assertEquals(SaveResult.SAVED, repository.save(other))
            val nonMemberSeats = otherSeats.toMutableList().apply { this[0] = this[0].copy(playerId = players.first().id) }
            assertEquals(SaveResult.MISSING, repository.save(other.copy(id = "invalid-other", seats = nonMemberSeats)))
            assertEquals(CorrectionResult.RETRY, repository.correct(MatchCorrection(other, nonMemberSeats)))
            assertEquals(SaveResult.SAVED, repository.reconcile(other))
            assertEquals(SaveResult.CONFLICT, repository.reconcile(other.copy(leagueId = INITIAL_LEAGUE_ID)))
            assertEquals(
                CorrectionResult.CONFLICT,
                repository.reconcileCorrection(MatchCorrection(other.copy(leagueId = INITIAL_LEAGUE_ID), otherSeats)),
            )
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(other, correctedSeats(other))))
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Second", create = false))
            players
        }

        withDatabase { _, repository ->
            assertEquals(listOf(INITIAL_LEAGUE_ID, "other"), repository.leagues().map { it.id })
            assertEquals(LeagueSummary("other", "Second", 4, 1), repository.leagues().last())
            assertEquals(roster.drop(1).take(3).map { it.id }, repository.leaguePlayers("other").dropLast(1).map { it.id })
            val correctedOther = repository.history("other").single()
            val otherRoster = repository.leaguePlayers("other")
            assertEquals("other", correctedOther.leagueId)
            assertEquals("other-match", correctedOther.id)
            assertEquals("new", correctedOther.rule.id)
            assertEquals(
                listOf(
                    Triple(Seat.EAST, otherRoster[0].id, 45000),
                    Triple(Seat.SOUTH, otherRoster[3].id, 30000),
                    Triple(Seat.WEST, otherRoster[1].id, 15000),
                    Triple(Seat.NORTH, otherRoster[2].id, 10000),
                ),
                correctedOther.seats.sortedBy { it.seat }.map { Triple(it.seat, it.player.id, it.score) },
            )
            val otherStandings = calculateLeagueStandings(repository.standingsSource("other"))
            assertEquals(1, otherStandings.matchCount)
            assertEquals(listOf(otherRoster[0].id, otherRoster[3].id, otherRoster[1].id, otherRoster[2].id),
                otherStandings.rows.map { it.player.id })
            assertEquals(listOf(1, 2, 3, 4), otherStandings.rows.map { it.place })
            assertEquals(List(4) { 1 }, otherStandings.rows.map { it.appearances })
            assertEquals(listOf(750L, 0L, -250L, -500L), otherStandings.rows.map { it.pointsInTenths })
            val source = repository.standingsSource(INITIAL_LEAGUE_ID)
            assertEquals(roster.map { it.id }, source.members.map { it.id })
            assertEquals(setOf("first", "second"), source.matches.map { it.id }.toSet())
            val first = source.matches.single { it.id == "first" }
            assertEquals(INITIAL_RULE_ID, first.rule.id)
            assertEquals(listOf(45000, 30000, 15000, 10000), first.seats.sortedBy { it.seat }.map { it.score })
            val standings = calculateLeagueStandings(source)
            assertEquals(2, standings.matchCount)
            assertEquals(listOf(850L, 650L, 0L, -500L, -1000L), standings.rows.map { it.pointsInTenths })
            val east = standings.rows.single { it.player.id == roster.first().id }
            assertEquals("A changed", east.player.name)
            assertEquals(2, east.appearances)
            assertEquals(650L, east.pointsInTenths)
        }
    }

    suspend fun correctingASeatTransfersItsPointsAndAppearanceAfterReopening() {
        val roster = withDatabase { _, repository ->
            val players = registerPlayers(repository)
            val first = match("first", players)
            assertEquals(SaveResult.SAVED, repository.save(first))
            val before = calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID))
            assertEquals(1, before.rows.single { it.player.id == players[0].id }.appearances)
            assertEquals(0, before.rows.single { it.player.id == players[4].id }.appearances)
            val updated = first.seats.map { if (it.seat == Seat.EAST) it.copy(playerId = players[4].id) else it }
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(first, updated)))
            players
        }

        withDatabase { _, repository ->
            val standings = calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID))
            assertEquals(1, standings.matchCount)
            val former = standings.rows.single { it.player.id == roster[0].id }
            val replacement = standings.rows.single { it.player.id == roster[4].id }
            assertEquals(0, former.appearances)
            assertEquals(0L, former.pointsInTenths)
            assertEquals(1, replacement.appearances)
            assertEquals(-199L, replacement.pointsInTenths)
        }
    }

    suspend fun correctionRoundTripAndConcurrentUpdates() {
        val expected = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val original = match("corrected", roster)
            val other = match("untouched", roster)
            assertEquals(SaveResult.SAVED, repository.save(original))
            assertEquals(SaveResult.SAVED, repository.save(other))
            repository.registerRule("new", "New")
            assertTrue(repository.updateLeagueRule(INITIAL_LEAGUE_ID, "new"))

            val changed = correctedSeats(original)
            val first = MatchCorrection(original, changed)
            val second = MatchCorrection(original, changed.mapIndexed { index, seat ->
                seat.copy(score = listOf(46000, 29000, 15000, 10000)[index])
            })
            val results = coroutineScope {
                val left = async { repository.correct(first) }
                val right = async { repository.correct(second) }
                listOf(left.await(), right.await())
            }
            assertEquals(1, results.count { it == CorrectionResult.SAVED })
            assertEquals(1, results.count { it == CorrectionResult.CONFLICT })
            val winner = if (results.first() == CorrectionResult.SAVED) first else second
            val loser = if (winner == first) second else first
            assertEquals(CorrectionResult.CONFLICT, repository.reconcileCorrection(loser))
            assertEquals(CorrectionResult.CONFLICT, repository.correct(winner))
            assertEquals(CorrectionResult.CONFLICT, repository.reconcileCorrection(first.copy(original = original.copy(id = "absent"))))
            listOf(original.copy(seats = winner.seats), other)
        }
        withDatabase { _, repository ->
            assertEquals("new", repository.currentRule().id)
            val history = repository.history(INITIAL_LEAGUE_ID)
            assertEquals(expected.map { it.id }.toSet(), history.map { it.id }.toSet())
            for (record in expected) {
                assertEquals(SaveResult.SAVED, repository.reconcile(record))
                val saved = history.single { it.id == record.id }
                assertEquals(INITIAL_RULE_ID, saved.rule.id)
                assertEquals(PlacementPoints(50, 10, -10, -30), saved.rule.points)
            }
        }
    }

    suspend fun correctionReconcilesBeforeAndAfterCommit() {
        val (original, untouched) = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            val scores = listOf(26000, 34000, 27000, 13000)
            val original = match("corrected", roster).let { record ->
                record.copy(seats = record.seats.mapIndexed { index, seat -> seat.copy(score = scores[index]) })
            }
            val untouched = original.copy(id = "untouched")
            for (record in listOf(original, untouched)) assertEquals(SaveResult.SAVED, repository.save(record))
            db.execute("CREATE TRIGGER reject_north BEFORE INSERT ON match_seats WHEN NEW.seat = 'NORTH' BEGIN SELECT RAISE(ABORT, 'test'); END")
            original to untouched
        }
        val correction = MatchCorrection(
            original = original,
            seats = original.seats.map { if (it.seat == Seat.EAST) it.copy(score = 45000) else it },
            playedAtMillis = original.playedAtMillis - 60_000L,
            ruleId = SAIKOUISEN_RULE_ID,
        )
        withDatabase { _, repository ->
            assertEquals(CorrectionResult.RETRY, repository.correct(correction))
        }
        withDatabase { db, repository ->
            assertEquals(SaveResult.SAVED, repository.reconcile(original))
            assertEquals(CorrectionResult.RETRY, repository.reconcileCorrection(correction))
            db.execute("DROP TRIGGER reject_north")
            var commitObserved = false
            val losingResult = RoomChronicleRepository(db) {
                commitObserved = true
                error("Commit result lost")
            }
            assertEquals(CorrectionResult.SAVED, losingResult.correct(correction))
            assertTrue(commitObserved)
        }
        withDatabase { db, repository ->
            assertEquals(CorrectionResult.SAVED, repository.reconcileCorrection(correction))
            val matches = repository.history(INITIAL_LEAGUE_ID).associateBy { it.id }
            assertEquals(setOf(original.id, untouched.id), matches.keys)
            assertEquals(2, db.count("matches"))
            assertEquals(8, db.count("match_seats"))
            val saved = matches.getValue(original.id)
            assertEquals(INITIAL_LEAGUE_ID, saved.leagueId)
            assertEquals(original.savedAtMillis, saved.savedAtMillis)
            assertEquals(correction.playedAtMillis, saved.playedAtMillis)
            assertEquals(SAIKOUISEN_RULE_ID, saved.rule.id)
            assertEquals(correction.seats, saved.seats.sortedBy { it.seat }.map { SeatScore(it.seat, it.player.id, it.score) })
            assertEquals(1, saved.remainingDeposits)
            assertEquals(SaveResult.SAVED, repository.reconcile(untouched))
            assertEquals(M_LEAGUE_V2_ID, repository.currentRule().id)
            val standings = calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID))
            val pointsByPlayer = standings.rows.associate { it.player.id to it.pointsInTenths }
            assertEquals(2, standings.matchCount)
            assertEquals(listOf(310L, 680L, -60L, -940L), original.seats.map { pointsByPlayer.getValue(it.playerId) })
        }
    }

    suspend fun correctsTheRuleAloneAndDetectsAThirdRuleAsAConflict() {
        val original = withDatabase { _, repository ->
            val original = match("rule-only", registerPlayers(repository))
            assertEquals(SaveResult.SAVED, repository.save(original))
            repository.registerRule("new", "New")
            assertEquals(CorrectionResult.SAVED, repository.correct(MatchCorrection(original, original.seats, ruleId = "new")))
            original
        }
        withDatabase { _, repository ->
            val updated = original.copy(ruleId = "new")
            assertEquals(SaveResult.SAVED, repository.reconcile(updated))
            val history = buildMatchHistory(repository.history(INITIAL_LEAGUE_ID), TimeZone.UTC)
            assertEquals("+80.0 pt", history.single().matches.single().rows[1].points)
            val stale = MatchCorrection(original, original.seats, ruleId = SAIKOUISEN_RULE_ID)
            assertEquals(CorrectionResult.CONFLICT, repository.correct(stale))
            assertEquals(CorrectionResult.CONFLICT, repository.reconcileCorrection(stale))
            assertEquals(SaveResult.SAVED, repository.reconcile(updated))
        }
    }

    suspend fun deletesOnlyTheRequestedDuplicateAndUpdatesLeagueCounts() {
        val remaining = withDatabase { db, repository ->
            val roster = registerPlayers(repository)
            assertEquals(NameResult.SAVED, repository.writeLeague("other", "Other", create = true))
            assertTrue(repository.addMembers("other", roster.map { it.id }.toSet()))
            val original = match("original", roster)
            val duplicate = original.copy(id = "duplicate")
            val other = original.copy(id = "other-match", leagueId = "other")
            for (record in listOf(original, duplicate, other)) assertEquals(SaveResult.SAVED, repository.save(record))
            assertEquals(DeletionResult.CONFLICT, repository.deleteMatch(original.copy(leagueId = "other")))
            assertEquals(3, db.count("matches"))
            assertEquals(DeletionResult.DELETED, repository.deleteMatch(duplicate))
            assertEquals(DeletionResult.MISSING, repository.deleteMatch(duplicate))
            original to other
        }
        withDatabase { db, repository ->
            val (original, other) = remaining
            assertEquals(2, db.count("matches"))
            assertEquals(8, db.count("match_seats"))
            for (record in listOf(original, other)) {
                assertEquals(SaveResult.SAVED, repository.reconcile(record))
                val source = repository.standingsSource(record.leagueId)
                assertEquals(record.id, source.matches.single().id)
                assertEquals(1, calculateLeagueStandings(source).matchCount)
            }
            assertEquals(mapOf(INITIAL_LEAGUE_ID to 1, "other" to 1), repository.leagues().associate { it.id to it.matchCount })
        }
    }

    suspend fun refusesDeletionAfterAnySingleFieldOfTheConfirmedRecordChanges() {
        val revised = withDatabase { _, repository ->
            val roster = registerPlayers(repository)
            repository.registerRule("new", "New")
            val date = match("date", roster)
            val scores = match("scores", roster)
            val rule = match("rule", roster)
            val corrections = listOf(
                MatchCorrection(date, date.seats, playedAtMillis = date.playedAtMillis + 60_000L),
                MatchCorrection(scores, scores.seats.mapIndexed { index, seat ->
                    seat.copy(score = listOf(22100, 48000, -1100, 31000)[index])
                }),
                MatchCorrection(rule, rule.seats, ruleId = "new"),
            )
            for (correction in corrections) {
                val record = correction.original
                assertEquals(SaveResult.SAVED, repository.save(record))
                assertEquals(CorrectionResult.SAVED, repository.correct(correction))
                assertEquals(DeletionResult.CONFLICT, repository.deleteMatch(record))
                assertEquals(DeletionResult.CONFLICT, repository.reconcileDeletion(record))
            }
            corrections.map { it.original.copy(seats = it.seats, playedAtMillis = it.playedAtMillis, ruleId = it.ruleId) }
        }
        withDatabase { db, repository ->
            assertEquals(3, db.count("matches"))
            assertEquals(12, db.count("match_seats"))
            for (record in revised) assertEquals(SaveResult.SAVED, repository.reconcile(record))
        }
    }

    suspend fun rollsBackDeletionAndRecognizesACommitWhenItsResultIsLost() {
        val original = withDatabase { db, repository ->
            val record = match("target", registerPlayers(repository))
            assertEquals(SaveResult.SAVED, repository.save(record))
            db.execute("CREATE TRIGGER reject_match_delete BEFORE DELETE ON matches BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(DeletionResult.RETRY, repository.deleteMatch(record))
            record
        }
        withDatabase { db, repository ->
            assertEquals(SaveResult.SAVED, repository.reconcile(original))
            assertEquals(DeletionResult.RETRY, repository.reconcileDeletion(original))
            assertEquals(0, db.count("deleted_matches"))
            db.execute("DROP TRIGGER reject_match_delete")
            var commitObserved = false
            val losingResult = RoomChronicleRepository(db, afterDeletionCommit = {
                commitObserved = true
                error("Commit result lost")
            })
            assertEquals(DeletionResult.DELETED, losingResult.deleteMatch(original))
            assertTrue(commitObserved)
        }
        withDatabase { db, repository ->
            assertEquals(DeletionResult.DELETED, repository.reconcileDeletion(original))
            assertEquals(SaveResult.DELETED, repository.reconcile(original))
            assertEquals(SaveResult.DELETED, repository.save(original))
            assertEquals(SaveResult.DELETED, repository.save(original.copy(playedAtMillis = original.playedAtMillis + 1)))
            assertEquals(0, db.count("matches"))
            assertEquals(0, db.count("match_seats"))
            assertEquals(0, repository.leagues().single().matchCount)
            assertEquals(0, calculateLeagueStandings(repository.standingsSource(INITIAL_LEAGUE_ID)).matchCount)

            val newRecord = original.copy(id = "never-saved")
            assertEquals(SaveResult.MISSING, repository.reconcile(newRecord))
            assertEquals(SaveResult.SAVED, repository.save(newRecord))
        }
    }

    private fun correctedSeats(original: MatchRecord): List<SeatScore> {
        val players = listOf(original.seats[1], original.seats[0], original.seats[2], original.seats[3])
        val scores = listOf(45000, 30000, 15000, 10000)
        return Seat.entries.mapIndexed { index, seat -> SeatScore(seat, players[index].playerId, scores[index]) }
    }

    private suspend fun ChronicleRepository.registerRule(
        id: String,
        name: String,
        points: PlacementPoints = PlacementPoints(60, 0, -10, -30),
    ) {
        assertEquals(RuleWriteResult.SAVED, writeRule(id, id, null, RuleInput(name, tableSettledCalculation, points, "")))
    }

    private suspend fun registerPlayers(repository: ChronicleRepository): List<Player> {
        listOf("A", "B", "C", "D", "E").forEach { assertEquals(NameResult.SAVED, repository.writePlayer(null, it)) }
        return repository.players()
    }

    private fun match(id: String, roster: List<Player>, ruleId: String = INITIAL_RULE_ID): MatchRecord {
        val scores = listOf(20100, 50000, -1100, 31000)
        return MatchRecord(
            id, 123L, INITIAL_LEAGUE_ID, ruleId,
            Seat.entries.mapIndexed { index, seat -> SeatScore(seat, roster[index].id, scores[index]) },
        )
    }

    private suspend fun <T> withDatabase(block: suspend (ChronicleDatabase, RoomChronicleRepository) -> T): T {
        val db = open()
        return try {
            block(db, RoomChronicleRepository(db))
        } finally {
            db.close()
        }
    }

    private suspend fun ChronicleDatabase.execute(sql: String) = useWriterConnection { connection ->
        connection.usePrepared(sql) { it.step() }
    }

    private suspend fun ChronicleDatabase.count(table: String): Int = intQuery("SELECT count(*) FROM $table")

    private suspend fun ChronicleDatabase.intQuery(sql: String): Int = useReaderConnection { connection ->
        connection.usePrepared(sql) {
            check(it.step())
            it.getInt(0)
        }
    }
}

// Recreate the old exported schema from a closed fixture database.
internal fun recreateLegacyDatabase(path: String, version: Int) {
    val identityHash = when (version) {
        1 -> "075138fd5885e6f6174f77bedec34ed6"
        2 -> "f49f7e33f81286bcbe00952a476e757a"
        4 -> "0b962ae902faf2c5a1caae3a02baa76c"
        5, 6, 7, 8, 9, 10 -> "c2bd468cae896489c8f52b596e174000"
        else -> error("Unsupported legacy schema version: $version")
    }
    BundledSQLiteDriver().open(path).use { legacy ->
        legacy.execSQL("PRAGMA foreign_keys = OFF")
        legacy.execSQL("BEGIN")
        legacy.execSQL("ALTER TABLE match_seats DROP COLUMN penaltyInTenths")
        if (version < 10) {
            legacy.execSQL("DELETE FROM rule_versions WHERE ruleId = '$expectedNpmId'")
            legacy.execSQL("DELETE FROM rules WHERE id = '$expectedNpmId'")
        }
        if (version < 9) {
            legacy.execSQL("DELETE FROM rule_versions WHERE ruleId = '$expectedRmuId'")
            legacy.execSQL("DELETE FROM rules WHERE id = '$expectedRmuId'")
        }
        if (version < 8) {
            legacy.execSQL("DELETE FROM rule_versions WHERE ruleId = '$expectedMuLeagueId'")
            legacy.execSQL("DELETE FROM rules WHERE id = '$expectedMuLeagueId'")
        }
        if (version < 7) {
            legacy.execSQL(
                "UPDATE leagues SET pinnedVersionId = '$INITIAL_RULE_ID' WHERE pinnedVersionId = '$M_LEAGUE_V2_ID'",
            )
            legacy.execSQL("DELETE FROM rule_versions WHERE id = '$M_LEAGUE_V2_ID'")
        }
        if (version < 6) {
            legacy.execSQL("DELETE FROM rule_versions WHERE ruleId = '$WRC_RULE_ID'")
            legacy.execSQL("DELETE FROM rules WHERE id = '$WRC_RULE_ID'")
        }
        if (version >= 5) {
            legacy.execSQL("UPDATE room_master_table SET identity_hash = '$identityHash' WHERE id = 42")
            legacy.execSQL("PRAGMA user_version = $version")
            legacy.execSQL("COMMIT")
            legacy.prepare("PRAGMA foreign_key_check").use { assertTrue(!it.step()) }
            return
        }
        legacy.execSQL(
            """
            CREATE TABLE legacy_rules (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, calculation TEXT NOT NULL,
                first INTEGER NOT NULL, second INTEGER NOT NULL, third INTEGER NOT NULL, fourth INTEGER NOT NULL
            )
            """,
        )
        legacy.execSQL(
            """
            CREATE TABLE legacy_leagues (
                id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, ruleId TEXT NOT NULL REFERENCES rules(id)
            )
            """,
        )
        legacy.execSQL(
            """
            CREATE TABLE legacy_matches (
                id TEXT NOT NULL PRIMARY KEY, savedAtMillis INTEGER NOT NULL, leagueId TEXT NOT NULL REFERENCES leagues(id),
                ruleId TEXT NOT NULL REFERENCES rules(id), playedAtMillis INTEGER NOT NULL DEFAULT 0
            )
            """,
        )
        legacy.execSQL(
            """
            INSERT INTO legacy_rules SELECT versions.id, rules.name, versions.calculation,
                versions.first, versions.second, versions.third, versions.fourth
            FROM rules JOIN rule_versions versions ON versions.ruleId = rules.id ORDER BY rules.rowid, versions.number
            """,
        )
        legacy.execSQL(
            """
            INSERT INTO legacy_leagues SELECT l.id, l.name, COALESCE(l.pinnedVersionId,
                (SELECT v.id FROM rule_versions v WHERE v.ruleId = l.ruleId ORDER BY v.number DESC LIMIT 1))
            FROM leagues l ORDER BY l.rowid
            """,
        )
        legacy.execSQL("INSERT INTO legacy_matches SELECT id, savedAtMillis, leagueId, ruleId, playedAtMillis FROM matches")
        listOf("matches", "leagues", "rule_versions", "rules").forEach { legacy.execSQL("DROP TABLE $it") }
        listOf("rules", "leagues", "matches").forEach { legacy.execSQL("ALTER TABLE legacy_$it RENAME TO $it") }
        legacy.execSQL("CREATE INDEX index_leagues_ruleId ON leagues(ruleId)")
        legacy.execSQL("CREATE INDEX index_matches_leagueId ON matches(leagueId)")
        legacy.execSQL("CREATE INDEX index_matches_ruleId ON matches(ruleId)")
        if (version < 4) {
            legacy.execSQL("DROP TABLE deleted_matches")
            legacy.execSQL("DELETE FROM rules WHERE id = '$SAIKOUISEN_RULE_ID'")
        }
        if (version == 1) legacy.execSQL("ALTER TABLE matches DROP COLUMN playedAtMillis")
        legacy.execSQL("UPDATE room_master_table SET identity_hash = '$identityHash' WHERE id = 42")
        legacy.execSQL("PRAGMA user_version = $version")
        legacy.execSQL("COMMIT")
        legacy.prepare("PRAGMA foreign_key_check").use { assertTrue(!it.step()) }
    }
}
