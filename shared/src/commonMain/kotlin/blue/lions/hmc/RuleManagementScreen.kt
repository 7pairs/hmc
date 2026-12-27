// SPDX-FileCopyrightText: 2026 HASEBA Junya (7pairs)
// SPDX-License-Identifier: Apache-2.0
// Source: https://github.com/7pairs/hmc

package blue.lions.hmc

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal class RuleManagementState(
    private val repository: ChronicleRepository,
    private val newId: () -> String,
    private val updateRules: (List<MatchRule>) -> Unit,
) {
    var selectedId by mutableStateOf<String?>(null)
        private set
    var inspectedVersion by mutableStateOf<MatchRule?>(null)
        private set
    var copySource by mutableStateOf<MatchRule?>(null)
        private set
    var editor by mutableStateOf<RuleEditor?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var readFailed by mutableStateOf(false)
        private set
    var savedRuleAwaitingRefresh by mutableStateOf<String?>(null)
        private set

    fun showRule(ruleId: String) {
        if (busy || savedRuleAwaitingRefresh != null) return
        selectedId = ruleId
        readFailed = false
    }

    fun showVersion(rule: MatchRule?) {
        inspectedVersion = rule
    }

    fun newRule() {
        if (!busy && savedRuleAwaitingRefresh == null) {
            editor = RuleEditor(newId(), original = null, source = null, leagues = emptyList())
        }
    }

    suspend fun edit(rule: MatchRule) {
        if (busy || savedRuleAwaitingRefresh != null) return
        if (rule.preset) {
            copySource = rule
            return
        }
        busy = true
        readFailed = false
        try {
            editor = RuleEditor(rule.ruleId, original = rule, source = rule, leagues = repository.leaguesUsingRule(rule.ruleId))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            readFailed = true
        } finally {
            busy = false
        }
    }

    fun dismissCopy() {
        copySource = null
    }

    fun copyRule() {
        val source = copySource ?: return
        editor = RuleEditor(newId(), original = null, source = source, leagues = emptyList())
        dismissCopy()
    }

    suspend fun save() {
        if (busy) return
        val editing = editor ?: return
        val points = editing.points.map { it.trim().toIntOrNull() }
        editing.showErrors = true
        if (editing.name.isBlank() || points.any { it == null }) return
        val (first, second, third, fourth) = points.filterNotNull()
        val input = RuleInput(editing.name, editing.method, PlacementPoints(first, second, third, fourth), editing.label)
        busy = true
        try {
            editing.result = repository.writeRule(editing.id, newId(), editing.original, input)
            if (editing.result == RuleWriteResult.SAVED) {
                savedRuleAwaitingRefresh = editing.id
                editor = null
                readRules()
            }
        } finally {
            busy = false
        }
    }

    suspend fun reload() {
        if (busy) return
        busy = true
        try {
            if (readRules()) editor = null
        } finally {
            busy = false
        }
    }

    private suspend fun readRules(): Boolean {
        readFailed = false
        return try {
            updateRules(repository.rules())
            savedRuleAwaitingRefresh?.let { selectedId = it }
            savedRuleAwaitingRefresh = null
            true
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            readFailed = true
            false
        }
    }

    // True means that the caller should return to the league list.
    fun back(): Boolean {
        if (busy) return false
        if (savedRuleAwaitingRefresh != null) {
            savedRuleAwaitingRefresh = null
            selectedId = null
            readFailed = false
            return true
        }
        when {
            inspectedVersion != null -> inspectedVersion = null
            copySource != null -> copySource = null
            editor != null -> editor = null
            selectedId != null -> selectedId = null
            else -> {
                readFailed = false
                return true
            }
        }
        readFailed = false
        return false
    }
}

internal class RuleEditor(
    val id: String,
    val original: MatchRule?,
    source: MatchRule?,
    val leagues: List<String>,
) {
    var name by mutableStateOf(if (original == null && source != null) "${source.name}のコピー" else source?.name.orEmpty())
    var method by mutableStateOf(
        when (val sourceMethod = source?.method) {
            MatchCalculation.WRC -> MatchCalculation.SAIKOUISEN
            MatchCalculation.M_LEAGUE_V2, null -> MatchCalculation.M_LEAGUE
            else -> sourceMethod
        },
    )
    var points by mutableStateOf(source?.points?.let { listOf(it.first, it.second, it.third, it.fourth).map(Int::toString) } ?: List(4) { "" })
    var label by mutableStateOf("")
    var showErrors by mutableStateOf(false)
    var result by mutableStateOf<RuleWriteResult?>(null)

    val createsVersion: Boolean
        get() {
            val previous = original ?: return true
            val (first, second, third, fourth) = previous.points
            return method != previous.method ||
                points.map { it.trim().toIntOrNull() } != listOf(first, second, third, fourth)
        }

    fun updatePoint(index: Int, value: String) {
        points = points.toMutableList().apply { this[index] = value }
    }
}

internal val MatchCalculation.displayName: String
    get() = when (this) {
        MatchCalculation.M_LEAGUE -> "Mリーグ方式"
        MatchCalculation.M_LEAGUE_V2 -> "Mリーグ方式（供託をアプリで精算）"
        MatchCalculation.SAIKOUISEN -> "最高位戦方式"
        MatchCalculation.WRC -> "WRC方式"
    }

@Composable
internal fun RuleCalculationDetails(method: MatchCalculation) {
    Text("配給原点 ${formatScore(method.expectedTotal / Seat.entries.size)}点")
    Text("返し点 ${formatScore(method.returnScore)}点")
    Text(when (method) {
        MatchCalculation.M_LEAGUE -> "残り供託 卓で精算したあとの素点を入力する"
        MatchCalculation.M_LEAGUE_V2 -> "残り供託 入力した供託をアプリで精算する"
        MatchCalculation.SAIKOUISEN, MatchCalculation.WRC -> "残り供託 場に残った本数も入力する"
    })
}

@Composable
internal fun RuleVersionDetails(rule: MatchRule) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("計算方式 ${rule.method.displayName}")
        RuleCalculationDetails(rule.method)
        val (first, second, third, fourth) = rule.points
        listOf(first, second, third, fourth).forEachIndexed { index, points ->
            Text("${index + 1}位 $points pt")
        }
    }
}

@Composable
internal fun RuleManagementScreen(state: ChronicleState, scope: CoroutineScope) {
    val management = state.ruleManagement
    val selected = state.rules.latestRules().firstOrNull { it.ruleId == management.selectedId }
    val editor = management.editor
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(enabled = !management.busy, onClick = { scope.launch { state.back() } }) { Text("戻る") }
        val savedAwaitingRefresh = management.savedRuleAwaitingRefresh != null
        if (management.readFailed) {
            val message = if (savedAwaitingRefresh) "ルールは保存しました。表示を更新できませんでした。"
            else "ルールを読み込めませんでした。"
            Text(message, color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !management.busy, onClick = { scope.launch { management.reload() } }) { Text("読み込み直す") }
        }
        when {
            savedAwaitingRefresh -> if (management.busy) Text("ルールを保存しました。表示を更新しています。")
            editor != null -> RuleEditorForm(
                editor, !management.busy,
                onSave = { scope.launch { management.save() } },
                onReload = { scope.launch { management.reload() } },
            )
            selected != null -> {
                Text(selected.name, style = MaterialTheme.typography.headlineSmall)
                Text("最新版 ${selected.versionName}")
                RuleVersionDetails(selected)
                Button(enabled = !management.busy, onClick = { scope.launch { management.edit(selected) } }) { Text("編集") }
                val previous = state.rules.filter { it.ruleId == selected.ruleId && it.id != selected.id }.sortedByDescending { it.number }
                if (previous.isNotEmpty()) Text("過去の版", style = MaterialTheme.typography.titleMedium)
                previous.forEach { version ->
                    OutlinedButton(onClick = { management.showVersion(version) }) { Text(version.versionName) }
                }
            }
            else -> {
                Text("ルール管理", style = MaterialTheme.typography.headlineSmall)
                Button(enabled = !management.busy && !management.readFailed, onClick = management::newRule) { Text("新しいルールを登録") }
                val latest = state.rules.latestRules()
                for (preset in listOf(false, true)) {
                    val group = latest.filter { it.preset == preset }
                    if (group.isEmpty()) continue
                    Text(if (preset) "公式プリセット" else "ユーザールール", style = MaterialTheme.typography.titleMedium)
                    group.forEach { rule ->
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = { management.showRule(rule.ruleId) }) {
                            Text(rule.displayName)
                        }
                    }
                }
            }
        }
    }
    management.copySource?.let { source ->
        AlertDialog(
            onDismissRequest = management::dismissCopy,
            title = { Text("プリセットをコピーしますか？") },
            text = {
                Text(when (source.method) {
                    MatchCalculation.WRC ->
                        "順位点を引き継ぎ、計算方式は最高位戦方式になります。3人以上が同点の半荘は紙に記録してください。"
                    MatchCalculation.M_LEAGUE_V2 ->
                        "順位点を引き継ぎ、計算方式はMリーグ方式になります。" +
                            "供託は卓で精算してから入力し、3人以上が同点の半荘は紙に記録してください。"
                    else -> "${source.name}の設定を引き継いだ新しいルールを登録できます。"
                })
            },
            confirmButton = { TextButton(onClick = management::copyRule) { Text("コピーして編集") } },
            dismissButton = { TextButton(onClick = management::dismissCopy) { Text("キャンセル") } },
        )
    }
    management.inspectedVersion?.let { version ->
        AlertDialog(
            onDismissRequest = { management.showVersion(null) },
            title = { Text(version.displayName) },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { RuleVersionDetails(version) } },
            confirmButton = { TextButton(onClick = { management.showVersion(null) }) { Text("閉じる") } },
        )
    }
}

@Composable
private fun RuleEditorForm(editor: RuleEditor, enabled: Boolean, onSave: () -> Unit, onReload: () -> Unit) {
    var methodMenu by remember { mutableStateOf(false) }
    val nameError = when {
        editor.showErrors && editor.name.isBlank() -> "ルール名を入力してください。"
        editor.result == RuleWriteResult.DUPLICATE -> "このルール名はすでに使われています。"
        else -> null
    }
    Text(if (editor.original == null) "ルールを登録" else "ルールを編集", style = MaterialTheme.typography.headlineSmall)
    if (editor.leagues.isNotEmpty()) {
        Text("計算設定を変更すると、${editor.leagues.joinToString("・")}の次の半荘入力から反映されます。")
    }
    OutlinedTextField(
        editor.name,
        { editor.name = it; if (editor.result == RuleWriteResult.DUPLICATE) editor.result = null },
        modifier = Modifier.fillMaxWidth(),
        label = { Text("ルール名") },
        isError = nameError != null,
        supportingText = nameError?.let { message -> { Text(message) } },
        enabled = enabled,
        singleLine = true,
    )
    Text("計算方式")
    Box {
        OutlinedButton(enabled = enabled, onClick = { methodMenu = true }) { Text(editor.method.displayName) }
        DropdownMenu(expanded = methodMenu && enabled, onDismissRequest = { methodMenu = false }) {
            MatchCalculation.entries.filter { it.supportsUserRules }.forEach { method ->
                DropdownMenuItem(text = { Text(method.displayName) }, onClick = {
                    editor.method = method
                    methodMenu = false
                })
            }
        }
    }
    RuleCalculationDetails(editor.method)
    Text("順位点（整数 pt）", style = MaterialTheme.typography.titleMedium)
    editor.points.forEachIndexed { index, text ->
        val invalid = editor.showErrors && text.trim().toIntOrNull() == null
        OutlinedTextField(
            text, { editor.updatePoint(index, it) },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("${index + 1}位") },
            isError = invalid,
            supportingText = if (invalid) ({ Text("整数の順位点を入力してください。") }) else null,
            keyboardOptions = scoreKeyboardOptions,
            enabled = enabled, singleLine = true,
        )
    }
    if (editor.createsVersion) {
        OutlinedTextField(
            editor.label, { editor.label = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("版の表示ラベル（任意）") },
            enabled = enabled, singleLine = true,
        )
    }
    when (editor.result) {
        RuleWriteResult.STALE -> {
            Text("編集中にルールが更新されました。読み込み直してから編集してください。", color = MaterialTheme.colorScheme.error)
            TextButton(enabled = enabled, onClick = onReload) { Text("読み込み直す") }
        }
        RuleWriteResult.FAILED -> Text("ルールを保存できませんでした。もう一度お試しください。", color = MaterialTheme.colorScheme.error)
        else -> Unit
    }
    Button(enabled = enabled && editor.result != RuleWriteResult.STALE, onClick = onSave) {
        Text(if (editor.original == null) "ルールを登録" else "変更を保存")
    }
}

