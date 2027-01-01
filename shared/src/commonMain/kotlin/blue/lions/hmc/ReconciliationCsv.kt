// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class ReconciliationCsv(val name: String, val bytes: ByteArray)

internal enum class CsvShareResult { OPENED, FILE_FAILED, MENU_FAILED }

internal class CsvOrderStorage(
    val read: (leagueId: String) -> List<String>,
    val write: (leagueId: String, playerIds: List<String>) -> Unit,
)

internal const val CSV_ORDER_KEY_PREFIX = "reconciliation_csv_order:"

internal class CsvExportState(
    val league: LeagueSummary,
    val day: HistoryDay,
    members: List<Player>,
    private val orderStorage: CsvOrderStorage?,
) {
    private val membersById = members.associateBy { it.id }
    private val previousOrder = orderStorage?.read?.invoke(league.id).orEmpty()
    var players by mutableStateOf(
        (previousOrder + members.map { it.id }).distinct().mapNotNull(membersById::get),
    )
        private set
    var sharing by mutableStateOf(false)
        private set
    var error by mutableStateOf<CsvShareResult?>(null)
        private set

    fun move(playerId: String, to: Int): Boolean {
        val from = players.indexOfFirst { it.id == playerId }
        if (sharing || from < 0 || to !in players.indices || from == to) return false
        players = players.toMutableList().apply { add(to, removeAt(from)) }
        return true
    }

    suspend fun share(open: suspend (ReconciliationCsv) -> CsvShareResult) {
        if (sharing) return
        sharing = true
        error = null
        try {
            val result = open(buildReconciliationCsv(league.name, day, players))
            if (result == CsvShareResult.OPENED) {
                orderStorage?.write?.invoke(league.id, players.map { it.id })
            } else {
                error = result
            }
        } finally {
            sharing = false
        }
    }
}

private val playerColumns = listOf("席", "素点", "成績ポイント", "ペナルティ")
private val absentPlayerColumns = List(playerColumns.size) { "" }

internal fun buildReconciliationCsv(leagueName: String, day: HistoryDay, players: List<Player>): ReconciliationCsv {
    val text = buildString {
        appendCsvRow(listOf("半荘番号", "対局時刻") + players.flatMap { player ->
            playerColumns.map { "${player.name} $it" }
        })
        for (match in day.matches.asReversed()) {
            val resultsByPlayer = match.seatResults.associateBy { it.saved.player.id }
            append("\r\n")
            appendCsvRow(listOf(match.number.toString(), match.time) + players.flatMap { player ->
                val result = resultsByPlayer[player.id]
                if (result == null) absentPlayerColumns else listOf(
                    scoreSeatNames[result.saved.seat.ordinal],
                    result.result.score.toString(),
                    formatDecimalPoints(result.result.pointsInTenths),
                    result.saved.penaltyInTenths?.let { formatDecimalPoints(-it.toLong()) }.orEmpty(),
                )
            })
        }
    }
    return ReconciliationCsv(csvFileName(leagueName, "_${day.date}.csv"), text.encodeToByteArray())
}

private fun StringBuilder.appendCsvRow(fields: List<String>) {
    fields.joinTo(this, separator = ",") { field ->
        if (field.any { it == ',' || it == '"' || it == '\r' || it == '\n' }) {
            "\"${field.replace("\"", "\"\"")}\""
        } else {
            field
        }
    }
}

private fun csvFileName(leagueName: String, suffix: String): String = buildString {
    var bytesRemaining = 240 - suffix.encodeToByteArray().size
    var index = 0
    while (index < leagueName.length) {
        val first = leagueName[index]
        val width = if (first.isHighSurrogate() && leagueName.getOrNull(index + 1)?.isLowSurrogate() == true) 2 else 1
        val character = if (first == '/' || first == '\\' || first.isISOControl()) {
            "_"
        } else {
            leagueName.substring(index, index + width)
        }
        val size = character.encodeToByteArray().size
        if (size > bytesRemaining) break
        append(character)
        bytesRemaining -= size
        index += width
    }
    append(suffix)
}
