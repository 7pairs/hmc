// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class MatchDateTimeTest {
    @Test
    fun selectedDateCombinesWithTheTimeInTheEditorsZone() {
        val now = millis("2026-12-07T03:00:00Z")
        val editor = MatchDateEditor(TimeZone.of("Asia/Tokyo"), now, false)
        assertEquals(millis("2026-12-06T15:01:00Z"), editor.apply(LocalDate(2026, 12, 7), "0", "1", now))
        assertNull(editor.apply(LocalDate(2026, 12, 7), "12", "", now))
        assertNull(editor.apply(LocalDate(2026, 12, 7), "12", "60", now))
        assertNull(editor.apply(LocalDate(2026, 12, 7), "12", "01", now))
        assertEquals(FUTURE_MATCH_DATE, editor.error)
    }

    @Test
    fun rejectsSkippedTimesAndUsesTheEarlierInstantForAnOverlap() {
        val now = millis("2026-12-07T03:00:00Z")
        val editor = MatchDateEditor(TimeZone.of("America/New_York"), now, false)
        assertNull(editor.apply(LocalDate(2026, 3, 8), "2", "30", now))
        assertNotNull(editor.error)
        assertEquals(millis("2026-11-01T05:30:00Z"), editor.apply(LocalDate(2026, 11, 1), "1", "30", now))
    }

    @Test
    fun applyingTheSameTimeKeepsSecondsAndTheOriginalSideOfAnOverlap() {
        val original = millis("2026-11-01T06:30:44.002Z")
        val editor = MatchDateEditor(TimeZone.of("America/New_York"), original, true)
        assertEquals(original, editor.apply(LocalDate(2026, 11, 1), "1", "30", original))
    }

    private fun millis(iso: String) = Instant.parse(iso).toEpochMilliseconds()
}
