// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class MatchHistoryTest {
    private val tokyo = TimeZone.of("Asia/Tokyo")
    private val standardRule = MatchRule(INITIAL_RULE_ID, tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "Mリーグ")

    @Test
    fun `history restores deposits only for the saved setting that accepts them`() {
        val first = saved("first", "2026-11-28T14:59:00Z")
        val calculation = calculationFromStorage(M_LEAGUE_V2_CALCULATION)
        val copy = standardRule.copy(id = "copy", calculation = calculation)
        val noDeposits = first.copy(id = "zero", rule = copy)
        val input = listOf(10_700, 29_100, 29_100, 29_100)
        val deposits = first.copy(
            id = "with-deposits", rule = copy,
            seats = first.seats.mapIndexed { index, seat -> seat.copy(score = input[index]) },
        )
        val details = buildMatchHistory(listOf(first, noDeposits, deposits), tokyo).single().matches.associateBy { it.id }
        assertEquals(null, details.getValue(first.id).saved.remainingDeposits)
        assertEquals(0, details.getValue(noDeposits.id).saved.remainingDeposits)
        assertEquals(2, details.getValue(deposits.id).saved.remainingDeposits)
        val settled = details.getValue(deposits.id).rows
        assertEquals(listOf("10,700", "29,900", "29,700", "29,700"), settled.map { it.score })
        assertEquals(listOf(4, 1, 1, 1), settled.map { it.place })
    }

    @Test
    fun `groups matches by local date and numbers them from the oldest match each day`() {
        val days = buildMatchHistory(
            listOf(
                saved("03", "2026-11-28T14:30:00Z"),
                saved("next-day", "2026-11-28T15:01:00Z"),
                saved("02", "2026-11-28T14:20:00Z"),
                saved("01", "2026-11-28T14:59:00Z"),
                saved("05", "2026-11-28T14:10:00Z"),
                saved("04", "2026-11-28T14:40:00Z"),
            ), tokyo,
        )
        assertEquals(listOf(LocalDate(2026, 11, 29), LocalDate(2026, 11, 28)), days.map { it.date })
        assertEquals(1, days.first().matches.single().number)
        assertEquals("00:01", days.first().matches.single().time)
        assertEquals(
            listOf("01" to 5, "04" to 4, "03" to 3, "02" to 2, "05" to 1),
            days.last().matches.map { it.id to it.number },
        )
        assertEquals("23:59", days.last().matches.first().time)
    }

    @Test
    fun `uses the time played to date and number matches`() {
        val earlier = saved("earlier", "2026-12-07T03:00:00Z").copy(
            playedAtMillis = Instant.parse("2026-12-06T10:31:00Z").toEpochMilliseconds(),
        )
        val later = saved("later", "2026-12-07T02:00:00Z").copy(
            playedAtMillis = Instant.parse("2026-12-06T12:43:00Z").toEpochMilliseconds(),
        )
        val day = buildMatchHistory(listOf(later, earlier), tokyo).single()
        assertEquals(LocalDate(2026, 12, 6), day.date)
        assertEquals(listOf("later" to 2, "earlier" to 1), day.matches.map { it.id to it.number })
        assertEquals("21:43", day.matches.first().time)
    }

    @Test
    fun `numbers matches in ID order when they were played at the same time`() {
        val time = "2026-11-28T14:59:00Z"
        val matches = listOf(
            saved("b", time),
            saved("a", time).let { it.copy(savedAtMillis = it.savedAtMillis + 60_000L) },
        )
        val chronology = buildMatchHistory(matches, tokyo)
        assertEquals(chronology, buildMatchHistory(matches.reversed(), tokyo))
        assertEquals(listOf("b" to 2, "a" to 1), chronology.single().matches.map { it.id to it.number })
    }

    @Test
    fun `uses the saved rule and current player names for tied leaders and match details`() {
        val saved = saved(
            "match", "2026-11-28T14:59:00Z",
            standardRule.copy(id = "older", points = PlacementPoints(60, 10, -10, -60)),
        )
        val result = buildMatchHistory(listOf(saved.copy(seats = saved.seats.reversed())), tokyo)
            .single().matches.single()
        assertEquals(listOf("A changed", "C"), result.leaders)
        assertEquals(listOf("A changed", "C"), result.playerRows(HistoryPlayerDisplay.TOP).map { it.name })
        assertEquals(emptyList(), result.playerRows(HistoryPlayerDisplay.HIDDEN))
        assertEquals(
            listOf("A changed" to 1, "C" to 1, "D" to 3, "B" to 4),
            result.playerRows(HistoryPlayerDisplay.ALL).map { it.name to it.place },
        )
        assertEquals(listOf("A changed", "B", "C", "D"), result.rows.map { it.name })
        assertEquals(listOf("35,000", "10,000", "35,000", "20,000"), result.rows.map { it.score })
        assertEquals(listOf(1, 4, 1, 3), result.rows.map { it.place })
        assertEquals(listOf("+40.0 pt", "-80.0 pt", "+40.0 pt", "-20.0 pt"), result.rows.map { it.points })
    }

    private fun saved(id: String, time: String, rule: MatchRule = standardRule) =
        SavedMatch(
            id, Instant.parse(time).toEpochMilliseconds(), rule,
            listOf(
                SavedMatchSeat(Seat.EAST, Player("a", "A changed"), 35000),
                SavedMatchSeat(Seat.SOUTH, Player("b", "B"), 10000),
                SavedMatchSeat(Seat.WEST, Player("c", "C"), 35000),
                SavedMatchSeat(Seat.NORTH, Player("d", "D"), 20000),
            ),
        )
}
