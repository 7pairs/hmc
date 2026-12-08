// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

internal const val FUTURE_MATCH_DATE = "未来の対局日時は指定できません。"

internal fun Long.matchLocalTime(timeZone: TimeZone): LocalDateTime =
    Instant.fromEpochMilliseconds(this).toLocalDateTime(timeZone)

internal fun LocalDateTime.hourMinute(): String =
    "${hour.toString().padStart(2, '0')}:${minute.toString().padStart(2, '0')}"

internal fun LocalDateTime.matchDateLabel(): String = "${date.label()} ${hourMinute()}"

internal class MatchDateEditor(
    val timeZone: TimeZone,
    private val initialMillis: Long,
    private val keepInitialInstant: Boolean,
) {
    val initial = initialMillis.matchLocalTime(timeZone)
    var error by mutableStateOf<String?>(null)
        private set

    fun apply(date: LocalDate?, hours: String, minutes: String, now: Long): Long? {
        val hour = hours.toIntOrNull()
        val minute = minutes.toIntOrNull()
        if (date == null) {
            error = "日付を選んでください。"
            return null
        }
        if (hour == null || hour !in 0..23 || minute == null || minute !in 0..59) {
            error = "時は0〜23、分は0〜59で入力してください。"
            return null
        }
        val local = LocalDateTime(date.year, date.month, date.day, hour, minute)
        val millis = if (keepInitialInstant && date == initial.date &&
            hour == initial.hour && minute == initial.minute
        ) {
            initialMillis
        } else {
            // The conversion chooses the earlier instant on overlaps. A gap won't round trip.
            val instant = local.toInstant(timeZone)
            if (instant.toLocalDateTime(timeZone) != local) {
                error = "その日時は端末のタイムゾーンに存在しません。"
                return null
            }
            instant.toEpochMilliseconds()
        }
        error = if (millis > now) FUTURE_MATCH_DATE else null
        return millis.takeIf { error == null }
    }
}
