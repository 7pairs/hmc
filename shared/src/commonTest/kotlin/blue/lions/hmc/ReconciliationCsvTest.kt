// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlinx.datetime.TimeZone

class ReconciliationCsvTest {
    private val players = listOf(
        Player("a", "佐藤, \"東\""), Player("b", "B"), Player("c", "C"),
        Player("d", "D"), Player("e", "E"), Player("f", "F"),
    )
    private val time = Instant.parse("2027-04-18T07:00:00Z").toEpochMilliseconds()
    private val rule = MatchRule("old", tableSettledCalculation, PlacementPoints(50, 10, -10, -30), "旧ルール")
    private val league = LeagueSummary(INITIAL_LEAGUE_ID, "流王戦", 6, 2)
    private val matches = listOf(
        SavedMatch("a", time + 1000, rule, seats(listOf(0, 1, 2, 3)), playedAtMillis = time),
        SavedMatch("b", time, rule.copy(points = PlacementPoints(60, 10, -10, -40)), seats(listOf(1, 2, 4, 3))),
    )
    private val day = buildMatchHistory(matches.reversed(), TimeZone.of("Asia/Tokyo")).single()

    private fun seats(indices: List<Int>) = Seat.entries.mapIndexed { index, seat ->
        SavedMatchSeat(seat, players[indices[index]], listOf(23000, 73700, -600, 3900)[index])
    }

    @Test
    fun `writes numbered half games with fixed columns and stored rule values`() {
        val csv = buildReconciliationCsv(league.name, day, players)
        val rows = csv.bytes.decodeToString().split("\r\n")
        val header = "半荘番号,対局時刻,\"佐藤, \"\"東\"\" 席\",\"佐藤, \"\"東\"\" 素点\",\"佐藤, \"\"東\"\" 成績ポイント\",\"佐藤, \"\"東\"\" ペナルティ\"," +
            players.drop(1).flatMap { player ->
                listOf("席", "素点", "成績ポイント", "ペナルティ").map { "${player.name} $it" }
            }.joinToString(",")
        assertEquals("流王戦_2027-04-18.csv", csv.name)
        assertEquals(
            listOf(
                header,
                "1,16:00,東,23000,3.0,,南,73700,93.7,,西,-600,-60.6,,北,3900,-36.1,,,,,,,,,",
                "2,16:00,,,,,東,23000,3.0,,南,73700,103.7,,北,3900,-36.1,,西,-600,-70.6,,,,,",
            ),
            rows,
        )
    }

    @Test
    fun `writes penalties in their own player columns without changing the score`() {
        val first = matches.first().copy(seats = matches.first().seats.map {
            if (it.seat == Seat.EAST) it.copy(penaltyInTenths = 105) else it
        })
        val day = buildMatchHistory(listOf(first), TimeZone.of("Asia/Tokyo")).single()
        val rows = buildReconciliationCsv(league.name, day, listOf(players[3], players[0], players[4]))
            .bytes.decodeToString().split("\r\n")

        assertEquals("1,16:00,北,3900,-36.1,,東,23000,3.0,-10.5,,,,", rows[1])
    }

    @Test
    fun `quotes newlines and truncates names on a UTF8 boundary`() {
        val renamed = players.toMutableList().apply { this[0] = Player("a", "佐\r\n藤") }
        val csv = buildReconciliationCsv("/\\\u0000" + "選手".repeat(30) + "🌸".repeat(50), day, renamed)
        val text = csv.bytes.decodeToString(throwOnInvalidSequence = true)
        assertTrue(text.startsWith("半荘番号,対局時刻,\"佐\r\n藤 席\","))
        assertEquals("___" + "選手".repeat(30) + "🌸".repeat(10) + "_2027-04-18.csv", csv.name)
        assertTrue(csv.name.encodeToByteArray().size <= 240)
        assertEquals("a".repeat(225) + "_2027-04-18.csv", buildReconciliationCsv("a".repeat(225), day, players).name)
    }

    @Test
    fun `starts with roster order and applies saved IDs only in the selected league`() {
        val settings = mutableMapOf(league.id to listOf("b", "a", "unknown"))
        val storage = CsvOrderStorage({ settings[it].orEmpty() }, { id, ids -> settings[id] = ids })
        val renamed = players.map { if (it.id == "b") it.copy(name = "改名") else it }
        val export = CsvExportState(league, day, renamed, storage)
        assertEquals(listOf("b", "a", "c", "d", "e", "f"), export.players.map { it.id })
        assertEquals("改名", export.players.first().name)
        assertEquals(renamed, CsvExportState(league.copy(id = "other"), day, renamed, storage).players)
        assertTrue(export.move("f", 0))
        assertEquals("f", export.players.first().id)
        assertEquals(listOf("b", "a", "unknown"), settings[league.id])
    }

    @Test
    fun `keeps pending edits on failure and saves only the shared order once`() = immediate {
        val saved = mutableListOf<List<String>>()
        val export = CsvExportState(league, day, players, CsvOrderStorage({ emptyList() }, { _, ids -> saved += ids }))
        export.move("f", 0)
        export.share { CsvShareResult.FILE_FAILED }
        assertEquals(CsvShareResult.FILE_FAILED, export.error)
        export.share { CsvShareResult.MENU_FAILED }
        assertEquals(CsvShareResult.MENU_FAILED, export.error)
        assertTrue(saved.isEmpty())
        assertEquals("f", export.players.first().id)

        lateinit var result: Continuation<CsvShareResult>
        val job = start {
            export.share { csv ->
                assertTrue(csv.bytes.decodeToString().startsWith("半荘番号,対局時刻,F 席,"))
                suspendCoroutine { result = it }
            }
        }
        assertTrue(export.sharing)
        assertFalse(export.move("a", 0))
        export.share { error("A second share must not start while this one is pending") }
        assertTrue(saved.isEmpty())
        result.resume(CsvShareResult.OPENED)
        job.check()
        assertEquals(listOf(listOf("f", "a", "b", "c", "d", "e")), saved)
        assertEquals(null, export.error)
        assertFalse(export.sharing)
    }
    private fun immediate(block: suspend () -> Unit) = start(block).check()

    private fun start(block: suspend () -> Unit) = Completion().also { block.startCoroutine(it) }

    private class Completion : Continuation<Unit> {
        override val context = EmptyCoroutineContext
        private var result: Result<Unit>? = null

        override fun resumeWith(result: Result<Unit>) {
            this.result = result
        }

        fun check() = checkNotNull(result).getOrThrow()
    }
}
