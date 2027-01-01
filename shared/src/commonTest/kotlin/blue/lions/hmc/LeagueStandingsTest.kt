// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.test.Test
import kotlin.test.assertEquals

class LeagueStandingsTest {
    private val players = listOf("C", "B", "E", "A", "D").associateWith { Player(it, it) }
    private val rule = MatchRule(INITIAL_RULE_ID, tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "Mリーグ")

    @Test
    fun `subtracts a recorded penalty once and ranks by the reduced total`() {
        val first = match("first", 1L, "ABCD", listOf(45000, 35000, 12000, 8000))
        val second = match("second", 2L, "ABCD", listOf(10000, 30000, 55000, 5000))
        val penalized = first.copy(seats = first.seats.map {
            if (it.player.id == "A") it.copy(penaltyInTenths = 200) else it
        })
        val results = calculateLeagueStandings(LeagueStandingsSource(players.values.toList(), listOf(penalized, second)))

        assertEquals(listOf("C", "B", "A", "E", "D"), results.rows.map { it.player.id })
        assertEquals(listOf(470L, 250L, 150L, 0L, -1070L), results.rows.map { it.pointsInTenths })
        assertEquals(listOf(2, 2, 2, 0, 2), results.rows.map { it.appearances })
    }

    @Test
    fun `totals results across days and preserves roster order for players at the same rank`() {
        val standings = calculateLeagueStandings(LeagueStandingsSource(
            players.values.toList(),
            listOf(
                match("first", 1L, "ABCD", listOf(45000, 30000, 15000, 10000)),
                match("second", 86_400_001L, "DCBA", listOf(45000, 30000, 15000, 10000)),
            ),
        ))

        assertEquals(2, standings.matchCount)
        assertEquals(listOf("A", "D", "E", "C", "B"), standings.rows.map { it.player.id })
        assertEquals(listOf(1, 1, 3, 4, 4), standings.rows.map { it.place })
        assertEquals(listOf(150L, 150L, 0L, -150L, -150L), standings.rows.map { it.pointsInTenths })
        assertEquals(listOf(2, 2, 0, 2, 2), standings.rows.map { it.appearances })
    }

    @Test
    fun `ties players on zero points regardless of appearances`() {
        val changedRule = rule.copy(points = PlacementPoints(60, 0, -10, -30))
        val standings = calculateLeagueStandings(LeagueStandingsSource(
            players.values.toList(),
            listOf(match("first", 1L, "ABCD", listOf(30000, 45000, 15000, 10000), changedRule)),
        ))

        assertEquals(listOf("B", "E", "A", "C", "D"), standings.rows.map { it.player.id })
        assertEquals(listOf(1, 2, 2, 4, 5), standings.rows.map { it.place })
        assertEquals(listOf(1, 0, 1, 1, 1), standings.rows.map { it.appearances })
    }

    @Test
    fun `gives every member first place when no matches have been saved`() {
        val standings = calculateLeagueStandings(LeagueStandingsSource(players.values.toList(), emptyList()))
        assertEquals(0, standings.matchCount)
        assertEquals(players.values.toList(), standings.rows.map { it.player })
        standings.rows.forEach {
            assertEquals(1, it.place)
            assertEquals(0, it.appearances)
            assertEquals(0L, it.pointsInTenths)
        }
    }

    @Test
    fun `returns no standings rows for a league without members or matches`() {
        assertEquals(LeagueStandings(0, emptyList()), calculateLeagueStandings(
            LeagueStandingsSource(emptyList(), emptyList()),
        ))
    }

    private fun match(id: String, time: Long, seats: String, scores: List<Int>, matchRule: MatchRule = rule) =
        SavedMatch(id, time, matchRule, Seat.entries.mapIndexed { index, seat ->
            SavedMatchSeat(seat, players.getValue(seats[index].toString()), scores[index])
        }.reversed())
}
