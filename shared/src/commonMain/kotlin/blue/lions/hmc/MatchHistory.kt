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
    data class Ready(val days: List<HistoryDay>, val members: List<Player>) : HistoryLoad
}

internal data class HistoryDay(val date: LocalDate, val matches: List<HistoryMatch>)
internal data class HistoryListPosition(val index: Int = 0, val offset: Int = 0)

internal enum class HistoryPlayerDisplay(val storedValue: String, val label: String) {
    HIDDEN("hidden", "表示しない"),
    TOP("top", "トップのみ"),
    ALL("all", "4人を着順で表示"),
}

internal class HistoryDisplayStorage(val read: () -> String?, val write: (String) -> Unit)

internal const val HISTORY_PLAYER_DISPLAY_KEY = "history_player_display"

internal data class HistorySeatResult(val saved: SavedMatchSeat, val result: PlayerResult)

internal data class HistoryMatch(
    val saved: SavedMatch,
    val date: LocalDate,
    val time: String,
    val number: Int,
    val seatResults: List<HistorySeatResult>,
) {
    val id: String get() = saved.id
    val rows: List<ScoreResultRow> = seatResults.map { (seat, result) ->
        ScoreResultRow(seat.player.name, formatScore(seat.score.toLong()), result.place, formatPoints(result.pointsInTenths))
    }

    val leaders: List<String>
        get() = playerRows(HistoryPlayerDisplay.TOP).map { it.name }

    fun playerRows(display: HistoryPlayerDisplay): List<ScoreResultRow> = when (display) {
        HistoryPlayerDisplay.HIDDEN -> emptyList()
        HistoryPlayerDisplay.TOP -> rows.filter { it.place == 1 }
        // The rows are in seat order, which the stable sort preserves for ties.
        HistoryPlayerDisplay.ALL -> rows.sortedBy { it.place }
    }
}

internal fun buildMatchHistory(matches: List<SavedMatch>, timeZone: TimeZone): List<HistoryDay> =
    matches.sortedWith(compareBy(SavedMatch::playedAtMillis, SavedMatch::id))
        .map { match -> match to Instant.fromEpochMilliseconds(match.playedAtMillis).toLocalDateTime(timeZone) }
        .groupBy { (_, local) -> local.date }
        .entries.sortedByDescending { it.key }
        .map { (date, entries) ->
            val numbered = entries.mapIndexed { index, (match, local) ->
                HistoryMatch(match, date, local.hourMinute(), index + 1, match.seatResults())
            }
            HistoryDay(date, numbered.asReversed())
        }

internal fun LocalDate.label(): String = "${year}年${month.number}月${day}日"

private fun SavedMatch.seatResults(): List<HistorySeatResult> {
    val ordered = seats.sortedBy { it.seat }
    val result = calculateMatchResults(
        ordered.map { it.score }.toRawScores(),
        rule.points,
        rule.method,
        remainingDeposits,
    )
    check(result is MatchResult.Success)
    return ordered.zip(result.players, ::HistorySeatResult)
}
