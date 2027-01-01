// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Composable
fun App(state: ChronicleState, scope: CoroutineScope) {
    LaunchedEffect(state) { scope.launch { state.loadLeagues() } }
    MaterialTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            when (state.screen) {
                Screen.LOADING -> Box(Modifier.safeDrawingPadding().padding(16.dp)) {
                    CircularProgressIndicator()
                }
                Screen.LOAD_FAILED -> Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                    Text("リーグ一覧を読み込めませんでした。")
                    Button(onClick = { scope.launch { state.loadLeagues() } }) {
                        Text("読み込み直す")
                    }
                }
                Screen.LEAGUES -> LeagueListScreen(state, scope)
                Screen.LEAGUE_NAME -> LeagueNameScreen(state, scope)
                Screen.LEAGUE_RULE -> LeagueRuleScreen(state, scope)
                Screen.RULES -> RuleManagementScreen(state, scope)
                Screen.PLAYERS -> LeagueMembersScreen(state, scope)
                Screen.PLAYER_NAME -> PlayerNameScreen(state, scope)
                Screen.MEMBER_PICKER -> MemberPickerScreen(state, scope)
                Screen.SCORES -> ScoreEntryScreen(state, scope)
                Screen.HISTORY -> MatchHistoryScreen(state, scope)
                Screen.STANDINGS -> LeagueStandingsScreen(state, scope)
            }
            state.dateEditor?.let { editor -> MatchDateDialog(editor, state) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private val scoreInputTransformation = InputTransformation {
    val candidate = asCharSequence()
    if (!isScoreInput(candidate)) {
        revertAllChanges()
    } else if (changes.changeCount > 0 && candidate.contentEquals(originalText)) {
        val selectionAfterEdit = selection
        revertAllChanges()
        selection = selectionAfterEdit
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ScoreEntryScreen(state: ChronicleState, scope: CoroutineScope) {
    val visibleConfirmation = state.visibleConfirmation
    val focusManager = LocalFocusManager.current

    Column(
        modifier = Modifier.fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = { scope.launch { state.back() } }) { Text("戻る") }
        Text("半荘の素点", style = MaterialTheme.typography.headlineSmall)
        when (state.saveState) {
            SaveState.UNKNOWN -> {
                Text("保存結果を確認できませんでした。")
                OutlinedButton(onClick = { scope.launch { state.reconcile() } }) {
                    Text("保存結果を確認")
                }
            }
            SaveState.CHECKING -> Text("保存結果を確認中")
            SaveState.DELETED -> Text(
                "この半荘は削除済みです。戻って入力を破棄してください。",
                color = MaterialTheme.colorScheme.error,
            )
            else -> Unit
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(checkNotNull(state.activeLeague).name)
            val rule = checkNotNull(state.appliedRule)
            RuleSelector("適用ルール", rule, state.scoreRuleOptions, state.canEdit, state::selectAppliedRule, allowOlder = true) {
                scope.launch { state.retryScoreRules() }
            }
            Text("点単位で入力してください（例 35000、-1100）。")

            ScoreFields(state.fields, state.seats, state.players, state.canEdit, visibleConfirmation, state::select)
            if (rule.calculation.usesDeposits) {
                DepositField(state.depositText, state.canEdit, visibleConfirmation.depositError, state::changeDeposit)
                if (rule.calculation.showsDepositSettlementHint) Text(DEPOSIT_SETTLEMENT_HINT)
            }

            PenaltyFields(state.penalties, state.seats, state.players, state.canEdit, state.penalties::change)

            Button(enabled = state.canEdit, onClick = {
                focusManager.clearFocus()
                state.confirm()
            }) {
                Text("成績を確認")
            }

            ScoreResults(visibleConfirmation)
            if (visibleConfirmation.rows.isNotEmpty()) {
                val date = state.specifiedDateLabel
                if (date == null) {
                    OutlinedButton(enabled = state.canSave, onClick = {
                        focusManager.clearFocus()
                        state.openDateEditor()
                    }) { Text("対局日時を指定") }
                } else {
                    Text("対局日時 $date")
                    FlowRow {
                        TextButton(enabled = state.canSave, onClick = {
                            focusManager.clearFocus()
                            state.openDateEditor()
                        }) { Text("日時を変更") }
                        TextButton(enabled = state.canSave, onClick = state::clearSpecifiedDate) {
                            Text("指定を取り消す")
                        }
                    }
                }
            }
            if (state.dateSaveError) Text(FUTURE_MATCH_DATE, color = MaterialTheme.colorScheme.error)
            Button(enabled = state.canSave, onClick = {
                focusManager.clearFocus()
                scope.launch { state.save() }
            }) {
                Text("この半荘を保存")
            }
            when (state.saveState) {
                SaveState.WORKING -> Text("保存中")
                SaveState.FAILED -> Text("保存できませんでした。もう一度お試しください。")
                SaveState.CONFLICT -> Text(
                    "同じ半荘IDに別の内容が保存されています。",
                    color = MaterialTheme.colorScheme.error,
                )
                else -> Unit
            }
        }
    }
    if (state.showScoreDiscard) {
        AlertDialog(
            onDismissRequest = state::keepScore,
            title = { Text("入力を破棄しますか？") },
            confirmButton = {
                TextButton(onClick = { scope.launch { state.discardScore() } }) { Text("破棄する") }
            },
            dismissButton = { TextButton(onClick = state::keepScore) { Text("入力を続ける") } },
        )
    }
}

internal expect val scoreKeyboardOptions: KeyboardOptions

internal const val DEPOSIT_SETTLEMENT_HINT =
    "3人が同点トップで供託が残っているときは、配る前の点数と供託本数を入力してください。" +
        "それ以外で供託が残っていないときや卓で精算を済ませたときは0本です。"

@Composable
internal fun DepositField(
    text: String,
    enabled: Boolean,
    error: String?,
    onChange: (String) -> Unit,
    hint: String? = null,
) {
    val supportingText = error ?: hint
    OutlinedTextField(
        value = text,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text("残り供託（本）") },
        isError = error != null,
        supportingText = if (supportingText == null) null else { { Text(supportingText) } },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
internal fun PenaltyFields(
    draft: PenaltyDraft,
    seats: List<String?>,
    players: List<Player>,
    enabled: Boolean,
    onChange: (String, String) -> Unit,
) {
    val assigned = seats.filterNotNull().mapNotNull { id -> players.find { it.id == id } }
    val hasInput = assigned.any { draft.text(it.id).isNotEmpty() }
    TextButton(onClick = draft::toggle, enabled = enabled) {
        Text(when {
            draft.expanded -> "ペナルティ欄を閉じる"
            hasInput -> "ペナルティを入力（入力あり）"
            else -> "ペナルティを入力"
        })
    }
    if (draft.expanded) {
        for (player in assigned) {
            val invalid = player.id in draft.invalidPlayers
            OutlinedTextField(
                value = draft.text(player.id),
                onValueChange = { onChange(player.id, it) },
                enabled = enabled,
                label = { Text("${player.name} 減点（pt）") },
                isError = invalid,
                supportingText = if (invalid) ({ Text(PENALTY_INPUT_ERROR) }) else null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ScoreFields(
    fields: List<TextFieldState>,
    seats: List<String?>,
    players: List<Player>,
    enabled: Boolean,
    confirmation: ScoreConfirmation,
    onSelect: (Int, String) -> Unit,
) {
    fields.forEachIndexed { index, field ->
        val error = confirmation.fieldErrors[index]
        Column {
            Text(scoreSeatNames[index], style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PlayerSelector(
                    player = seats[index],
                    candidates = players,
                    enabled = enabled,
                    error = confirmation.playerErrors[index],
                    modifier = Modifier.weight(1f),
                    onSelect = { player -> onSelect(index, player) },
                )
                OutlinedTextField(
                    state = field,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                    label = { Text("素点（点）") },
                    supportingText = if (error == null) null else {
                        { Text(error) }
                    },
                    isError = error != null,
                    inputTransformation = scoreInputTransformation,
                    keyboardOptions = scoreKeyboardOptions,
                    lineLimits = TextFieldLineLimits.SingleLine,
                )
            }
        }
    }
}

@Composable
internal fun ScoreResults(confirmation: ScoreConfirmation) {
    confirmation.calculationError?.let { message ->
        Text(message, color = MaterialTheme.colorScheme.error)
    }
    if (confirmation.rows.isNotEmpty()) {
        Text("半荘の成績", style = MaterialTheme.typography.titleLarge)
        confirmation.rows.forEachIndexed { index, result ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("${scoreSeatNames[index]} ${result.name}", style = MaterialTheme.typography.titleMedium)
                    Text("${result.score} 点")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text("${result.place}位")
                    Text(result.points, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun PlayerSelector(
    player: String?,
    candidates: List<Player>,
    enabled: Boolean,
    error: String?,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier) {
        Box {
            OutlinedButton(enabled = enabled, onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
                Text(candidates.firstOrNull { it.id == player }?.name ?: "選手を選ぶ")
            }
            DropdownMenu(expanded = enabled && expanded, onDismissRequest = { expanded = false }) {
                candidates.forEach { (id, name) ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = {
                            expanded = false
                            onSelect(id)
                        },
                    )
                }
            }
        }
        if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun RuleSelector(
    label: String,
    rule: MatchRule,
    options: MatchRuleOptions,
    canEdit: Boolean,
    onSelect: (MatchRule) -> Unit,
    allowOlder: Boolean = false,
    onRetry: () -> Unit,
) {
    RuleSelector(
        label, rule, (options as? MatchRuleOptions.Ready)?.rules.orEmpty(),
        canEdit && options is MatchRuleOptions.Ready, onSelect, allowOlder,
    )
    when (options) {
        MatchRuleOptions.Loading -> Text("変更先のルールを読み込み中")
        MatchRuleOptions.Failed -> {
            Text("変更先のルールを読み込めませんでした。", color = MaterialTheme.colorScheme.error)
            TextButton(enabled = canEdit, onClick = onRetry) { Text("ルールを読み込み直す") }
        }
        is MatchRuleOptions.Ready -> Unit
    }
}

@Composable
internal fun RuleSelector(
    label: String,
    selected: MatchRule,
    rules: List<MatchRule>,
    enabled: Boolean,
    onSelect: (MatchRule) -> Unit,
    allowOlder: Boolean = false,
) {
    var choosing by remember { mutableStateOf(false) }
    var showOlder by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf<MatchRule?>(null) }
    val latest = rules.latestRules()
    val latestIds = latest.mapTo(mutableSetOf()) { it.id }
    val previous = rules.filter { it.id !in latestIds }
    Column {
        Text(label)
        OutlinedButton(enabled = enabled, onClick = {
            showOlder = false
            inspecting = null
            choosing = true
        }) { Text(selected.displayName) }
    }
    if (choosing && enabled) {
        val details = inspecting
        fun close() {
            if (details == null) choosing = false else inspecting = null
        }
        fun select(rule: MatchRule) {
            choosing = false
            onSelect(rule)
        }
        AlertDialog(
            onDismissRequest = ::close,
            title = { Text(details?.displayName ?: "${label}を選ぶ") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (details != null) {
                        RuleVersionDetails(details)
                    } else {
                        val choices = if (allowOlder) rules.filter { it.id in latestIds || it.id == selected.id }
                        else rules.filter { it.preset || it.id in latestIds }
                        choices.forEach { rule ->
                            val chosen = if (rule.id == selected.id) "（選択中）" else ""
                            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                if (allowOlder && rule.id !in latestIds) inspecting = rule else select(rule)
                            }) {
                                Text(rule.displayName + chosen + if (allowOlder && rule.id !in latestIds) " 設定を見る" else "")
                            }
                        }
                        val hiddenVersions = previous.filter { it.id != selected.id }
                        if (allowOlder && hiddenVersions.isNotEmpty()) {
                            TextButton(onClick = { showOlder = !showOlder }) {
                                Text(if (showOlder) "過去の版を閉じる" else "過去の版を表示")
                            }
                            if (showOlder) hiddenVersions.forEach { rule ->
                                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { inspecting = rule }) {
                                    Text("${rule.displayName} 設定を見る")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (details == null) TextButton(onClick = ::close) { Text("閉じる") }
                else TextButton(onClick = { select(details) }) { Text("この版を使う") }
            },
            dismissButton = {
                if (details != null) TextButton(onClick = ::close) { Text("戻る") }
            },
        )
    }
}

@Composable
private fun LeagueMembersScreen(state: ChronicleState, scope: CoroutineScope) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.back() } }) { Text("戻る") }
        Text("所属選手", style = MaterialTheme.typography.headlineSmall)
        Text(checkNotNull(state.activeLeague).name)
        if (state.rosterReadFailed) {
            Text("所属選手を読み込めませんでした。")
            OutlinedButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.retryRoster() } }) {
                Text("読み込み直す")
            }
            return@Column
        }
        if (state.players.isEmpty()) Text("所属選手がいません。")
        state.players.forEach { player ->
            OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { state.openPlayerName(player) }) {
                Text(player.name, modifier = Modifier.fillMaxWidth())
            }
        }
        Button(onClick = { scope.launch { state.openMemberPicker() } }) { Text("登録済みの選手を追加") }
        OutlinedButton(onClick = { state.openPlayerName(null) }) { Text("新しい選手を登録") }
    }
}

@Composable
private fun PlayerNameScreen(state: ChronicleState, scope: CoroutineScope) {
    val editing = state.editingPlayer
    var name by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
    val error = when (state.nameResult) {
        NameResult.EMPTY -> "表示名を入力してください。"
        NameResult.DUPLICATE -> "その表示名は登録済みです。"
        NameResult.FAILED -> "表示名を保存できませんでした。もう一度お試しください。"
        else -> null
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.back() } }) { Text("戻る") }
        Text(if (editing == null) "新しい選手を登録" else "選手名を変更", style = MaterialTheme.typography.headlineSmall)
        Text(checkNotNull(state.activeLeague).name)
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                state.clearNameResult()
            },
            label = { Text("表示名") },
            supportingText = if (error == null) null else { { Text(error) } },
            isError = error != null,
            enabled = !state.writingPlayer,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Text(if (editing == null) "登録した選手をこのリーグに追加します。" else "この選手が所属するすべてのリーグに変更を反映します。")
        Button(enabled = !state.writingPlayer, onClick = { scope.launch { state.writePlayer(name) } }) {
            Text(if (editing == null) "登録して追加" else "変更する")
        }
    }
}

@Composable
private fun LeagueListScreen(state: ChronicleState, scope: CoroutineScope) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("リーグ一覧", style = MaterialTheme.typography.headlineSmall)
        OutlinedButton(onClick = state::openRuleManagement) { Text("ルール管理") }
        state.leagues.forEach { league ->
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = { scope.launch { state.openLeague(league.id) } },
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Text(league.name)
                    Text("所属 ${league.memberCount}人・${league.matchCount}半荘")
                }
            }
        }
        Button(onClick = { state.openLeagueName(create = true) }) { Text("リーグを作成") }
    }
}

@Composable
private fun LeagueNameScreen(state: ChronicleState, scope: CoroutineScope) {
    var name by rememberSaveable { mutableStateOf(if (state.creatingLeague) "" else checkNotNull(state.activeLeague).name) }
    val error = when (state.nameResult) {
        NameResult.EMPTY -> "リーグ名を入力してください。"
        NameResult.DUPLICATE -> "このリーグ名はすでに使われています。"
        NameResult.FAILED -> "リーグ名を保存できませんでした。もう一度お試しください。"
        else -> null
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.back() } }) { Text("戻る") }
        Text(if (state.creatingLeague) "リーグを作成" else "リーグ名を変更", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = name,
            onValueChange = {
                name = it
                state.clearNameResult()
            },
            label = { Text("リーグ名") },
            isError = error != null,
            supportingText = if (error == null) null else { { Text(error) } },
            singleLine = true,
            enabled = !state.writingPlayer,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.creatingLeague) {
            RuleSelector("既定ルール", checkNotNull(state.leagueRuleSelection), state.rules, !state.writingPlayer, state::selectLeagueRule)
        }
        Button(enabled = !state.writingPlayer, onClick = { scope.launch { state.writeLeague(name) } }) {
            Text(if (state.creatingLeague) "作成する" else "変更する")
        }
    }
}

@Composable
private fun LeagueRuleScreen(state: ChronicleState, scope: CoroutineScope) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.back() } }) { Text("戻る") }
        Text("既定ルールを変更", style = MaterialTheme.typography.headlineSmall)
        Text(checkNotNull(state.activeLeague).name)
        RuleSelector("既定ルール", checkNotNull(state.leagueRuleSelection), state.leagueRuleOptions, !state.writingPlayer, state::selectLeagueRule) {
            scope.launch { state.retryLeagueRuleOptions() }
        }
        if (state.leagueRuleSaveFailed) {
            Text("既定ルールを保存できませんでした。もう一度お試しください。", color = MaterialTheme.colorScheme.error)
        }
        Button(enabled = state.canSaveLeagueRule, onClick = { scope.launch { state.saveLeagueRule() } }) {
            Text("変更する")
        }
    }
}

@Composable
private fun MemberPickerScreen(state: ChronicleState, scope: CoroutineScope) {
    var selected by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(enabled = !state.writingPlayer, onClick = { scope.launch { state.back() } }) { Text("戻る") }
        Text("登録済みの選手を追加", style = MaterialTheme.typography.headlineSmall)
        Text(checkNotNull(state.activeLeague).name)
        val choices = state.availablePlayers
        when {
            state.memberLoadFailed -> {
                Text("選手を読み込めませんでした。")
                OutlinedButton(onClick = { scope.launch { state.loadMemberOptions() } }) { Text("読み込み直す") }
            }
            choices == null -> CircularProgressIndicator()
            choices.isEmpty() -> Text("追加できる登録済みの選手がいません。")
            else -> {
                choices.forEach { player ->
                    val checked = player.id in selected
                    Row(
                        modifier = Modifier.fillMaxWidth().toggleable(
                            value = checked,
                            enabled = !state.writingPlayer,
                            role = Role.Checkbox,
                            onValueChange = { add ->
                                selected = ArrayList(if (add) selected + player.id else selected - player.id)
                            },
                        ).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(player.name)
                    }
                }
                if (state.memberSaveFailed) Text("選手を追加できませんでした。もう一度お試しください。")
                Button(
                    enabled = !state.writingPlayer && selected.isNotEmpty(),
                    onClick = { scope.launch { state.addMembers(selected.toSet()) } },
                ) { Text("選んだ選手を追加") }
            }
        }
    }
}
