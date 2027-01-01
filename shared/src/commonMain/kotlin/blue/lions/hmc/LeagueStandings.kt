// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

internal sealed interface StandingsLoad {
    data object Loading : StandingsLoad
    data object Failed : StandingsLoad
    data class Ready(val result: LeagueStandings) : StandingsLoad
}

internal data class LeagueStandings(val matchCount: Int, val rows: List<LeagueStanding>)

internal data class LeagueStanding(
    val player: Player,
    val place: Int,
    val appearances: Int,
    val pointsInTenths: Long,
)

private class LeagueTotal(val player: Player) {
    var appearances = 0
    var pointsInTenths = 0L
}

internal fun calculateLeagueStandings(source: LeagueStandingsSource): LeagueStandings {
    val totals = source.members.map(::LeagueTotal)
    val totalsById = totals.associateBy { it.player.id }
    for (match in source.matches) {
        val bySeat = match.seats.associateBy { it.seat }
        val seats = Seat.entries.map { bySeat.getValue(it) }
        val scores = RawScores(seats[0].score, seats[1].score, seats[2].score, seats[3].score)
        val result = calculateMatchResults(scores, match.rule.points, match.rule.calculation, match.remainingDeposits)
        check(result is MatchResult.Success) { "Cannot calculate saved match ${match.id}" }
        seats.forEachIndexed { index, seat ->
            val total = totalsById.getValue(seat.player.id)
            total.appearances++
            total.pointsInTenths += result.players[index].pointsInTenths - (seat.penaltyInTenths ?: 0).toLong()
        }
    }

    var place = 0
    var previousPoints: Long? = null
    val rows = totals.sortedByDescending { it.pointsInTenths }.mapIndexed { index, total ->
        if (total.pointsInTenths != previousPoints) place = index + 1
        previousPoints = total.pointsInTenths
        LeagueStanding(total.player, place, total.appearances, total.pointsInTenths)
    }
    return LeagueStandings(source.matches.size, rows)
}
