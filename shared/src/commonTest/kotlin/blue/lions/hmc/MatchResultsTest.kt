// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class MatchResultsTest {
    private val mLeaguePoints = PlacementPoints(50, 10, -10, -30)
    private val wrcPoints = PlacementPoints(15, 5, -5, -15)

    @Test
    fun `calculates the six WRC examples in input order and leaves deposits out of the results`() {
        val wrc = assertNotNull(MatchCalculation.entries.find { it.id == "wrc-v1" })

        fun assertWrc(scores: RawScores, deposits: Int, vararg players: PlayerResult) {
            val result = assertIs<MatchResult.Success>(calculateMatchResults(scores, wrcPoints, wrc, deposits))
            assertEquals(players.toList(), result.players)
            assertEquals(-10L * deposits, result.players.sumOf { it.pointsInTenths })
            assertEquals(deposits, wrc.restoreDeposits(scores))
        }

        assertWrc(RawScores(27_000, 45_100, 13_900, 34_000), 0,
            PlayerResult(3, -80), PlayerResult(1, 301), PlayerResult(4, -311), PlayerResult(2, 90))
        assertWrc(RawScores(27_000, 45_100, 13_000, 33_900), 1,
            PlayerResult(3, -80), PlayerResult(1, 301), PlayerResult(4, -320), PlayerResult(2, 89))
        assertWrc(RawScores(40_000, 25_000, 40_000, 15_000), 0,
            PlayerResult(1, 200), PlayerResult(3, -100), PlayerResult(1, 200), PlayerResult(4, -300))
        assertWrc(RawScores(35_000, 14_000, 35_000, 35_000), 1,
            PlayerResult(1, 100), PlayerResult(4, -310), PlayerResult(1, 100), PlayerResult(1, 100))
        assertWrc(RawScores(45_000, 25_000, 25_000, 25_000), 0,
            PlayerResult(1, 300), PlayerResult(2, -100), PlayerResult(2, -100), PlayerResult(2, -100))
        assertWrc(RawScores(29_500, 29_500, 29_500, 29_500), 2,
            PlayerResult(1, -5), PlayerResult(1, -5), PlayerResult(1, -5), PlayerResult(1, -5))
    }

    @Test
    fun `checks WRC deposits and rejects large ties with the same points under Saikouisen rules`() {
        val wrc = assertNotNull(MatchCalculation.entries.find { it.id == "wrc-v1" })
        val threeTied = RawScores(35_000, 14_000, 35_000, 35_000)
        val fourTied = RawScores(29_500, 29_500, 29_500, 29_500)
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
            calculateMatchResults(threeTied, wrcPoints, wrc))
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL),
            calculateMatchResults(threeTied, wrcPoints, wrc, deposits = 0))
        assertEquals(MatchResult.Failure(MatchFailureReason.UNSUPPORTED_TIE),
            calculateMatchResults(threeTied, wrcPoints, MatchCalculation.SAIKOUISEN, deposits = 1))
        assertEquals(MatchResult.Failure(MatchFailureReason.UNSUPPORTED_TIE),
            calculateMatchResults(fourTied, wrcPoints, MatchCalculation.SAIKOUISEN, deposits = 2))
    }

    @Test
    fun `excludes unallocated deposits from player results under Saikouisen rules`() {
        val result = calculateMatchResults(
            RawScores(45_000, 34_000, 27_000, 13_000),
            PlacementPoints(30, 10, -10, -30),
            MatchCalculation.SAIKOUISEN,
            deposits = 1,
        )
        assertEquals(
            MatchResult.Success(listOf(PlayerResult(1, 450), PlayerResult(2, 140), PlayerResult(3, -130), PlayerResult(4, -470))),
            result,
        )
    }

    @Test
    fun `remaining deposits reduce the total by one point with custom placement points`() {
        val result = calculateMatchResults(
            RawScores(45_000, 34_000, 27_000, 13_000),
            PlacementPoints(35, 10, -10, -30),
            MatchCalculation.SAIKOUISEN,
            deposits = 1,
        )
        assertEquals(
            MatchResult.Success(listOf(PlayerResult(1, 500), PlayerResult(2, 140), PlayerResult(3, -130), PlayerResult(4, -470))),
            result,
        )
    }

    @Test
    fun `splits first and second place points under Saikouisen rules when players tie for first without deposits`() {
        val result = calculateMatchResults(
            RawScores(40_000, 25_000, 40_000, 15_000),
            PlacementPoints(30, 10, -10, -30),
            MatchCalculation.SAIKOUISEN,
            deposits = 0,
        )
        assertEquals(
            MatchResult.Success(listOf(PlayerResult(1, 300), PlayerResult(3, -150), PlayerResult(1, 300), PlayerResult(4, -450))),
            result,
        )
    }

    @Test
    fun `checks score increments then deposits then the total and finally ties under Saikouisen rules`() {
        val points = PlacementPoints(30, 10, -10, -30)
        fun assertReason(reason: MatchFailureReason, scores: RawScores, deposits: Int?) {
            assertEquals(MatchResult.Failure(reason), calculateMatchResults(scores, points, MatchCalculation.SAIKOUISEN, deposits))
        }

        val tied = RawScores(30_000, 30_000, 30_000, 29_000)
        assertReason(MatchFailureReason.INVALID_SCORE_INCREMENT, tied.copy(first = 30_001), -1)
        assertReason(MatchFailureReason.INVALID_DEPOSIT_COUNT, tied, null)
        assertReason(MatchFailureReason.INVALID_DEPOSIT_COUNT, tied, -1)
        assertReason(MatchFailureReason.INVALID_SCORE_TOTAL, tied, Int.MAX_VALUE)
        assertReason(MatchFailureReason.UNSUPPORTED_TIE, tied, 1)
    }

    @Test
    fun `returns all results in input order even with a negative score`() {
        assertResults(
            RawScores(20_100, 50_000, -1_100, 31_000),
            listOf(PlayerResult(3, -199), PlayerResult(1, 700), PlayerResult(4, -611), PlayerResult(2, 110)),
        )
    }

    @Test
    fun `splits first and second place points between players tied for first`() {
        assertResults(
            RawScores(35_000, 20_000, 35_000, 10_000),
            listOf(PlayerResult(1, 350), PlayerResult(3, -200), PlayerResult(1, 350), PlayerResult(4, -500)),
        )
    }

    @Test
    fun `splits second and third place points between players tied for second`() {
        assertResults(
            RawScores(40_000, 25_000, 25_000, 10_000),
            listOf(PlayerResult(1, 600), PlayerResult(2, -50), PlayerResult(2, -50), PlayerResult(4, -500)),
        )
    }

    @Test
    fun `assigns first and third place when two pairs tie`() {
        assertResults(
            RawScores(35_000, 15_000, 35_000, 15_000),
            listOf(PlayerResult(1, 350), PlayerResult(3, -350), PlayerResult(1, 350), PlayerResult(3, -350)),
        )
    }

    @Test
    fun `preserves the half point when tied players split an odd number of placement points`() {
        assertResults(
            RawScores(35_000, 20_000, 35_000, 10_000),
            listOf(PlayerResult(1, 355), PlayerResult(3, -210), PlayerResult(1, 355), PlayerResult(4, -500)),
            PlacementPoints(51, 10, -11, -30),
        )
    }

    @Test
    fun `splits placement points exactly even when their sum exceeds the Int range`() {
        assertResults(
            RawScores(35_000, 20_000, 35_000, 10_000),
            listOf(
                PlayerResult(1, 21_474_836_515),
                PlayerResult(3, -21_474_836_570),
                PlayerResult(1, 21_474_836_515),
                PlayerResult(4, -21_474_836_660),
            ),
            PlacementPoints(Int.MAX_VALUE, Int.MAX_VALUE - 1, -Int.MAX_VALUE, -(Int.MAX_VALUE - 1)),
        )
    }

    @Test
    fun `rejects a score that is not a multiple of 100 even when the total is valid`() {
        assertFailure(RawScores(50_050, 30_950, 20_000, -1_000), MatchFailureReason.INVALID_SCORE_INCREMENT)
    }

    @Test
    fun `reports a total error when scores do not add up to 100000`() {
        assertFailure(RawScores(50_000, 30_000, 20_000, -1_000), MatchFailureReason.INVALID_SCORE_TOTAL)
    }

    @Test
    fun `reports an unsupported tie error when three players tie`() {
        assertFailure(RawScores(30_000, 30_000, 30_000, 10_000), MatchFailureReason.UNSUPPORTED_TIE)
    }

    @Test
    fun `reports an unsupported tie error when all four players tie`() {
        assertFailure(RawScores(25_000, 25_000, 25_000, 25_000), MatchFailureReason.UNSUPPORTED_TIE)
    }

    @Test
    fun `reports the increment error first when both the increment and total are invalid`() {
        assertFailure(RawScores(50_050, 30_000, 20_000, -1_000), MatchFailureReason.INVALID_SCORE_INCREMENT)
    }

    @Test
    fun `reports the total error first when three players tie and the total is invalid`() {
        assertFailure(RawScores(30_000, 30_000, 30_000, 9_000), MatchFailureReason.INVALID_SCORE_TOTAL)
    }

    private fun assertResults(
        scores: RawScores,
        expected: List<PlayerResult>,
        placementPoints: PlacementPoints = mLeaguePoints,
    ) {
        assertEquals<MatchResult>(MatchResult.Success(expected), calculateMatchResults(scores, placementPoints))
    }

    private fun assertFailure(scores: RawScores, reason: MatchFailureReason) {
        assertEquals<MatchResult>(MatchResult.Failure(reason), calculateMatchResults(scores, mLeaguePoints))
    }
}
