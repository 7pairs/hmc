// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun MatchHistoryScreen(state: ChronicleState, scope: CoroutineScope) {
    val selected = state.selectedHistoryMatch
    val correction = state.correction
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(state.deletionSucceeded) {
        if (state.deletionSucceeded) {
            snackbars.showSnackbar("半荘を削除しました", duration = SnackbarDuration.Short)
            state.dismissDeletionSuccess()
        }
    }
    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        MatchHistoryContent(state, scope)
        SnackbarHost(snackbars, Modifier.align(Alignment.BottomCenter))
    }
    if (selected != null && correction == null && state.showDeletionConfirmation) {
        AlertDialog(
            onDismissRequest = state::dismissDeletionConfirmation,
            title = { Text("半荘を削除しますか？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${selected.date.label()} ${selected.number}半荘目 ${selected.time}")
                    Text("削除すると元に戻せません。")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { scope.launch { state.deleteHistoryMatch() } },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("削除する")
                }
            },
            dismissButton = {
                TextButton(onClick = state::dismissDeletionConfirmation) { Text("キャンセル") }
            },
        )
    }
}

@Composable
private fun MatchHistoryContent(state: ChronicleState, scope: CoroutineScope) {
    val export = state.csvExport
    if (export != null) {
        ReconciliationCsvScreen(export, scope, state::cancelCsvExport)
        return
    }
    val selected = state.selectedHistoryMatch
    val correction = state.correction
    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                enabled = state.deletionState?.isBusy != true &&
                    correction?.state !in setOf(CorrectionState.SAVING, CorrectionState.CHECKING, CorrectionState.RELOADING),
                onClick = { scope.launch { state.back() } },
            ) { Text("戻る") }
            Text(
                when {
                    correction != null -> "半荘の訂正"
                    selected != null -> "半荘の詳細"
                    else -> "半荘履歴"
                },
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
        }
        HorizontalDivider()

        if (selected != null && correction != null) {
            CorrectionStatus(correction.state, state, scope)
            HistoryCorrection(correction, state, scope)
        } else if (selected != null) {
            state.deletionState?.let { DeletionStatus(it, state, scope) }
            HistoryDetails(selected, state, scope)
        } else {
            MatchHistoryListing(state, scope)
        }
    }
}

@Composable
private fun MatchHistoryListing(state: ChronicleState, scope: CoroutineScope) {
    val history = state.history
    val days = (history as? HistoryLoad.Ready)?.days.orEmpty()
    val listState = if (days.isNotEmpty()) {
        val position = state.historyListPosition
        rememberLazyListState(position.index, position.offset)
    } else {
        null
    }
    val display = state.historyPlayerDisplay
    var displayAnchor by remember { mutableStateOf<String?>(null) }
    HistoryPlayerDisplaySelector(display) { choice ->
        if (choice != display) {
            displayAnchor = displayAnchor ?: listState?.layoutInfo?.visibleMatches()?.firstOrNull()?.key as? String
            state.selectHistoryPlayerDisplay(choice)
        }
    }

    when (history) {
        HistoryLoad.Loading -> {
            CircularProgressIndicator(Modifier.padding(16.dp))
            return
        }
        HistoryLoad.Failed -> {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("半荘履歴を読み込めませんでした。", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { scope.launch { state.retryHistory() } }) {
                    Text("読み込み直す")
                }
            }
            return
        }
        is HistoryLoad.Ready -> Unit
    }
    if (listState == null) {
        Text("保存済みの半荘はありません", modifier = Modifier.padding(16.dp))
        return
    }

    val returnId = state.historyReturnMatchId
    val dateContentType = "date" to display
    LaunchedEffect(returnId, displayAnchor, display, days) {
        val anchorKey = returnId?.let { "match:$it" } ?: displayAnchor ?: return@LaunchedEffect
        // Item types identify the display mode used for this layout, even if only a date is visible.
        val layout = snapshotFlow { listState.layoutInfo }.first { info ->
            info.visibleItemsInfo.any { it.contentType == display || it.contentType == dateContentType }
        }
        if (layout.visibleMatches().none { it.key == anchorKey }) {
            val matchId = anchorKey.removePrefix("match:")
            var headerIndex = 0
            for (day in days) {
                val matchIndex = day.matches.indexOfFirst { it.id == matchId }
                if (matchIndex >= 0) {
                    listState.scrollToItem(headerIndex + 1 + matchIndex)
                    break
                }
                headerIndex += 1 + day.matches.size
            }
        }
        displayAnchor = null
        returnId?.let(state::finishHistoryReturn)
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
        for ((date, matches) in days) {
            item(key = "date:$date", contentType = dateContentType) {
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            date.label(),
                            modifier = Modifier.weight(1f).semantics { heading() },
                            style = MaterialTheme.typography.titleSmall,
                        )
                        TextButton(onClick = {
                            state.openCsvExport(
                                date,
                                HistoryListPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset),
                            )
                        }) { Text("CSVを出力") }
                    }
                }
            }
            items(matches, key = { "match:${it.id}" }, contentType = { display }) { match ->
                HistoryMatchRow(match, display) {
                    state.openHistoryMatch(
                        match.id,
                        HistoryListPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset),
                    )
                }
            }
        }
    }
}

private fun LazyListLayoutInfo.visibleMatches() = visibleItemsInfo.filter { item ->
    (item.key as? String)?.startsWith("match:") == true &&
        item.offset < viewportEndOffset && item.offset + item.size > viewportStartOffset
}

@Composable
private fun HistoryPlayerDisplaySelector(display: HistoryPlayerDisplay, onSelect: (HistoryPlayerDisplay) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("選手名の表示", Modifier.padding(end = 12.dp))
            Text(display.label, Modifier.weight(1f))
            Text("▾", Modifier.clearAndSetSemantics {})
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (choice in HistoryPlayerDisplay.entries) {
                DropdownMenuItem(
                    modifier = Modifier.semantics { selected = choice == display },
                    text = { Text(choice.label) },
                    trailingIcon = if (choice == display) {
                        { Text("✓", Modifier.clearAndSetSemantics {}) }
                    } else null,
                    onClick = {
                        expanded = false
                        onSelect(choice)
                    },
                )
            }
        }
    }
}

@Composable
private fun HistoryMatchRow(match: HistoryMatch, display: HistoryPlayerDisplay, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text("${match.number}半荘目　${match.time}", style = MaterialTheme.typography.titleMedium)
            when (display) {
                HistoryPlayerDisplay.HIDDEN -> Unit
                HistoryPlayerDisplay.TOP -> {
                    val leaders = match.leaders
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (leaders.size == 1) "1位" else "同着1位",
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Column(Modifier.weight(1f)) {
                            leaders.forEach { Text(it) }
                        }
                    }
                }
                HistoryPlayerDisplay.ALL -> for (player in match.playerRows(display)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("${player.place}位", color = MaterialTheme.colorScheme.primary)
                        Text(player.name, Modifier.weight(1f))
                    }
                }
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun HistoryDetails(match: HistoryMatch, state: ChronicleState, scope: CoroutineScope) {
    val actionsEnabled = state.deletionState == null && !state.showDeletionConfirmation
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("${match.date.label()}　${match.number}半荘目　${match.time}", style = MaterialTheme.typography.titleMedium)
            Text("適用ルール ${match.saved.rule.displayName}")
            match.saved.remainingDeposits?.let { Text("残り供託 ${it}本") }
        }
        if (state.correctionSaved) item { Text("訂正を保存しました") }
        items(Seat.entries, key = { it.name }) { seat ->
            val row = match.rows[seat.ordinal]
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${scoreSeatNames[seat.ordinal]}　${row.name}", style = MaterialTheme.typography.titleMedium)
                Text("${row.score} 点　${row.place}位　${row.points}")
                match.seatResults[seat.ordinal].saved.penaltyInTenths?.let {
                    Text("ペナルティ ${formatPoints(-it.toLong())}")
                }
                HorizontalDivider()
            }
        }
        item {
            OutlinedButton(onClick = { scope.launch { state.openCorrection() } }, enabled = actionsEnabled) { Text("半荘を訂正") }
        }
        item {
            TextButton(
                onClick = state::openDeletionConfirmation,
                enabled = actionsEnabled,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) {
                Text("半荘を削除")
            }
        }
    }
}

@Composable
private fun DeletionStatus(status: DeletionState, state: ChronicleState, scope: CoroutineScope) {
    val message = when (status) {
        DeletionState.DELETING -> "半荘を削除中"
        DeletionState.CHECKING -> "削除結果を確認中"
        DeletionState.RELOADING -> "半荘を読み込み中"
        DeletionState.RETRY -> "半荘を削除できませんでした。"
        DeletionState.UNKNOWN -> "削除結果を確認できませんでした。"
        DeletionState.CONFLICT -> "半荘の記録が更新されました。"
        DeletionState.RELOAD_FAILED -> "半荘を読み込めませんでした。"
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(message, color = if (status.isBusy) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
        when (status) {
            DeletionState.RETRY -> OutlinedButton(onClick = state::openDeletionConfirmation) {
                Text("もう一度削除する")
            }
            DeletionState.UNKNOWN -> OutlinedButton(onClick = { scope.launch { state.reconcileDeletion() } }) {
                Text("削除結果を確認")
            }
            DeletionState.CONFLICT, DeletionState.RELOAD_FAILED ->
                OutlinedButton(onClick = { scope.launch { state.reopenAfterDeletionConflict() } }) {
                    Text("半荘を開き直す")
                }
            DeletionState.DELETING, DeletionState.CHECKING, DeletionState.RELOADING -> Unit
        }
    }
}

@Composable
private fun HistoryCorrection(
    editor: MatchCorrectionState,
    state: ChronicleState,
    scope: CoroutineScope,
) {
    val focusManager = LocalFocusManager.current
    val confirmation = editor.visibleConfirmation
    Column(
        modifier = Modifier.fillMaxWidth()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("${editor.originalNumber}半荘目", style = MaterialTheme.typography.titleMedium)
        RuleSelector("適用ルール", editor.rule, editor.ruleOptions, editor.canEdit, editor::selectRule, allowOlder = true) {
            scope.launch { state.retryCorrectionRules() }
        }
        if (editor.ruleChanged) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                shape = MaterialTheme.shapes.medium,
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("適用ルールを変更しました", style = MaterialTheme.typography.titleSmall)
                    Text("変更前のルール ${editor.originalRule.displayName}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text(editor.playedAtMillis.matchLocalTime(editor.timeZone).matchDateLabel())
        TextButton(enabled = editor.canEdit, onClick = {
            focusManager.clearFocus()
            state.openDateEditor()
        }) { Text("日時を変更") }
        Text("選手を入れ替えても、素点は席に残ります。")
        ScoreFields(editor.fields, editor.seats, editor.candidates, editor.canEdit, confirmation, editor::select)
        editor.depositText?.let { deposit ->
            DepositField(
                deposit, editor.canEdit, confirmation.depositError, editor::changeDeposit,
                hint = "残っていない場合は0を入力してください。".takeIf { deposit.isEmpty() },
            )
            if (editor.rule.calculation.showsDepositSettlementHint) Text(DEPOSIT_SETTLEMENT_HINT)
        }
        PenaltyFields(editor.penalties, editor.seats, editor.candidates, editor.canEdit, editor::changePenalty)
        Button(enabled = editor.canEdit, onClick = {
            focusManager.clearFocus()
            editor.confirm()
        }) { Text("成績を確認") }

        ScoreResults(confirmation)
        editor.departingPenaltyError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (editor.dateSaveError) Text(FUTURE_MATCH_DATE, color = MaterialTheme.colorScheme.error)
        if (editor.ruleChanged) Text("適用ルールを${editor.rule.displayName}に変更して保存します。")
        Button(enabled = editor.canSave, onClick = {
            focusManager.clearFocus()
            scope.launch { state.saveCorrection() }
        }) { Text("訂正を保存") }
    }

    if (editor.showDiscard) {
        AlertDialog(
            onDismissRequest = state::dismissCorrectionDiscard,
            title = { Text("変更を破棄しますか？") },
            text = { Text("入力した訂正は保存されません。") },
            confirmButton = {
                TextButton(onClick = state::discardCorrection) { Text("破棄する") }
            },
            dismissButton = {
                TextButton(onClick = state::dismissCorrectionDiscard) { Text("編集を続ける") }
            },
        )
    }
    if (editor.showPenaltyConfirmation) {
        PenaltyCorrectionConfirmation(editor) {
            if (editor.confirmPenalties()) scope.launch { state.saveCorrection() }
        }
    }
}

@Composable
private fun PenaltyCorrectionConfirmation(editor: MatchCorrectionState, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = editor::dismissPenalties,
        title = { Text("減点の扱いを確認") },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (penalty in editor.departingPenalties) {
                    val id = penalty.player.id
                    val amount = formatPoints(-penalty.amount.toLong())
                    val selected = editor.penaltyChoices[id]
                    var menuOpen by remember(id) { mutableStateOf(false) }
                    Text("${penalty.player.name} $amount")
                    Box {
                        OutlinedButton(onClick = { menuOpen = true }) {
                            Text(when {
                                selected != null -> "${editor.penaltyTargets.first { it.id == selected }.name} に $amount"
                                id in editor.penaltyChoices -> "減点を取り消す"
                                else -> "減点の扱いを選ぶ"
                            })
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(text = { Text("減点を取り消す") }, onClick = {
                                editor.choosePenalty(id, null)
                                menuOpen = false
                            })
                            if (penalty.canTransfer) {
                                for (target in editor.penaltyTargets) {
                                    val hasPenalty = editor.penalties.text(target.id).isNotEmpty()
                                    val taken = editor.penaltyChoices.any { it.key != id && it.value == target.id }
                                    DropdownMenuItem(
                                        text = { Text(if (hasPenalty) "${target.name}（入力欄を空にしてください）"
                                            else "${target.name} に付け直す") },
                                        enabled = !hasPenalty && !taken,
                                        onClick = {
                                            editor.choosePenalty(id, target.id)
                                            menuOpen = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = editor.canConfirmPenalties) { Text("訂正を保存") } },
        dismissButton = { TextButton(onClick = editor::dismissPenalties) { Text("キャンセル") } },
    )
}

@Composable
private fun CorrectionStatus(status: CorrectionState, state: ChronicleState, scope: CoroutineScope) {
    if (status == CorrectionState.EDITING) return
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        when (status) {
            CorrectionState.EDITING -> Unit
            CorrectionState.SAVING -> Text("保存中")
            CorrectionState.CHECKING -> Text("保存結果を確認中")
            CorrectionState.RELOADING -> Text("半荘を読み込み中")
            CorrectionState.RETRY -> Text(
                "訂正を保存できませんでした。もう一度お試しください。",
                color = MaterialTheme.colorScheme.error,
            )
            CorrectionState.UNKNOWN -> {
                Text("保存結果を確認できませんでした。", color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { scope.launch { state.reconcileCorrection() } }) {
                    Text("保存結果を確認")
                }
            }
            CorrectionState.CONFLICT, CorrectionState.RELOAD_FAILED -> {
                val message = if (status == CorrectionState.CONFLICT) {
                    "記録が変わりました。半荘を開き直してください。"
                } else {
                    "半荘を読み込めませんでした。"
                }
                Text(message, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = { scope.launch { state.reopenCorrection() } }) {
                    Text("半荘を開き直す")
                }
            }
        }
    }
}
