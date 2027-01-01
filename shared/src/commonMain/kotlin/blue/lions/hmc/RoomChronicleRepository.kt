// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.room.deferredTransaction
import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import kotlin.coroutines.cancellation.CancellationException
import kotlin.uuid.Uuid

internal class RoomChronicleRepository(
    private val database: ChronicleDatabase,
    private val afterDeletionCommit: () -> Unit = {},
    private val afterCorrectionCommit: () -> Unit = {},
) : ChronicleRepository {
    private val dao = database.chronicle()

    override suspend fun players(): List<Player> = dao.players().map { Player(it.id, it.name) }

    override suspend fun leagues(): List<LeagueSummary> = dao.leagues()

    override suspend fun leaguePlayers(leagueId: String): List<Player> =
        dao.leaguePlayers(leagueId).map { Player(it.id, it.name) }

    override suspend fun writeLeague(id: String, name: String, create: Boolean, ruleId: String): NameResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return NameResult.EMPTY
        return try {
            database.useWriterConnection { connection ->
                connection.immediateTransaction {
                    if (dao.otherLeagueWithName(id, trimmed) != null) return@immediateTransaction NameResult.DUPLICATE
                    if (create) {
                        val version = dao.ruleVersion(ruleId) ?: return@immediateTransaction NameResult.FAILED
                        dao.insertLeague(LeagueEntity(id, trimmed, version.version.ruleId, version.version.id.takeIf { version.preset }))
                    } else if (dao.renameLeague(id, trimmed) != 1) {
                        return@immediateTransaction NameResult.FAILED
                    }
                    NameResult.SAVED
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            NameResult.FAILED
        }
    }

    override suspend fun addMembers(leagueId: String, playerIds: Set<String>): Boolean = try {
        database.useWriterConnection { connection ->
            connection.immediateTransaction {
                val existing = dao.leaguePlayers(leagueId).mapTo(mutableSetOf()) { it.id }
                (playerIds - existing).forEach { dao.insertMember(LeagueMemberEntity(leagueId, it)) }
            }
        }
        true
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        false
    }

    override suspend fun writePlayer(id: String?, name: String, leagueId: String): NameResult {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return NameResult.EMPTY
        return try {
            database.useWriterConnection { connection ->
                connection.immediateTransaction {
                    val existingId = dao.playerIdByName(trimmed)
                    if (existingId != null && existingId != id) return@immediateTransaction NameResult.DUPLICATE
                    if (id == null) {
                        val newId = Uuid.random().toString()
                        dao.insertPlayer(PlayerEntity(newId, trimmed))
                        dao.insertMember(LeagueMemberEntity(leagueId, newId))
                    } else if (dao.rename(id, trimmed) != 1) {
                        return@immediateTransaction NameResult.FAILED
                    }
                    NameResult.SAVED
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            NameResult.FAILED
        }
    }

    override suspend fun currentRule(leagueId: String): MatchRule = dao.currentRule(leagueId).toMatchRule()

    override suspend fun rules(): List<MatchRule> = dao.rules().map { it.toMatchRule() }

    override suspend fun ruleVersion(id: String): MatchRule? = dao.ruleVersion(id)?.toMatchRule()

    override suspend fun leaguesUsingRule(ruleId: String): List<String> = dao.leaguesUsingRule(ruleId)

    override suspend fun writeRule(id: String, versionId: String, original: MatchRule?, input: RuleInput): RuleWriteResult {
        val name = input.name.trim()
        if (name.isEmpty()) return RuleWriteResult.EMPTY
        return try {
            database.useWriterConnection { connection ->
                connection.immediateTransaction {
                    val latest = dao.latestRuleVersion(id)?.toMatchRule()
                    if (latest != original || latest?.preset == true) return@immediateTransaction RuleWriteResult.STALE
                    val sourceId = input.copySourceVersionId
                    val calculation = if (sourceId != null) {
                        if (latest != null) return@immediateTransaction RuleWriteResult.FAILED
                        dao.ruleVersion(sourceId)?.takeIf { it.preset }?.toMatchRule()?.calculation
                            ?: return@immediateTransaction RuleWriteResult.FAILED
                    } else {
                        val previous = latest?.calculation
                        val allowed = if (previous == null || previous in userCalculationOptions) {
                            input.calculation in userCalculationOptions
                        } else {
                            input.calculation == previous
                        }
                        if (!allowed) return@immediateTransaction RuleWriteResult.FAILED
                        input.calculation
                    }
                    if (dao.ruleIdByName(name)?.let { it != id } == true) return@immediateTransaction RuleWriteResult.DUPLICATE
                    if (latest == null) {
                        dao.insertRule(RuleEntity(id, name, preset = false))
                    } else if (name != latest.name) {
                        dao.renameRule(id, name)
                    }
                    if (latest == null || latest.calculation != calculation || latest.points != input.points) {
                        val (first, second, third, fourth) = input.points
                        dao.insertRuleVersion(
                            RuleVersionEntity(
                                id = versionId,
                                ruleId = id,
                                number = (latest?.number ?: 0) + 1,
                                label = input.label.trim().ifEmpty { null },
                                calculation = storedCalculations.entries.single { it.value == calculation }.key,
                                first = first,
                                second = second,
                                third = third,
                                fourth = fourth,
                            ),
                        )
                    }
                    RuleWriteResult.SAVED
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            RuleWriteResult.FAILED
        }
    }

    override suspend fun updateLeagueRule(leagueId: String, ruleId: String): Boolean = try {
        database.useWriterConnection { connection ->
            connection.immediateTransaction {
                val version = dao.ruleVersion(ruleId) ?: return@immediateTransaction false
                dao.updateLeagueRule(leagueId, version.version.ruleId, version.version.id.takeIf { version.preset }) == 1
            }
        }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        false
    }

    override suspend fun standingsSource(leagueId: String): LeagueStandingsSource =
        database.useReaderConnection { connection ->
            connection.deferredTransaction {
                val members = dao.leaguePlayers(leagueId).map { Player(it.id, it.name) }
                LeagueStandingsSource(members, history(leagueId))
            }
        }

    override suspend fun history(leagueId: String): List<SavedMatch> =
        dao.history(leagueId).groupBy { it.matchId }.map { (id, rows) ->
            val first = rows.first()
            SavedMatch(
                id,
                first.savedAtMillis,
                first.rule.toMatchRule(),
                rows.map { row ->
                    SavedMatchSeat(
                        Seat.valueOf(row.seat), Player(row.playerId, row.playerName), row.score, row.penaltyInTenths,
                    )
                },
                first.leagueId,
                first.playedAtMillis,
            )
        }

    override suspend fun save(record: MatchRecord): SaveResult = try {
        database.useWriterConnection { connection ->
            connection.immediateTransaction {
                val existing = compareRecord(record)
                if (existing != SaveResult.MISSING) return@immediateTransaction existing
                if (!validSeats(record.leagueId, record.seats)) return@immediateTransaction SaveResult.MISSING
                dao.insertMatch(record.matchEntity())
                dao.insertSeats(record.seatEntities())
                SaveResult.SAVED
            }
        }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        // The writer transaction has finished. Check what actually reached durable storage.
        reconcile(record)
    }

    override suspend fun reconcile(record: MatchRecord): SaveResult = try {
        database.useReaderConnection { connection ->
            connection.deferredTransaction { compareRecord(record) }
        }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        SaveResult.UNKNOWN
    }

    override suspend fun correct(correction: MatchCorrection): CorrectionResult = try {
        val original = correction.original
        val updated = correction.updatedRecord()
        val result = database.useWriterConnection { connection ->
            connection.immediateTransaction {
                if (compareRecord(original) != SaveResult.SAVED) return@immediateTransaction CorrectionResult.CONFLICT
                val seatsChanged = updated.seats != original.seats.sortedBy { it.seat }
                if (seatsChanged && !validSeats(original.leagueId, updated.seats)) {
                    return@immediateTransaction CorrectionResult.RETRY
                }
                if (updated.ruleId != original.ruleId || updated.playedAtMillis != original.playedAtMillis) {
                    dao.updateMatchRuleAndPlayedAt(original.id, updated.ruleId, updated.playedAtMillis)
                }
                if (seatsChanged) {
                    dao.deleteSeats(original.id)
                    dao.insertSeats(updated.seatEntities())
                }
                CorrectionResult.SAVED
            }
        }
        if (result == CorrectionResult.SAVED) afterCorrectionCommit()
        result
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        reconcileCorrection(correction)
    }

    override suspend fun reconcileCorrection(correction: MatchCorrection): CorrectionResult = try {
        database.useReaderConnection { connection ->
            connection.deferredTransaction {
                val original = correction.original
                val match = dao.match(original.id) ?: return@deferredTransaction CorrectionResult.CONFLICT
                val seats = dao.seats(original.id).sortedBy { it.seat }
                val updated = correction.updatedRecord()
                when {
                    match == updated.matchEntity() && seats == updated.seatEntities().sortedBy { it.seat } ->
                        CorrectionResult.SAVED
                    match == original.matchEntity() && seats == original.seatEntities().sortedBy { it.seat } ->
                        CorrectionResult.RETRY
                    else -> CorrectionResult.CONFLICT
                }
            }
        }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        CorrectionResult.UNKNOWN
    }

    override suspend fun deleteMatch(record: MatchRecord): DeletionResult = try {
        val result = database.useWriterConnection { connection ->
            connection.immediateTransaction {
                when (compareRecord(record)) {
                    SaveResult.MISSING, SaveResult.DELETED -> DeletionResult.MISSING
                    SaveResult.CONFLICT -> DeletionResult.CONFLICT
                    SaveResult.SAVED -> {
                        dao.insertDeletedMatch(DeletedMatchEntity(record.id))
                        dao.deleteSeats(record.id)
                        dao.deleteMatch(record.id, record.leagueId)
                        DeletionResult.DELETED
                    }
                    SaveResult.UNKNOWN -> error("Comparison did not return a record state")
                }
            }
        }
        if (result == DeletionResult.DELETED) afterDeletionCommit()
        result
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        reconcileDeletion(record)
    }

    override suspend fun reconcileDeletion(record: MatchRecord): DeletionResult = when (reconcile(record)) {
        SaveResult.MISSING, SaveResult.DELETED -> DeletionResult.DELETED
        SaveResult.SAVED -> DeletionResult.RETRY
        SaveResult.CONFLICT -> DeletionResult.CONFLICT
        SaveResult.UNKNOWN -> DeletionResult.UNKNOWN
    }

    private suspend fun validSeats(leagueId: String, seats: List<SeatScore>): Boolean {
        val players = seats.map { it.playerId }
        return seats.size == Seat.entries.size &&
            seats.map { it.seat }.toSet() == Seat.entries.toSet() &&
            players.distinct().size == Seat.entries.size &&
            seats.all { it.penaltyInTenths == null || it.penaltyInTenths > 0 } &&
            dao.members(leagueId, players).size == Seat.entries.size
    }

    private suspend fun compareRecord(record: MatchRecord): SaveResult {
        val existing = dao.match(record.id)
            ?: return if (dao.isMatchDeleted(record.id)) SaveResult.DELETED else SaveResult.MISSING
        return if (existing == record.matchEntity() &&
            dao.seats(record.id).sortedBy { it.seat } == record.seatEntities().sortedBy { it.seat }
        ) {
            SaveResult.SAVED
        } else {
            SaveResult.CONFLICT
        }
    }

    private fun MatchCorrection.updatedRecord() = original.copy(
        ruleId = ruleId,
        playedAtMillis = playedAtMillis,
        seats = seats.sortedBy { it.seat },
    )

    private fun MatchRecord.matchEntity() = MatchEntity(id, savedAtMillis, leagueId, ruleId, playedAtMillis)

    private fun MatchRecord.seatEntities() = seats.map {
        SeatEntity(id, it.seat.name, it.playerId, it.score, it.penaltyInTenths)
    }

    private fun RuleVersionRow.toMatchRule() = with(version) {
        MatchRule(
            id, calculationFromStorage(calculation), PlacementPoints(first, second, third, fourth), name,
            ruleId, preset, number, label,
        )
    }
}

private val storedCalculations = mapOf(
    M_LEAGUE_CALCULATION to tableSettledCalculation,
    M_LEAGUE_V2_CALCULATION to tableSettledCalculation.copy(usesDeposits = true, maxTieSize = 4),
    NPM_CALCULATION to tableDepositCalculation.copy(startingScore = 25_000, maxTieSize = 4),
    SAIKOUISEN_CALCULATION to tableDepositCalculation,
    WRC_CALCULATION to tableDepositCalculation.copy(maxTieSize = 4),
)

internal fun calculationFromStorage(id: String): MatchCalculation = storedCalculations.getValue(id)
