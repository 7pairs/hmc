// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal const val PENALTY_INPUT_ERROR = "減点は0.1以上214748364.7以下の数を小数1桁までで入力してください。"

private val penaltyPattern = Regex("[0-9]+(?:\\.[0-9])?")

internal fun parsePenalty(text: String): Int? {
    if (!penaltyPattern.matches(text)) return null
    val whole = text.substringBefore('.').toIntOrNull() ?: return null
    val fraction = text.substringAfter('.', "0").single().digitToInt()
    val tenths = whole.toLong() * 10 + fraction
    return tenths.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
}

internal class PenaltyDraft(initial: Map<String, String> = emptyMap(), expanded: Boolean = initial.isNotEmpty()) {
    var texts by mutableStateOf(initial)
        private set
    var expanded by mutableStateOf(expanded)
        private set
    var invalidPlayers by mutableStateOf(emptySet<String>())
        private set

    fun text(playerId: String): String = texts[playerId].orEmpty()

    fun change(playerId: String, text: String) {
        texts = if (text.isEmpty()) texts - playerId else texts + (playerId to text)
        invalidPlayers = invalidPlayers - playerId
    }

    fun toggle() { expanded = !expanded }

    fun validate(playerIds: Collection<String>): Boolean {
        invalidPlayers = playerIds.filterTo(mutableSetOf()) { id ->
            val text = text(id)
            text.isNotEmpty() && parsePenalty(text) == null
        }
        if (invalidPlayers.isNotEmpty()) expanded = true
        return invalidPlayers.isEmpty()
    }

    fun reset() {
        texts = emptyMap()
        invalidPlayers = emptySet()
        expanded = false
    }
}
