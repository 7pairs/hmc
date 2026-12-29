// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MatchResultsTest {
    private val mLeaguePoints = PlacementPoints(50, 10, -10, -30)
    private val wrcPoints = PlacementPoints(15, 5, -5, -15)
    private val muLeaguePoints = PlacementPoints(12, 4, -4, -12)

    @Test
    fun `calculates the six Mahjong Union examples and restores deposits`() {
        val calculation = calculationFromStorage(WRC_CALCULATION)

        fun assertExample(scores: RawScores, deposits: Int, vararg expected: PlayerResult) {
            val result = assertIs<MatchResult.Success>(calculateMatchResults(scores, muLeaguePoints, calculation, deposits))
            assertEquals(expected.toList(), result.players)
            assertEquals(-10L * deposits, result.players.sumOf { it.pointsInTenths })
            assertEquals(deposits, calculation.restoreDeposits(scores))
        }

        assertExample(
            RawScores(40_700, 30_900, 29_300, 19_100), 0,
            PlayerResult(1, 227, 40_700), PlayerResult(2, 49, 30_900),
            PlayerResult(3, -47, 29_300), PlayerResult(4, -229, 19_100),
        )
        assertExample(
            RawScores(38_200, 28_900, 28_900, 24_000), 0,
            PlayerResult(1, 202, 38_200), PlayerResult(2, -11, 28_900),
            PlayerResult(2, -11, 28_900), PlayerResult(4, -180, 24_000),
        )
        assertExample(
            RawScores(42_300, 30_900, 26_000, 19_800), 1,
            PlayerResult(1, 243, 42_300), PlayerResult(2, 49, 30_900),
            PlayerResult(3, -80, 26_000), PlayerResult(4, -222, 19_800),
        )
        assertExample(
            RawScores(32_000, 32_000, 32_000, 23_000), 1,
            PlayerResult(1, 60, 32_000), PlayerResult(1, 60, 32_000),
            PlayerResult(1, 60, 32_000), PlayerResult(4, -190, 23_000),
        )
        assertExample(
            RawScores(39_000, 27_000, 27_000, 27_000), 0,
            PlayerResult(1, 210, 39_000), PlayerResult(2, -70, 27_000),
            PlayerResult(2, -70, 27_000), PlayerResult(2, -70, 27_000),
        )
        assertExample(
            RawScores(29_500, 29_500, 29_500, 29_500), 2,
            PlayerResult(1, -5, 29_500), PlayerResult(1, -5, 29_500),
            PlayerResult(1, -5, 29_500), PlayerResult(1, -5, 29_500),
        )
    }

    @Test
    fun `checks Mahjong Union deposit inputs before calculating results`() {
        val calculation = calculationFromStorage(WRC_CALCULATION)
        val scores = RawScores(32_000, 32_000, 32_000, 23_000)

        assertEquals(
            MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
            calculateMatchResults(scores, muLeaguePoints, calculation),
        )
        assertEquals(
            MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
            calculateMatchResults(scores, muLeaguePoints, calculation, deposits = -1),
        )
        assertEquals(
            MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL),
            calculateMatchResults(scores, muLeaguePoints, calculation, deposits = 0),
        )
    }

    @Test
    fun `splits edited placement points by seat without breaking a tie`() {
        val scores = RawScores(30_000, 30_000, 30_000, 29_000)
        val calculation = calculationFromStorage(WRC_CALCULATION)
        val edited = wrcPoints.copy(third = -4)
        val result = assertIs<MatchResult.Success>(calculateMatchResults(scores, edited, calculation, deposits = 1))
        assertEquals(listOf(
            PlayerResult(1, 54, 30_000), PlayerResult(1, 53, 30_000),
            PlayerResult(1, 53, 30_000), PlayerResult(4, -160, 29_000),
        ), result.players)
    }

    @Test
    fun `settles M League deposits without changing the placement of tied players`() {
        fun assertExample(scores: RawScores, deposits: Int, vararg expected: PlayerResult) {
            val calculation = calculationFromStorage(M_LEAGUE_V2_CALCULATION)
            val result = assertIs<MatchResult.Success>(
                calculateMatchResults(scores, mLeaguePoints, calculation, deposits),
            )
            assertEquals(expected.toList(), result.players)
            assertEquals(0L, result.players.sumOf { it.pointsInTenths })
            assertEquals(deposits, calculation.restoreDeposits(scores))
        }

        assertExample(RawScores(40_900, 25_000, 20_000, 14_100), 0,
            PlayerResult(1, 609, 40_900), PlayerResult(2, 50, 25_000), PlayerResult(3, -200, 20_000), PlayerResult(4, -459, 14_100))
        assertExample(RawScores(39_900, 25_000, 20_000, 14_100), 1,
            PlayerResult(1, 609, 40_900), PlayerResult(2, 50, 25_000), PlayerResult(3, -200, 20_000), PlayerResult(4, -459, 14_100))
        assertExample(RawScores(35_500, 35_500, 20_000, 9_000), 0,
            PlayerResult(1, 355, 35_500), PlayerResult(1, 355, 35_500), PlayerResult(3, -200, 20_000), PlayerResult(4, -510, 9_000))
        assertExample(RawScores(35_000, 35_000, 20_000, 9_000), 1,
            PlayerResult(1, 355, 35_500), PlayerResult(1, 355, 35_500), PlayerResult(3, -200, 20_000), PlayerResult(4, -510, 9_000))
        assertExample(RawScores(10_000, 30_000, 30_000, 30_000), 0,
            PlayerResult(4, -500, 10_000), PlayerResult(1, 167, 30_000), PlayerResult(1, 167, 30_000), PlayerResult(1, 166, 30_000))
        assertExample(RawScores(9_000, 30_000, 30_000, 30_000), 1,
            PlayerResult(4, -510, 9_000), PlayerResult(1, 171, 30_400), PlayerResult(1, 170, 30_300), PlayerResult(1, 169, 30_300))
        assertExample(RawScores(10_700, 29_100, 29_100, 29_100), 2,
            PlayerResult(4, -493, 10_700), PlayerResult(1, 166, 29_900), PlayerResult(1, 164, 29_700), PlayerResult(1, 163, 29_700))
        assertExample(RawScores(10_000, 29_000, 29_000, 29_000), 3,
            PlayerResult(4, -500, 10_000), PlayerResult(1, 167, 30_000), PlayerResult(1, 167, 30_000), PlayerResult(1, 166, 30_000))
        assertExample(RawScores(9_000, 29_000, 29_000, 29_000), 4,
            PlayerResult(4, -510, 9_000), PlayerResult(1, 173, 30_600), PlayerResult(1, 169, 30_200), PlayerResult(1, 168, 30_200))
        assertExample(RawScores(43_000, 19_000, 19_000, 19_000), 0,
            PlayerResult(1, 630, 43_000), PlayerResult(2, -210, 19_000), PlayerResult(2, -210, 19_000), PlayerResult(2, -210, 19_000))
        assertExample(RawScores(40_000, 19_000, 19_000, 19_000), 3,
            PlayerResult(1, 630, 43_000), PlayerResult(2, -210, 19_000), PlayerResult(2, -210, 19_000), PlayerResult(2, -210, 19_000))
        assertExample(RawScores(25_000, 25_000, 25_000, 25_000), 0,
            PlayerResult(1, 0, 25_000), PlayerResult(1, 0, 25_000), PlayerResult(1, 0, 25_000), PlayerResult(1, 0, 25_000))
        assertExample(RawScores(24_500, 24_500, 24_500, 24_500), 2,
            PlayerResult(1, 0, 25_000), PlayerResult(1, 0, 25_000), PlayerResult(1, 0, 25_000), PlayerResult(1, 0, 25_000))
        assertExample(RawScores(29_100, 10_700, 29_100, 29_100), 2,
            PlayerResult(1, 166, 29_900), PlayerResult(4, -493, 10_700),
            PlayerResult(1, 164, 29_700), PlayerResult(1, 163, 29_700))
    }

    @Test
    fun `checks M League deposit inputs before calculating results`() {
        val calculation = calculationFromStorage(M_LEAGUE_V2_CALCULATION)
        val scores = RawScores(10_700, 29_100, 29_100, 29_100)
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
            calculateMatchResults(scores, mLeaguePoints, calculation))
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
            calculateMatchResults(scores, mLeaguePoints, calculation, deposits = -1))
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL),
            calculateMatchResults(scores, mLeaguePoints, calculation, deposits = 0))
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_SCORE_INCREMENT),
            calculateMatchResults(scores.copy(first = 10_701), mLeaguePoints, calculation, deposits = 2))
    }

    @Test
    fun `calculates the six WRC examples in input order and leaves deposits out of the results`() {
        val wrc = calculationFromStorage(WRC_CALCULATION)

        fun assertWrc(scores: RawScores, deposits: Int, vararg players: PlayerResult) {
            val result = assertIs<MatchResult.Success>(calculateMatchResults(scores, wrcPoints, wrc, deposits))
            assertEquals(players.toList(), result.players)
            assertEquals(-10L * deposits, result.players.sumOf { it.pointsInTenths })
            assertEquals(deposits, wrc.restoreDeposits(scores))
        }

        assertWrc(RawScores(27_000, 45_100, 13_900, 34_000), 0,
            PlayerResult(3, -80, 27_000), PlayerResult(1, 301, 45_100), PlayerResult(4, -311, 13_900), PlayerResult(2, 90, 34_000))
        assertWrc(RawScores(27_000, 45_100, 13_000, 33_900), 1,
            PlayerResult(3, -80, 27_000), PlayerResult(1, 301, 45_100), PlayerResult(4, -320, 13_000), PlayerResult(2, 89, 33_900))
        assertWrc(RawScores(40_000, 25_000, 40_000, 15_000), 0,
            PlayerResult(1, 200, 40_000), PlayerResult(3, -100, 25_000), PlayerResult(1, 200, 40_000), PlayerResult(4, -300, 15_000))
        assertWrc(RawScores(35_000, 14_000, 35_000, 35_000), 1,
            PlayerResult(1, 100, 35_000), PlayerResult(4, -310, 14_000), PlayerResult(1, 100, 35_000), PlayerResult(1, 100, 35_000))
        assertWrc(RawScores(45_000, 25_000, 25_000, 25_000), 0,
            PlayerResult(1, 300, 45_000), PlayerResult(2, -100, 25_000), PlayerResult(2, -100, 25_000), PlayerResult(2, -100, 25_000))
        assertWrc(RawScores(29_500, 29_500, 29_500, 29_500), 2,
            PlayerResult(1, -5, 29_500), PlayerResult(1, -5, 29_500), PlayerResult(1, -5, 29_500), PlayerResult(1, -5, 29_500))
    }

    @Test
    fun `checks WRC deposits and rejects large ties with the same points under Saikouisen rules`() {
        val wrc = calculationFromStorage(WRC_CALCULATION)
        val threeTied = RawScores(35_000, 14_000, 35_000, 35_000)
        val fourTied = RawScores(29_500, 29_500, 29_500, 29_500)
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_DEPOSIT_COUNT),
            calculateMatchResults(threeTied, wrcPoints, wrc))
        assertEquals(MatchResult.Failure(MatchFailureReason.INVALID_SCORE_TOTAL),
            calculateMatchResults(threeTied, wrcPoints, wrc, deposits = 0))
        assertEquals(MatchResult.Failure(MatchFailureReason.UNSUPPORTED_TIE),
            calculateMatchResults(threeTied, wrcPoints, tableDepositCalculation, deposits = 1))
        assertEquals(MatchResult.Failure(MatchFailureReason.UNSUPPORTED_TIE),
            calculateMatchResults(fourTied, wrcPoints, tableDepositCalculation, deposits = 2))
    }

    @Test
    fun `excludes unallocated deposits from player results under Saikouisen rules`() {
        val result = calculateMatchResults(
            RawScores(45_000, 34_000, 27_000, 13_000),
            PlacementPoints(30, 10, -10, -30),
            tableDepositCalculation,
            deposits = 1,
        )
        assertEquals(
            MatchResult.Success(listOf(PlayerResult(1, 450, 45_000), PlayerResult(2, 140, 34_000), PlayerResult(3, -130, 27_000), PlayerResult(4, -470, 13_000))),
            result,
        )
    }

    @Test
    fun `remaining deposits reduce the total by one point with custom placement points`() {
        val result = calculateMatchResults(
            RawScores(45_000, 34_000, 27_000, 13_000),
            PlacementPoints(35, 10, -10, -30),
            tableDepositCalculation,
            deposits = 1,
        )
        assertEquals(
            MatchResult.Success(listOf(PlayerResult(1, 500, 45_000), PlayerResult(2, 140, 34_000), PlayerResult(3, -130, 27_000), PlayerResult(4, -470, 13_000))),
            result,
        )
    }

    @Test
    fun `splits first and second place points under Saikouisen rules when players tie for first without deposits`() {
        val result = calculateMatchResults(
            RawScores(40_000, 25_000, 40_000, 15_000),
            PlacementPoints(30, 10, -10, -30),
            tableDepositCalculation,
            deposits = 0,
        )
        assertEquals(
            MatchResult.Success(listOf(PlayerResult(1, 300, 40_000), PlayerResult(3, -150, 25_000), PlayerResult(1, 300, 40_000), PlayerResult(4, -450, 15_000))),
            result,
        )
    }

    @Test
    fun `checks score increments then deposits then the total and finally ties under Saikouisen rules`() {
        val points = PlacementPoints(30, 10, -10, -30)
        fun assertReason(reason: MatchFailureReason, scores: RawScores, deposits: Int?) {
            assertEquals(MatchResult.Failure(reason), calculateMatchResults(scores, points, tableDepositCalculation, deposits))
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
            listOf(PlayerResult(3, -199, 20_100), PlayerResult(1, 700, 50_000), PlayerResult(4, -611, -1_100), PlayerResult(2, 110, 31_000)),
        )
    }

    @Test
    fun `splits first and second place points between players tied for first`() {
        assertResults(
            RawScores(35_000, 20_000, 35_000, 10_000),
            listOf(PlayerResult(1, 350, 35_000), PlayerResult(3, -200, 20_000), PlayerResult(1, 350, 35_000), PlayerResult(4, -500, 10_000)),
        )
    }

    @Test
    fun `splits second and third place points between players tied for second`() {
        assertResults(
            RawScores(40_000, 25_000, 25_000, 10_000),
            listOf(PlayerResult(1, 600, 40_000), PlayerResult(2, -50, 25_000), PlayerResult(2, -50, 25_000), PlayerResult(4, -500, 10_000)),
        )
    }

    @Test
    fun `assigns first and third place when two pairs tie`() {
        assertResults(
            RawScores(35_000, 15_000, 35_000, 15_000),
            listOf(PlayerResult(1, 350, 35_000), PlayerResult(3, -350, 15_000), PlayerResult(1, 350, 35_000), PlayerResult(3, -350, 15_000)),
        )
    }

    @Test
    fun `preserves the half point when tied players split an odd number of placement points`() {
        assertResults(
            RawScores(35_000, 20_000, 35_000, 10_000),
            listOf(PlayerResult(1, 355, 35_000), PlayerResult(3, -210, 20_000), PlayerResult(1, 355, 35_000), PlayerResult(4, -500, 10_000)),
            PlacementPoints(51, 10, -11, -30),
        )
    }

    @Test
    fun `splits placement points exactly even when their sum exceeds the Int range`() {
        assertResults(
            RawScores(35_000, 20_000, 35_000, 10_000),
            listOf(
                PlayerResult(1, 21_474_836_515, 35_000),
                PlayerResult(3, -21_474_836_570, 20_000),
                PlayerResult(1, 21_474_836_515, 35_000),
                PlayerResult(4, -21_474_836_660, 10_000),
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
