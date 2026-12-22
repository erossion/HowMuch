package com.howmuch.app.ui.screens
import androidx.compose.runtime.mutableIntStateOf

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.DuplicateDetector
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.LedgerPeriod
import com.howmuch.app.domain.engine.LedgerQuery
import com.howmuch.app.domain.engine.LedgerResult
import com.howmuch.app.domain.engine.displayDate
import com.howmuch.app.domain.engine.formatAccountLabel
import com.howmuch.app.domain.engine.ledgerCsv
import com.howmuch.app.domain.engine.ledgerDate
import com.howmuch.app.domain.engine.ledgerTotals
import com.howmuch.app.domain.engine.ledgerZone
import com.howmuch.app.domain.engine.unknownAccount
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.components.BatchTimeDialog
import com.howmuch.app.ui.components.TransactionRowCard
import com.howmuch.app.ui.ordered
import com.howmuch.app.ui.settings.writeVerified
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.iconForCategoryKey
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.parseCategoryColor
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.simpleNewest
import com.howmuch.app.ui.window
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

enum class LedgerFilter(val label: String) {
    ALL("全部"),
    EXPENSE("仅支出"),
    INCOME("仅收入"),
    TRANSFER("内部转账"),
    REFUND("退款"),
    PENDING("待分类/待确认")
}

data class LedgerActionDockState(
    val selectedCount: Int,
    val totalVisibleCount: Int,
    val canMerge: Boolean,
    val onSelectAll: () -> Unit,
    val onCancel: () -> Unit,
    val onBatchCategorize: () -> Unit,
    val onBatchTime: () -> Unit,
    val onMergeSelected: () -> Unit,
    val onExportSelected: () -> Unit
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LedgerScreen(
    vm: MainViewModel,
    state: MainUiState,
    onDay: (LocalDate?) -> Unit,
    initialFilter: LedgerFilter = LedgerFilter.ALL,
    initialQuery: LedgerQuery? = null,
    onVisibleIds: (List<String>) -> Unit = {},
    onOpenTransaction: (TransactionEntity) -> Unit,
    onOpenDuplicateGroup: (DuplicateSuspectGroup) -> Unit = {},
    onQuickAddDay: (LocalDate) -> Unit = {},
    onActionDockChange: (LedgerActionDockState?) -> Unit = {},
    onBatchCategorize: (List<String>, String) -> Unit
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ledger_filters", 0) }
    val scope = rememberCoroutineScope()
    val today = LocalDate.now(ledgerZone)
    val default = LedgerPeriod.entries.find { it.name == state.settings.ledgerDefault } ?: LedgerPeriod.MONTH
    val start = initialQuery ?: when (initialFilter) {
        LedgerFilter.PENDING -> LedgerQuery(LedgerPeriod.ALL).toggle("状态", TransactionStatus.PENDING_REVIEW.name)
        LedgerFilter.ALL -> LedgerQuery(default)
        else -> LedgerQuery(default).toggle("类型", initialFilter.name)
    }
    val saver = remember {
        Saver<LedgerQuery, String>(
            save = { Json.encodeToString(LedgerQuery.serializer(), it) },
            restore = { runCatching { Json.decodeFromString(LedgerQuery.serializer(), it) }.getOrNull() }
        )
    }
    var query by rememberSaveable(initialFilter, default, initialQuery, stateSaver = saver) { mutableStateOf(start) }
    var calendar by rememberSaveable { mutableStateOf(false) }
    var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
    var monthValue by rememberSaveable { mutableStateOf(YearMonth.from(today).toString()) }
    var panel by remember { mutableStateOf(false) }
    var savedOpen by remember { mutableStateOf(false) }
    var summaryExpanded by rememberSaveable { mutableStateOf(false) }
    var historyEnabled by remember { mutableStateOf(prefs.getBoolean("enabled", false)) }
    var saved by remember { mutableStateOf(prefs.getStringSet("saved", emptySet()).orEmpty().toSet()) }
    var history by remember { mutableStateOf(prefs.getStringSet("recent", emptySet()).orEmpty().toSet()) }
    var mergeSelectMode by remember { mutableStateOf(false) }
    var mergeSelectedIds by remember(query, selectedDate) { mutableStateOf<List<String>>(emptyList()) }
    var batchTimeRows by remember { mutableStateOf<List<TransactionEntity>?>(null) }
    var showBatchSheet by remember { mutableStateOf(false) }

    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val tagMap = remember(state.tags) { state.tags.associateBy { it.id } }
    val budgetDay = state.settings.budgetCycleStartDay
    val normal = query.range(today, budgetDay)
    val month = if (calendar) YearMonth.parse(monthValue)
    else if (query.period == LedgerPeriod.ALL) YearMonth.from(today) else YearMonth.from(normal.startMs.ledgerDate())
    var netCalendar by rememberSaveable { mutableStateOf(false) }
    val effective = if (calendar) query.month(month).copy(cashDates = !netCalendar) else query
    val selected = if (calendar) selectedDate?.let(LocalDate::parse) else null
    LaunchedEffect(selected) { onDay(selected) }

    val dependencies = listOf(effective,today,budgetDay,calendar,state.txTagMap,state.accounts,state.categories,state.tags,state.duplicateSuspects)
    var computed by remember(effective, calendar) { mutableStateOf<com.howmuch.app.ui.LedgerWindow?>(null) }
    var rows by remember(effective, calendar) { mutableStateOf(emptyList<TransactionEntity>()) }
    var limit by remember(effective, calendar) { mutableStateOf(100) }
    var loaded by remember(state.revision,dependencies) { mutableIntStateOf(0) }
    LaunchedEffect(state.revision,dependencies,limit) {
        if (loaded == 0 && effective.text.isNotBlank()) delay(160)
        val firstRead = loaded==0 && rows.isEmpty() && !calendar && effective.simpleNewest()
        if(firstRead) {
            val range=effective.range(today,budgetDay)
            rows=vm.timeline.firstVisible(range.startMs,range.endMs)
        }
        val window = if(loaded==0) vm.timeline.window(effective,state,today,budgetDay) else requireNotNull(computed)
        val end = if(calendar) window.ids.size else minOf(window.ids.size,limit)
        val extra = if(firstRead && rows.isNotEmpty() && rows.map { it.id }==window.ids.take(end))
            rows else vm.timeline.ordered(window.ids.subList(loaded,end))
        rows = if(loaded==0) extra else rows + extra
        computed = window
        loaded = end
    }

    val displayRows = remember(rows, effective.cashDates) { rows.map { it.displayDate(effective.cashDates) } }
    val result = LedgerResult(displayRows, computed?.excluded ?: 0, computed?.range ?: normal)
    val filtered = remember(displayRows, selected) {
        if (selected == null) displayRows else displayRows.filter { it.occurredAt.ledgerDate() == selected }
    }
    val allIds = remember(computed, selected, filtered, loaded) {
        if(loaded==0) emptyList() else if (selected == null) computed?.ids.orEmpty() else filtered.map { it.id }
    }
    LaunchedEffect(allIds) { onVisibleIds(allIds) }
    val allocation = state.refunds
    val totals = if (selected == null) computed?.totals ?: ledgerTotals(emptyList(), allocation)
    else ledgerTotals(filtered, allocation)
    val uncatExpenses = remember(computed, selected, allIds) {
        if (selected == null) computed?.uncategorized.orEmpty()
        else computed?.uncategorized.orEmpty().intersect(allIds.toSet()).toList()
    }
    val uncatSum = if (selected == null) computed?.uncatSum ?: 0
    else filtered.filter { it.id in uncatExpenses }.sumOf { it.baseAmountCents }
    val suspects = remember(allIds, state.duplicateSuspects) {
        val ids = allIds.toHashSet()
        state.duplicateSuspects.filter { it.primary.id in ids && it.duplicate.id in ids }
    }

    val listState = rememberLazyListState()
    val searchState = rememberLazyListState()
    val calendarState = rememberLazyListState()
    val isSearching = query.text.isNotBlank()
    val visibleState = if (calendar) calendarState else if (isSearching) searchState else listState
    val scopeLabel = if (selected != null) selected.toString() else result.range.label
    val hide = state.hideAmounts
    val format = { value: Long -> maskMoney(AmountFormatter.formatCentsPlain(value), hide) }

    fun jump(value: YearMonth) {
        if (calendar) monthValue = value.toString() else query = query.month(value)
        selectedDate = null
        scope.launch { visibleState.scrollToItem(0) }
    }

    fun rememberSearch() {
        if (historyEnabled && isSearching) {
            history = (listOf(query.text.trim()) + history).distinct().take(10).toSet()
            prefs.edit().putStringSet("recent", history).apply()
        }
    }

    var exportIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var confirmExport by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val idsToWrite = exportIds
        exportIds = emptyList()
        if (uri != null && idsToWrite.isNotEmpty()) scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    val orderedRows = vm.timeline.ordered(idsToWrite).map { it.displayDate(effective.cashDates) }
                    val text = ledgerCsv(orderedRows, state.accounts, state.categories)
                    context.writeVerified(uri, text.toByteArray())
                }.isSuccess
            }
            Toast.makeText(context, if (success) "已写入 ${idsToWrite.size} 笔" else "导出失败，请检查文件权限", Toast.LENGTH_LONG).show()
        }
    }

    // Push contextual bottom Action Dock state to MainActivity scaffold cleanly.
    LaunchedEffect(mergeSelectMode, mergeSelectedIds, allIds, rows) {
        if (mergeSelectMode) {
            onActionDockChange(
                LedgerActionDockState(
                    selectedCount = mergeSelectedIds.size,
                    totalVisibleCount = allIds.size,
                    canMerge = mergeSelectedIds.size == 2,
                    onSelectAll = { mergeSelectedIds = allIds },
                    onCancel = {
                        mergeSelectMode = false
                        mergeSelectedIds = emptyList()
                    },
                    onBatchCategorize = { showBatchSheet = true },
                    onBatchTime = {
                        val ids = mergeSelectedIds
                        if (ids.isNotEmpty()) {
                            scope.launch {
                                batchTimeRows = vm.timeline.ordered(ids)
                            }
                        }
                    },
                    onMergeSelected = {
                        if (mergeSelectedIds.size == 2) {
                            scope.launch {
                                val first = vm.fetch(mergeSelectedIds[0])
                                val second = vm.fetch(mergeSelectedIds[1])
                                if (first != null && second != null) {
                                    mergeSelectMode = false
                                    mergeSelectedIds = emptyList()
                                    onOpenDuplicateGroup(
                                        DuplicateSuspectGroup(
                                            pairKey = DuplicateDetector.pairKeyFor(first.id, second.id),
                                            primary = first,
                                            duplicate = second,
                                            reason = "手动选择核对两笔记录（提交前将校验冲突并预览余额影响）",
                                            highConfidence = false
                                        )
                                    )
                                }
                            }
                        }
                    },
                    onExportSelected = {
                        if (mergeSelectedIds.isNotEmpty()) {
                            exportIds = mergeSelectedIds
                            confirmExport = true
                        }
                    }
                )
            )
        } else {
            onActionDockChange(null)
        }
    }
    DisposableEffect(Unit) {
        onDispose { onActionDockChange(null) }
    }

    if (confirmExport) {
        val activeIds = exportIds.ifEmpty { allIds }
        AlertDialog(
            onDismissRequest = { confirmExport = false; exportIds = emptyList() },
            title = { Text("导出明文 CSV") },
            text = { Text("$scopeLabel · ${activeIds.size} 笔，包含备注、账户和订单号。请妥善保管。") },
            confirmButton = {
                TextButton(onClick = {
                    exportIds = activeIds
                    confirmExport = false
                    exporter.launch("HowMuch-$today.csv")
                }) { Text("选择位置") }
            },
            dismissButton = {
                TextButton(onClick = { confirmExport = false; exportIds = emptyList() }) { Text("取消") }
            }
        )
    }

    if (panel) {
        LedgerFilters(
            state = state,
            initial = query,
            today = today,
            month = month,
            onClose = { panel = false },
            onSave = { q ->
                saved = saved + Json.encodeToString(LedgerQuery.serializer(), q)
                prefs.edit().putStringSet("saved", saved).apply()
            }
        ) {
            query = it
            if (calendar) {
                calendar = false
                selectedDate = null
            }
            panel = false
            scope.launch { listState.scrollToItem(0); searchState.scrollToItem(0) }
        }
    }

    if (savedOpen) {
        AlertDialog(
            onDismissRequest = { savedOpen = false },
            title = { Text("常用筛选和搜索历史") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (saved.isEmpty()) Text("在筛选面板底部保存常用组合。")
                    saved.forEach { raw ->
                        val stored = runCatching { Json.decodeFromString(LedgerQuery.serializer(), raw) }.getOrNull()
                        if (stored != null) Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { query = stored; calendar = false; savedOpen = false },
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    listOf(
                                        stored.period.label, stored.text, stored.from, stored.to,
                                        stored.groups.keys.joinToString(" · "), stored.min, stored.max, stored.sort.label
                                    ).filter { it.isNotBlank() }.joinToString(" ")
                                )
                            }
                            IconButton(onClick = {
                                saved = saved - raw
                                prefs.edit().putStringSet("saved", saved).apply()
                            }) { Icon(Icons.Rounded.Delete, "删除筛选") }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("在本机记录已提交的搜索", Modifier.weight(1f))
                        Switch(historyEnabled, { historyEnabled = it; prefs.edit().putBoolean("enabled", it).apply() })
                    }
                    history.forEach { past ->
                        TextButton(onClick = {
                            query = query.copy(text = past, searchAll = true)
                            calendar = false
                            savedOpen = false
                        }) { Text(past) }
                    }
                    TextButton(onClick = {
                        history = emptySet()
                        prefs.edit().remove("recent").apply()
                    }) { Text("清空搜索历史") }
                }
            },
            confirmButton = { TextButton(onClick = { savedOpen = false }) { Text("关闭") } }
        )
    }

    // Group rows by displayed local date for Qianji-style grouped surface cards.
    val dayGroups = remember(filtered) {
        val grouped = linkedMapOf<LocalDate, MutableList<TransactionEntity>>()
        filtered.forEach { tx ->
            val d = tx.occurredAt.ledgerDate()
            grouped.getOrPut(d) { mutableListOf() }.add(tx)
        }
        grouped.entries.map { it.key to it.value }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        // Row 1: Compact Month Switcher + Today + Calendar + Multi-select toggle
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { jump(month.minusMonths(1)) }) { Icon(Icons.Rounded.ChevronLeft, "上个月") }
            TextButton(onClick = { panel = true }, modifier = Modifier.weight(1f)) {
                Text(
                    if (calendar || query.period !in listOf(LedgerPeriod.MONTH, LedgerPeriod.LAST_MONTH, LedgerPeriod.CUSTOM)) {
                        if (calendar) "${month.year}年${month.monthValue}月" else query.period.label
                    } else "${month.year}年${month.monthValue}月",
                    fontWeight = FontWeight.Bold
                )
            }
            IconButton(onClick = { jump(month.plusMonths(1)) }) { Icon(Icons.Rounded.ChevronRight, "下个月") }
            TextButton(onClick = {
                if (calendar) {
                    jump(YearMonth.from(today))
                    selectedDate = today.toString()
                } else {
                    query = query.copy(period = LedgerPeriod.TODAY, searchAll = false)
                }
            }) { Text("今天") }
            IconButton(onClick = {
                if (!calendar) monthValue = month.toString()
                selectedDate = null
                calendar = !calendar
            }) {
                Icon(
                    if (calendar) Icons.Rounded.FormatListBulleted else Icons.Rounded.CalendarMonth,
                    if (calendar) "流水列表" else "收支日历"
                )
            }
            IconButton(onClick = {
                mergeSelectMode = !mergeSelectMode
                mergeSelectedIds = emptyList()
            }) {
                Icon(
                    imageVector = Icons.Rounded.Checklist,
                    contentDescription = if (mergeSelectMode) "取消多选" else "多选操作",
                    tint = if (mergeSelectMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Row 2: Compact Search Bar + Filter + Bookmarks
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query.text,
                onValueChange = { text ->
                    query = query.copy(text = text, searchAll = if (text.isBlank() || query.text.isBlank()) true else query.searchAll)
                    if (text.isNotBlank()) calendar = false
                },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                ),
                leadingIcon = { Icon(Icons.Rounded.Search, null, modifier = Modifier.size(19.dp)) },
                placeholder = { Text("搜索全部历史") },
                trailingIcon = {
                    if (isSearching) {
                        IconButton(onClick = { query = query.copy(text = "", searchAll = true) }) {
                            Icon(Icons.Rounded.Close, "退出搜索")
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { rememberSearch(); defaultKeyboardAction(ImeAction.Search) })
            )
            IconButton(onClick = { panel = true }) { Icon(Icons.Rounded.Tune, "时间和组合筛选") }
            IconButton(onClick = { savedOpen = true }) { Icon(Icons.Rounded.BookmarkBorder, "常用筛选和搜索历史") }
        }

        if (isSearching && !calendar) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { query = query.copy(searchAll = !query.searchAll) }) {
                    Text(if (query.searchAll) "全部历史 ▾" else "当前范围 ▾")
                }
                Text("金额=20  尾号=4321  单号=A1", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        LazyColumn(
            state = visibleState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                val pendingActive = "PENDING_REVIEW" in query.groups["状态"].orEmpty()
                val uncatActive = "待分类" in query.groups
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterChip(
                            selected = query.groups.isEmpty() && !query.cashDates,
                            onClick = { query = LedgerQuery(default); selectedDate = null },
                            label = { Text("全部") }
                        )
                    }
                    // Mutually exclusive quick triage filters: 待分类 (BOOKED) vs 待核对 (PENDING_REVIEW).
                    item {
                        FilterChip(
                            selected = uncatActive,
                            onClick = {
                                val clearedPending = if ("状态" in query.groups) {
                                    query.copy(groups = query.groups - "状态")
                                } else query
                                query = clearedPending.toggle("待分类", "待分类")
                            },
                            label = { Text("待分类") }
                        )
                    }
                    item {
                        FilterChip(
                            selected = pendingActive,
                            onClick = {
                                val clearedUncat = if ("待分类" in query.groups) {
                                    query.copy(groups = query.groups - "待分类")
                                } else query
                                query = clearedUncat.toggle("状态", "PENDING_REVIEW")
                            },
                            label = { Text("待核对") }
                        )
                    }
                    items(TransactionType.entries) { type ->
                        FilterChip(
                            selected = type.name in query.groups["类型"].orEmpty(),
                            onClick = { query = query.toggle("类型", type.name) },
                            label = { Text(type.label) }
                        )
                    }
                    if (!calendar && query.cashDates) {
                        item {
                            AssistChip(
                                onClick = { query = query.copy(cashDates = false) },
                                label = { Text("资金日期 ×") }
                            )
                        }
                    }
                    if (query.groups.isNotEmpty()) {
                        item {
                            AssistChip(
                                onClick = { panel = true },
                                label = { Text("筛选 ${query.groups.size}") }
                            )
                        }
                    }
                }
            }

            if (calendar) {
                item {
                    IncomeCalendar(
                        month = month,
                        rows = result.rows,
                        allocation = allocation,
                        selected = selected,
                        today = today,
                        net = netCalendar,
                        toggle = { netCalendar = !netCalendar },
                        onQuickAddDay = onQuickAddDay
                    ) { selectedDate = it?.toString() }
                }
            }

            if (loaded==0 && computed==null) item { Text("正在汇总完整范围…") }
            else item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().clickable { summaryExpanded = !summaryExpanded }
                ) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "$scopeLabel · ${allIds.size} 笔 · 待核对 ${totals.pending}",
                                style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                modifier = Modifier.weight(1f)
                            )
                            Icon(
                                if (summaryExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (summaryExpanded) "收起汇总" else "展开汇总",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            "支出 ${format(totals.expense)}   收入 ${format(totals.income)}",
                            style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true)
                        )
                        if (summaryExpanded) {
                            Text(
                                "退款到账 ${format(totals.refunds)}   转账 ${format(totals.transfers)}",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                "消费净额 ${format(totals.netExpense)} · 仅汇总已入账",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (suspects.isNotEmpty()) {
                                    AssistChip(
                                        onClick = { onOpenDuplicateGroup(suspects.first()) },
                                        label = { Text("疑似重复 ${suspects.size} 组") }
                                    )
                                }
                                if (filtered.isNotEmpty() && loaded>0) {
                                    AssistChip(
                                        onClick = { exportIds = allIds; confirmExport = true },
                                        label = { Text("导出结果") }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (result.excluded > 0) {
                item {
                    TextButton(onClick = { query = query.copy(includeUndatedTimes = !query.includeUndatedTimes) }) {
                        Text("${result.excluded} 笔仅有日期 · " + if (query.includeUndatedTimes) "移出结果" else "纳入查看")
                    }
                }
            }

            if (computed == null) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            if (computed != null && filtered.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("当前条件下没有流水", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { query = LedgerQuery(LedgerPeriod.ALL); calendar = false }) {
                                Text("查看全部历史")
                            }
                        }
                    }
                }
            }

            items(dayGroups, key = { it.first.toString() }) { (day, dayRows) ->
                // Trigger lazy window growth as user nears the bottom.
                if (!calendar && dayGroups.lastOrNull()?.first == day && limit < allIds.size) {
                    LaunchedEffect(day, filtered.size) { limit += 100 }
                }
                val dayTotals = ledgerTotals(dayRows, allocation)
                val dayNet = dayTotals.income - dayTotals.netExpense
                val weekLabel = day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA)

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${day.monthValue}月${day.dayOfMonth}日 $weekLabel",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "净 ${maskMoney("${if (dayNet >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(abs(dayNet))}", hide)}",
                                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                color = if (dayNet >= 0) colorForTransactionType(TransactionType.INCOME)
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.clickable { onQuickAddDay(day) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                                    Text("补记", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column {
                            dayRows.forEachIndexed { idx, tx ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 66.dp, end = 14.dp),
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                    )
                                }
                                val isSelected = tx.id in mergeSelectedIds
                                val cat = tx.categoryId?.let { categoryMap[it] }
                                TransactionRowCard(
                                    tx = tx,
                                    accountName = if (tx.unknownAccount) "账户待定" else accountMap[tx.accountId]?.let { formatAccountLabel(it) } ?: "账户",
                                    targetAccountName = tx.targetAccountId?.let { accountMap[it]?.name },
                                    categoryName = cat?.name,
                                    tagNames = state.txTagMap[tx.id].orEmpty().mapNotNull { tagMap[it]?.name },
                                    selected = isSelected,
                                    category = cat,
                                    grouped = true,
                                    hideAmounts = hide,
                                    multiSelect = mergeSelectMode,
                                    onClick = {
                                        if (mergeSelectMode) {
                                            mergeSelectedIds = if (isSelected) mergeSelectedIds - tx.id
                                            else mergeSelectedIds + tx.id
                                        } else {
                                            rememberSearch()
                                            onOpenTransaction(rows.first { it.id == tx.id })
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    batchTimeRows?.let { selectedRows ->
        BatchTimeDialog(vm, selectedRows) {
            batchTimeRows = null
            mergeSelectMode = false
            mergeSelectedIds = emptyList()
        }
    }

    if (showBatchSheet) {
        val targetIds = if (mergeSelectMode && mergeSelectedIds.isNotEmpty()) mergeSelectedIds else uncatExpenses
        val loadedSelected = remember(rows, targetIds) { rows.filter { it.id in targetIds } }
        val defaultCatType = if (
            mergeSelectMode &&
            loadedSelected.isNotEmpty() &&
            loadedSelected.all { it.type == TransactionType.INCOME }
        ) TransactionType.INCOME else TransactionType.EXPENSE
        var selectedCatType by remember(mergeSelectMode, targetIds) { mutableStateOf(defaultCatType) }
        val availableCats = remember(state.categories, selectedCatType) {
            state.categories.filter { it.type == selectedCatType && !it.isUncategorized }
        }
        var chosenCatId by remember(selectedCatType) { mutableStateOf(availableCats.firstOrNull()?.id.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showBatchSheet = false },
            title = { Text("批量归类 (${targetIds.size} 笔)") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (mergeSelectMode) "仅对所选记录中已入账且类型匹配的流水应用分类（转账与不匹配类型自动跳过），不学习商户。"
                        else "$scopeLabel · 合计 ${format(uncatSum)} · 仅本次筛选内的待分类支出，不学习商户",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (mergeSelectMode) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = selectedCatType == TransactionType.EXPENSE,
                                onClick = { selectedCatType = TransactionType.EXPENSE },
                                label = { Text("支出/退款分类") }
                            )
                            FilterChip(
                                selected = selectedCatType == TransactionType.INCOME,
                                onClick = { selectedCatType = TransactionType.INCOME },
                                label = { Text("收入分类") }
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        availableCats.forEach { cat ->
                            val cColor = parseCategoryColor(cat.colorHex, colorForTransactionType(selectedCatType))
                            FilterChip(
                                selected = chosenCatId == cat.id,
                                onClick = { chosenCatId = cat.id },
                                leadingIcon = {
                                    Icon(
                                        imageVector = iconForCategoryKey(cat.iconKey, selectedCatType),
                                        contentDescription = null,
                                        tint = cColor,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text(cat.name) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = chosenCatId.isNotBlank() && targetIds.isNotEmpty(),
                    onClick = {
                        onBatchCategorize(targetIds, chosenCatId)
                        showBatchSheet = false
                        mergeSelectMode = false
                        mergeSelectedIds = emptyList()
                    }
                ) { Text("应用归类") }
            },
            dismissButton = { TextButton(onClick = { showBatchSheet = false }) { Text("取消") } }
        )
    }
}
