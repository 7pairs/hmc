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

internal enum class MatchCalculation(
    val id: String,
    val expectedTotal: Long,
    val returnScore: Long,
    val keepsDeposits: Boolean,
    val maxTieSize: Int = 2,
) {
    M_LEAGUE(M_LEAGUE_CALCULATION, 100_000, 30_000, false),
    SAIKOUISEN(SAIKOUISEN_CALCULATION, 120_000, 30_000, true),
    WRC(WRC_CALCULATION, 120_000, 30_000, true, maxTieSize = 4);

    val supportsUserRules: Boolean get() = this != WRC

    fun restoreDeposits(scores: RawScores): Int? {
        if (!keepsDeposits) return null
        val remainder = expectedTotal - scores.inInputOrder().sum()
        check(remainder >= 0 && remainder % DEPOSIT_POINTS == 0L) { "Invalid saved score total" }
        return (remainder / DEPOSIT_POINTS).toInt()
    }
}

internal data class PlacementPoints(val first: Int, val second: Int, val third: Int, val fourth: Int)

internal data class PlayerResult(val place: Int, val pointsInTenths: Long)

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
    calculation: MatchCalculation = MatchCalculation.M_LEAGUE,
    deposits: Int? = null,
): MatchResult {
    val scoresInInputOrder = scores.inInputOrder()
    if (scoresInInputOrder.any { it % SCORE_INCREMENT != 0L }) {
        return MatchResult.Failure(MatchFailureReason.INVALID_SCORE_INCREMENT)
    }
    val depositPoints = if (calculation.keepsDeposits) {
        if (deposits == null || deposits < 0) return MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT)
        deposits.toLong() * DEPOSIT_POINTS
    } else {
        0L
    }
    if (scoresInInputOrder.sum() + depositPoints != calculation.expectedTotal) {
        return MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL)
    }

    val playersByScore = scoresInInputOrder.withIndex()
        .sortedByDescending { it.value }
        .groupBy { it.value }
    if (playersByScore.values.any { it.size > calculation.maxTieSize }) {
        return MatchResult.Failure(MatchFailureReason.UNSUPPORTED_TIE)
    }

    val pointsByPlace = listOf(placementPoints.first, placementPoints.second, placementPoints.third, placementPoints.fourth)
        .map(Int::toLong)
    val rankedResults = mutableListOf<IndexedValue<PlayerResult>>()
    var placeIndex = 0
    for ((score, players) in playersByScore) {
        val placementTotal = pointsByPlace.subList(placeIndex, placeIndex + players.size).sum()
        val placementPointsInTenths = placementTotal * TENTHS_PER_POINT / players.size
        val pointsInTenths = (score - calculation.returnScore) / SCORE_POINTS_PER_TENTH + placementPointsInTenths
        val result = PlayerResult(place = placeIndex + 1, pointsInTenths = pointsInTenths)
        for (player in players) {
            rankedResults.add(IndexedValue(player.index, result))
        }
        placeIndex += players.size
    }

    return MatchResult.Success(rankedResults.sortedBy { it.index }.map { it.value })
}
