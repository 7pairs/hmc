// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

internal class ChroniclePersistenceChecks(private val open: () -> ChronicleDatabase) {
    suspend fun roundTrip() {
        val expected = withDatabase { db, repository ->
            assertEquals(INITIAL_RULE_ID, repository.currentRule().id)
            assertEquals(1, db.count("rules"))
            assertEquals(1, db.count("leagues"))
            db.execute("CREATE TRIGGER reject_member BEFORE INSERT ON league_members BEGIN SELECT RAISE(ABORT, 'test'); END")
            assertEquals(NameResult.FAILED, repository.writePlayer(null, "Rollback"))
            assertEquals(emptyList(), repository.players())
            db.execute("DROP TRIGGER reject_member")

            val roster = registerPlayers(repository)
            assertEquals(NameResult.DUPLICATE, repository.writePlayer(null, " A "))
            assertEquals(NameResult.DUPLICATE, repository.writePlayer(roster.first().id, "B"))
            db.execute("INSERT INTO rules (id, name, calculation, first, second, third, fourth) VALUES ('A', 'A', '$M_LEAGUE_CALCULATION', 60, 10, -10, -60)")
            db.execute("UPDATE leagues SET ruleId = 'A' WHERE id = '$INITIAL_LEAGUE_ID'")

            val state = ChronicleState(repository, { "first" }, { 123L })
            state.loadPlayers()
            val scores = listOf(20100, 50000, -1100, 31000)
            scores.forEachIndexed { index, score ->
                state.select(index, roster[index].id)
                state.fields[index].edit { append(score.toString()) }
            }
            state.confirm()
            assertEquals("+80.0 pt", state.visibleConfirmation.rows[1].points)
            db.execute("UPDATE leagues SET ruleId = '$INITIAL_RULE_ID' WHERE id = '$INITIAL_LEAGUE_ID'")
            state.save()
            assertEquals(SaveState.SAVED, state.saveState)
            val first = match("first", roster, ruleId = "A")
            val second = match("second", roster.drop(1).reversed())
            assertEquals(SaveResult.SAVED, repository.save(second))
            assertEquals(NameResult.SAVED, repository.writePlayer(roster.first().id, "A changed"))
            listOf(first, second)
        }

        withDatabase { db, repository ->
            assertEquals(5, db.count("players"))
            assertEquals(5, db.count("league_members"))
            assertEquals(5, db.chronicle().members(INITIAL_LEAGUE_ID, repository.players().map { it.id }).size)
            assertEquals("A changed", repository.players().first().name)
            assertEquals(2, db.count("matches"))
            assertEquals(8, db.count("match_seats"))
            expected.forEach { assertEquals(SaveResult.SAVED, repository.reconcile(it)) }
            assertEquals("A", assertNotNull(db.chronicle().match("first")).ruleId)
            val points = db.useReaderConnection { connection ->
                connection.usePrepared("SELECT first, second, third, fourth FROM rules WHERE id = 'A'") {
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

            db.execute("INSERT INTO leagues (id, name, ruleId) VALUES ('other', 'Other', '$INITIAL_RULE_ID')")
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
            db.execute("INSERT INTO rules (id, name, calculation, first, second, third, fourth) VALUES ('new', 'New', '$M_LEAGUE_CALCULATION', 60, 10, -10, -60)")
            db.execute("UPDATE leagues SET ruleId = 'new' WHERE id = '$INITIAL_LEAGUE_ID'")
            assertEquals(NameResult.SAVED, repository.writePlayer(roster.first().id, "A changed"))
            db.execute("INSERT INTO leagues (id, name, ruleId) VALUES ('other', 'Other', 'new')")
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
                    MatchRule(INITIAL_RULE_ID, M_LEAGUE_CALCULATION, PlacementPoints(50, 10, -10, -30)),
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
        val roster = withDatabase { db, repository ->
            val players = registerPlayers(repository)
            val first = match("first", players).let { record ->
                record.copy(seats = record.seats.mapIndexed { index, seat ->
                    seat.copy(score = listOf(35000, 40000, 15000, 10000)[index])
                })
            }
            assertEquals(SaveResult.SAVED, repository.save(first))
            db.execute("INSERT INTO rules (id, name, calculation, first, second, third, fourth) VALUES ('new', 'New', '$M_LEAGUE_CALCULATION', 60, 0, -10, -30)")
            db.execute("UPDATE leagues SET ruleId = 'new' WHERE id = '$INITIAL_LEAGUE_ID'")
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

            val dao = db.chronicle()
            db.execute("INSERT INTO leagues (id, name, ruleId) VALUES ('other', 'Other', 'new')")
            dao.insertPlayer(PlayerEntity("guest", "Guest"))
            val otherSeats = second.seats.map { if (it.seat == Seat.EAST) it.copy(playerId = "guest") else it }
            otherSeats.forEach { dao.insertMember(LeagueMemberEntity("other", it.playerId)) }
            dao.insertMatch(MatchEntity("other-match", second.savedAtMillis, "other", "new"))
            dao.insertSeats(otherSeats.map { SeatEntity("other-match", it.seat.name, it.playerId, it.score) })
            players
        }

        withDatabase { _, repository ->
            val source = repository.standingsSource(INITIAL_LEAGUE_ID)
            assertEquals(roster.map { it.id }, source.members.map { it.id })
            assertEquals(setOf("first", "second"), source.matches.map { it.id }.toSet())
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
            db.execute("INSERT INTO rules (id, name, calculation, first, second, third, fourth) VALUES ('new', 'New', '$M_LEAGUE_CALCULATION', 60, 0, -10, -30)")
            db.execute("UPDATE leagues SET ruleId = 'new' WHERE id = '$INITIAL_LEAGUE_ID'")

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

    suspend fun correctionReconcilesBeforeAndAfterCommit() = withDatabase { db, repository ->
        val roster = registerPlayers(repository)
        val original = match("corrected", roster)
        assertEquals(SaveResult.SAVED, repository.save(original))
        val correction = MatchCorrection(original, correctedSeats(original))
        db.execute("CREATE TRIGGER reject_north BEFORE INSERT ON match_seats WHEN NEW.seat = 'NORTH' BEGIN SELECT RAISE(ABORT, 'test'); END")
        assertEquals(CorrectionResult.RETRY, repository.correct(correction))
        assertEquals(SaveResult.SAVED, repository.reconcile(original))
        db.execute("DROP TRIGGER reject_north")
        var commitObserved = false
        val losingResult = RoomChronicleRepository(db) {
            commitObserved = true
            error("Commit result lost")
        }
        assertEquals(CorrectionResult.SAVED, losingResult.correct(correction))
        assertTrue(commitObserved)
        assertEquals(SaveResult.SAVED, repository.reconcile(original.copy(seats = correction.seats)))
    }

    private fun correctedSeats(original: MatchRecord): List<SeatScore> {
        val players = listOf(original.seats[1], original.seats[0], original.seats[2], original.seats[3])
        val scores = listOf(45000, 30000, 15000, 10000)
        return Seat.entries.mapIndexed { index, seat -> SeatScore(seat, players[index].playerId, scores[index]) }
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
