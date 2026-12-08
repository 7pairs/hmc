// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

internal sealed interface HistoryLoad {
    data object Loading : HistoryLoad
    data object Failed : HistoryLoad
    data class Ready(val days: List<HistoryDay>) : HistoryLoad
}

internal data class HistoryDay(val date: LocalDate, val matches: List<HistoryMatch>)
internal data class HistoryListPosition(val index: Int = 0, val offset: Int = 0)

internal data class HistoryMatch(
    val saved: SavedMatch,
    val date: LocalDate,
    val time: String,
    val number: Int,
    val rows: List<ScoreResultRow>,
) {
    val id: String get() = saved.id

    val leaders: List<String>
        get() = rows.filter { it.place == 1 }.map { it.name }
}

internal fun buildMatchHistory(matches: List<SavedMatch>, timeZone: TimeZone): List<HistoryDay> =
    matches.sortedWith(compareBy(SavedMatch::playedAtMillis, SavedMatch::id))
        .map { match -> match to Instant.fromEpochMilliseconds(match.playedAtMillis).toLocalDateTime(timeZone) }
        .groupBy { (_, local) -> local.date }
        .entries.sortedByDescending { it.key }
        .map { (date, entries) ->
            val numbered = entries.mapIndexed { index, (match, local) ->
                HistoryMatch(match, date, local.hourMinute(), index + 1, match.resultRows())
            }
            HistoryDay(date, numbered.asReversed())
        }

internal fun LocalDate.label(): String = "${year}年${month.number}月${day}日"

private fun SavedMatch.resultRows(): List<ScoreResultRow> {
    check(rule.calculation == M_LEAGUE_CALCULATION)
    val bySeat = seats.associateBy { it.seat }
    val ordered = Seat.entries.map { bySeat.getValue(it) }
    val result = confirmValidScores(
        ordered.map { it.score },
        ordered.map { it.player.id },
        ordered.associate { it.player.id to it.player.name },
        rule.points,
    )
    check(result.rows.size == Seat.entries.size)
    return result.rows
}
