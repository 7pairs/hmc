// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

private const val SCORE_INCREMENT = 100L
private const val DEPOSIT_POINTS = 1_000L
private const val SCORE_POINTS_PER_TENTH = 100L
private const val TENTHS_PER_POINT = 10L

internal data class RawScores(val first: Int, val second: Int, val third: Int, val fourth: Int) {
    fun inInputOrder(): List<Long> = listOf(first.toLong(), second.toLong(), third.toLong(), fourth.toLong())
}

internal fun List<Int>.toRawScores() = RawScores(this[0], this[1], this[2], this[3])

internal enum class DepositSettlement { AWARD_TO_LEADERS, LEAVE_ON_TABLE }

internal data class MatchCalculation(
    val startingScore: Long,
    val returnScore: Long,
    val usesDeposits: Boolean,
    val depositSettlement: DepositSettlement,
    val maxTieSize: Int = 2,
) {
    val expectedTotal: Long get() = startingScore * Seat.entries.size
    val settlesDeposits: Boolean get() = usesDeposits && depositSettlement == DepositSettlement.AWARD_TO_LEADERS
    val showsDepositSettlementHint: Boolean get() = settlesDeposits && maxTieSize >= 3

    fun restoreDeposits(scores: RawScores): Int? {
        if (!usesDeposits) return null
        val remainder = expectedTotal - scores.inInputOrder().sum()
        check(remainder >= 0 && remainder % DEPOSIT_POINTS == 0L) { "Invalid saved score total" }
        return (remainder / DEPOSIT_POINTS).toInt()
    }
}

internal val tableSettledCalculation = MatchCalculation(25_000, 30_000, false, DepositSettlement.AWARD_TO_LEADERS)
internal val tableDepositCalculation = MatchCalculation(30_000, 30_000, true, DepositSettlement.LEAVE_ON_TABLE)
internal val userCalculationOptions = listOf(tableSettledCalculation, tableDepositCalculation)

internal data class PlacementPoints(val first: Int, val second: Int, val third: Int, val fourth: Int)

internal data class PlayerResult(val place: Int, val pointsInTenths: Long, val score: Long)

internal sealed interface MatchResult {
    data class Success(val players: List<PlayerResult>) : MatchResult
    data class Failure(val reason: MatchFailureReason) : MatchResult
}

internal enum class MatchFailureReason {
    INVALID_SCORE_INCREMENT,
    INVALID_DEPOSIT_COUNT,
    INVALID_SCORE_TOTAL,
    UNSUPPORTED_TIE,
}

internal fun calculateMatchResults(
    scores: RawScores,
    placementPoints: PlacementPoints,
    calculation: MatchCalculation = tableSettledCalculation,
    deposits: Int? = null,
): MatchResult {
    val scoresInInputOrder = scores.inInputOrder()
    if (scoresInInputOrder.any { it % SCORE_INCREMENT != 0L }) {
        return MatchResult.Failure(MatchFailureReason.INVALID_SCORE_INCREMENT)
    }
    val depositPoints = if (calculation.usesDeposits) {
        if (deposits == null || deposits < 0) return MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT)
        deposits.toLong() * DEPOSIT_POINTS
    } else {
        0L
    }
    if (scoresInInputOrder.sum() + depositPoints != calculation.expectedTotal) {
        return MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL)
    }

    val playersByScore = scoresInInputOrder.withIndex()
        .sortedByDescending { it.value } // Stable: tied players remain in East–South–West–North order.
        .groupBy { it.value }
    if (playersByScore.values.any { it.size > calculation.maxTieSize }) {
        return MatchResult.Failure(MatchFailureReason.UNSUPPORTED_TIE)
    }

    val pointsByPlace = listOf(placementPoints.first, placementPoints.second, placementPoints.third, placementPoints.fourth)
        .map(Int::toLong)
    val rankedResults = mutableListOf<IndexedValue<PlayerResult>>()
    var placeIndex = 0
    for ((score, players) in playersByScore) {
        val placementTotal = pointsByPlace.subList(placeIndex, placeIndex + players.size).sum() * TENTHS_PER_POINT
        val remainder = placementTotal.mod(players.size.toLong())
        val placementShare = (placementTotal - remainder) / players.size
        val depositShares = if (calculation.settlesDeposits && placeIndex == 0) {
            splitLeaderDeposits(depositPoints, players.size)
        } else {
            List(players.size) { 0L }
        }
        players.forEachIndexed { position, player ->
            val settledScore = score + depositShares[position]
            val placement = placementShare + if (position < remainder) 1 else 0
            val pointsInTenths = (settledScore - calculation.returnScore) / SCORE_POINTS_PER_TENTH + placement
            val result = PlayerResult(place = placeIndex + 1, pointsInTenths = pointsInTenths, score = settledScore)
            rankedResults.add(IndexedValue(player.index, result))
        }
        placeIndex += players.size
    }

    return MatchResult.Success(rankedResults.sortedBy { it.index }.map { it.value })
}

private fun splitLeaderDeposits(points: Long, leaders: Int): List<Long> {
    if (leaders == 3 && points % leaders != 0L) {
        val sticks = points / DEPOSIT_POINTS
        return listOf(400 * sticks, 300 * sticks, 300 * sticks)
    }
    return List(leaders) { points / leaders }
}
