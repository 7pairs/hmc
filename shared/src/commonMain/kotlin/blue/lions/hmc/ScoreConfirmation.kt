// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import kotlin.math.abs

internal val scoreSeatNames = listOf("東", "南", "西", "北")

private val scoreInputPattern = Regex("-?[0-9]*")

internal data class ScoreResultRow(
    val name: String,
    val score: String,
    val place: Int,
    val points: String,
)

internal data class ScoreConfirmation(
    val fieldErrors: List<String?> = List(scoreSeatNames.size) { null },
    val calculationError: String? = null,
    val rows: List<ScoreResultRow> = emptyList(),
    val playerErrors: List<String?> = List(scoreSeatNames.size) { null },
    val depositError: String? = null,
) {
    fun afterEdits(
        editedScores: List<Boolean>,
        editedPlayers: List<Boolean>,
    ): ScoreConfirmation {
        val scoresChanged = editedScores.any { it }
        val playersChanged = editedPlayers.any { it }
        if (!scoresChanged && !playersChanged) return this

        return ScoreConfirmation(
            fieldErrors = fieldErrors.mapIndexed { index, error -> error.takeUnless { editedScores[index] } },
            calculationError = calculationError.takeUnless { scoresChanged },
            playerErrors = playerErrors.mapIndexed { index, error -> error.takeUnless { editedPlayers[index] } },
            depositError = depositError,
        )
    }
}

internal fun isScoreInput(text: CharSequence): Boolean = scoreInputPattern.matches(text)
internal fun isDepositInput(text: CharSequence): Boolean = text.all { it in '0'..'9' }

private const val INVALID_DEPOSIT = "残り供託は0以上の整数で入力してください。"

internal fun assignPlayer(players: List<String?>, seat: Int, player: String): List<String?> {
    if (players[seat] == player) return players
    val previousSeat = players.indexOf(player)
    return players.toMutableList().apply {
        if (previousSeat >= 0) this[previousSeat] = players[seat]
        this[seat] = player
    }
}

internal fun confirmScoreFields(inputs: List<String>, players: List<String?>, deposit: String? = null): ScoreConfirmation? {
    val playerCounts = players.filterNotNull().groupingBy { it }.eachCount()
    val playerErrors = players.map { player ->
        when {
            player == null -> "選手を選んでください。"
            playerCounts.getValue(player) > 1 -> "同じ選手が複数の席に割り当てられています。"
            else -> null
        }
    }
    val fieldErrors = inputs.map { input ->
        when {
            input.isEmpty() -> "素点を入力してください。"
            input.toIntOrNull() == null -> "素点を点単位の整数で入力してください。"
            else -> null
        }
    }
    val depositError = when {
        deposit == null -> null
        deposit.isEmpty() -> "残り供託の本数を入力してください。残っていない場合は0を入力してください。"
        !isDepositInput(deposit) || deposit.toIntOrNull() == null -> INVALID_DEPOSIT
        else -> null
    }
    if (playerErrors.any { it != null } || fieldErrors.any { it != null } || depositError != null) {
        return ScoreConfirmation(fieldErrors = fieldErrors, playerErrors = playerErrors, depositError = depositError)
    }

    return null
}

internal fun confirmValidScores(
    scores: List<Int>,
    players: List<String?>,
    names: Map<String, String>,
    points: PlacementPoints,
    calculation: MatchCalculation = MatchCalculation.M_LEAGUE,
    deposits: Int? = null,
): ScoreConfirmation {
    return when (val result = calculateMatchResults(scores.toRawScores(), points, calculation, deposits)) {
        is MatchResult.Failure -> ScoreConfirmation(calculationError = result.reason.message(calculation))
        is MatchResult.Success -> ScoreConfirmation(rows = result.players.mapIndexed { index, player ->
            ScoreResultRow(
                name = names.getValue(checkNotNull(players[index])),
                score = formatScore(scores[index].toLong()),
                place = player.place,
                points = formatPoints(player.pointsInTenths),
            )
        })
    }
}

private fun MatchFailureReason.message(calculation: MatchCalculation): String = when (this) {
    MatchFailureReason.INVALID_SCORE_INCREMENT -> "素点は100点刻みで入力してください。"
    MatchFailureReason.INVALID_DEPOSIT_COUNT -> INVALID_DEPOSIT
    MatchFailureReason.INVALID_SCORE_TOTAL -> {
        val input = if (calculation.keepsDeposits) "4人の素点と残り供託" else "4人の素点"
        "${input}の合計を${formatScore(calculation.expectedTotal)}点にしてください。"
    }
    MatchFailureReason.UNSUPPORTED_TIE -> "3人以上が同点の半荘は紙に記録してください。"
}

internal fun formatScore(score: Long): String {
    val sign = if (score < 0) "-" else ""
    val digits = score.toString().removePrefix("-")
    val grouped = digits.reversed().chunked(3).joinToString(",").reversed()
    return sign + grouped
}

internal fun formatPoints(tenths: Long): String =
    (if (tenths > 0) "+" else "") + formatDecimalPoints(tenths) + " pt"

internal fun formatDecimalPoints(tenths: Long): String =
    (if (tenths < 0) "-" else "") + "${abs(tenths / 10)}.${abs(tenths % 10)}"
