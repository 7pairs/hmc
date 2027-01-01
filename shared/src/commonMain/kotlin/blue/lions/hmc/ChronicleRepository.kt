// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

internal const val INITIAL_LEAGUE_ID = "initial"
internal const val INITIAL_RULE_ID = "m-league-v1"
internal const val M_LEAGUE_CALCULATION = "m-league-v1"
internal const val M_LEAGUE_V2_ID = "m-league-v2"
internal const val M_LEAGUE_V2_CALCULATION = "m-league-v2"
internal const val NPM_CALCULATION = "npm-v1"
internal const val SAIKOUISEN_CALCULATION = "saikouisen-v1"
internal const val SAIKOUISEN_RULE_ID = "saikouisen-v1"
internal const val WRC_CALCULATION = "wrc-v1"
internal const val WRC_RULE_ID = "wrc-v1"
internal const val WRC_RULE_NAME = "World Riichi Championship"

internal data class Player(val id: String, val name: String)
internal data class LeagueSummary(val id: String, val name: String, val memberCount: Int, val matchCount: Int)
internal data class MatchRule(
    val id: String,
    val calculation: MatchCalculation,
    val points: PlacementPoints,
    val name: String,
    val ruleId: String = id,
    val preset: Boolean = false,
    val number: Int = 1,
    val label: String? = null,
) {
    val versionName: String get() = label?.let { "第${number}版・$it" } ?: "第${number}版"
    val displayName: String get() = "$name（$versionName）"
}

internal fun List<MatchRule>.latestRules(): List<MatchRule> =
    groupBy { it.ruleId }.values.map { versions -> versions.maxBy { it.number } }

internal data class RuleInput(
    val name: String,
    val calculation: MatchCalculation,
    val points: PlacementPoints,
    val label: String,
    val copySourceVersionId: String? = null,
)

internal enum class RuleWriteResult { SAVED, EMPTY, DUPLICATE, STALE, FAILED }
internal enum class Seat { EAST, SOUTH, WEST, NORTH }
internal data class SeatScore(
    val seat: Seat,
    val playerId: String,
    val score: Int,
    val penaltyInTenths: Int? = null,
)
internal data class MatchRecord(
    val id: String,
    val savedAtMillis: Long,
    val leagueId: String,
    val ruleId: String, // The saved version ID. Old Android task snapshots use this field name.
    val seats: List<SeatScore>,
    val playedAtMillis: Long = savedAtMillis,
)

internal data class SavedMatchSeat(
    val seat: Seat,
    val player: Player,
    val score: Int,
    val penaltyInTenths: Int? = null,
)
internal data class SavedMatch(
    val id: String,
    val savedAtMillis: Long,
    val rule: MatchRule,
    val seats: List<SavedMatchSeat>,
    val leagueId: String = INITIAL_LEAGUE_ID,
    val playedAtMillis: Long = savedAtMillis,
) {
    val remainingDeposits: Int? get() = rule.calculation.restoreDeposits(seats.map { it.score }.toRawScores())
}
internal data class LeagueStandingsSource(val members: List<Player>, val matches: List<SavedMatch>)

internal fun SavedMatch.toMatchRecord() = MatchRecord(
    id = id,
    savedAtMillis = savedAtMillis,
    leagueId = leagueId,
    ruleId = rule.id,
    seats = seats.sortedBy { it.seat }.map { SeatScore(it.seat, it.player.id, it.score, it.penaltyInTenths) },
    playedAtMillis = playedAtMillis,
)

internal enum class NameResult { SAVED, EMPTY, DUPLICATE, FAILED }
internal enum class SaveResult { SAVED, MISSING, UNKNOWN, CONFLICT, DELETED }
internal enum class CorrectionResult { SAVED, RETRY, UNKNOWN, CONFLICT }
internal enum class DeletionResult { DELETED, MISSING, RETRY, UNKNOWN, CONFLICT }
internal data class MatchCorrection(
    val original: MatchRecord,
    val seats: List<SeatScore>,
    val playedAtMillis: Long = original.playedAtMillis,
    val ruleId: String = original.ruleId,
)

internal interface ChronicleRepository {
    suspend fun players(): List<Player>
    suspend fun leagues(): List<LeagueSummary>
    suspend fun writeLeague(id: String, name: String, create: Boolean, ruleId: String = INITIAL_RULE_ID): NameResult
    suspend fun rules(): List<MatchRule>
    suspend fun ruleVersion(id: String): MatchRule?
    suspend fun leaguesUsingRule(ruleId: String): List<String>
    suspend fun writeRule(id: String, versionId: String, original: MatchRule?, input: RuleInput): RuleWriteResult
    suspend fun updateLeagueRule(leagueId: String, ruleId: String): Boolean
    suspend fun leaguePlayers(leagueId: String): List<Player>
    suspend fun addMembers(leagueId: String, playerIds: Set<String>): Boolean
    suspend fun writePlayer(id: String?, name: String, leagueId: String = INITIAL_LEAGUE_ID): NameResult
    suspend fun currentRule(leagueId: String = INITIAL_LEAGUE_ID): MatchRule
    suspend fun history(leagueId: String): List<SavedMatch>
    suspend fun standingsSource(leagueId: String): LeagueStandingsSource
    suspend fun save(record: MatchRecord): SaveResult
    suspend fun reconcile(record: MatchRecord): SaveResult
    suspend fun correct(correction: MatchCorrection): CorrectionResult
    suspend fun reconcileCorrection(correction: MatchCorrection): CorrectionResult
    suspend fun deleteMatch(record: MatchRecord): DeletionResult
    suspend fun reconcileDeletion(record: MatchRecord): DeletionResult
}
