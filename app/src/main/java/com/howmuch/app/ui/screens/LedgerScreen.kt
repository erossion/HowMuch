package com.howmuch.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import androidx.compose.ui.platform.LocalContext
import com.howmuch.app.ui.settings.writeVerified
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.IconButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import com.howmuch.app.domain.engine.*
import kotlinx.serialization.json.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.YearMonth
import java.time.LocalDate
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.domain.model.reviewDisplayText
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.window
import com.howmuch.app.ui.ordered
import com.howmuch.app.ui.components.TransactionRowCard
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.tabularNumberStyle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToLong

enum class LedgerFilter(val label: String) {
    ALL("全部"),
    EXPENSE("仅支出"),
    INCOME("仅收入"),
    TRANSFER("内部转账"),
    REFUND("退款"),
    PENDING("待分类/待确认")
}

@Composable
fun LedgerScreen(
    vm:com.howmuch.app.ui.MainViewModel,
    state: MainUiState,
    onDay:(LocalDate?)->Unit,
    initialFilter: LedgerFilter = LedgerFilter.ALL,
    initialQuery: LedgerQuery? = null,
    onVisibleIds: (List<String>) -> Unit = {},
    onOpenTransaction: (TransactionEntity) -> Unit,
    onBatchCategorize: (List<String>, String) -> Unit,
    onManualMerge: (String, String) -> Unit,
    onMergeDuplicateGroup: (DuplicateSuspectGroup) -> Unit = {},
    onMergeAllHighConfidenceDuplicates: () -> Unit = {},
    onDismissDuplicateGroup: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ledger_filters",0) }
    val scope = rememberCoroutineScope()
    val today = LocalDate.now(ledgerZone)
    val default = LedgerPeriod.entries.find { it.name == state.settings.ledgerDefault } ?: LedgerPeriod.MONTH
    val start = initialQuery ?: when (initialFilter) {
        LedgerFilter.PENDING -> LedgerQuery(LedgerPeriod.ALL).toggle("状态",TransactionStatus.PENDING_REVIEW.name)
        LedgerFilter.ALL -> LedgerQuery(default)
        else -> LedgerQuery(default).toggle("类型", initialFilter.name)
    }
    val saver = remember { Saver<LedgerQuery, String>(
        save = { Json.encodeToString(LedgerQuery.serializer(),it) },
        restore = { runCatching { Json.decodeFromString(LedgerQuery.serializer(),it) }.getOrNull() }
    ) }
    var query by rememberSaveable(initialFilter,default,initialQuery,stateSaver = saver) { mutableStateOf(start) }
    var calendar by rememberSaveable { mutableStateOf(false) }
    var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
    var monthValue by rememberSaveable { mutableStateOf(YearMonth.from(today).toString()) }
    var panel by remember { mutableStateOf(false) }
    var savedOpen by remember { mutableStateOf(false) }
    var historyEnabled by remember { mutableStateOf(prefs.getBoolean("enabled",false)) }
    var saved by remember { mutableStateOf(prefs.getStringSet("saved",emptySet()).orEmpty().toSet()) }
    var history by remember { mutableStateOf(prefs.getStringSet("recent",emptySet()).orEmpty().toSet()) }
    var mergeSelectMode by remember { mutableStateOf(false) }
    var mergeSelectedIds by remember(query,selectedDate) { mutableStateOf<List<String>>(emptyList()) }
    var batchTime by remember { mutableStateOf(false) }
    var showBatchSheet by remember { mutableStateOf(false) }
    var showDuplicateDialog by remember { mutableStateOf(false) }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val tagMap = remember(state.tags) { state.tags.associateBy { it.id } }
    val budgetDay = state.settings.budgetCycleStartDay
    val normal = query.range(today,budgetDay)
    val month = if (calendar) YearMonth.parse(monthValue)
        else if (query.period == LedgerPeriod.ALL) YearMonth.from(today) else YearMonth.from(normal.startMs.ledgerDate())
    var netCalendar by rememberSaveable { mutableStateOf(false) }
    val effective = if (calendar) query.month(month).copy(cashDates=!netCalendar) else query
    val selected = if(calendar) selectedDate?.let(LocalDate::parse) else null
    LaunchedEffect(selected) { onDay(selected) }
    var computed by remember(state.revision,effective,today,budgetDay,calendar,state.txTagMap) { mutableStateOf<com.howmuch.app.ui.LedgerWindow?>(null) }
    var rows by remember(computed) { mutableStateOf(emptyList<TransactionEntity>()) }
    var limit by remember(effective,calendar) { mutableStateOf(100) }
    LaunchedEffect(state.revision,effective,today,budgetDay,calendar,state.txTagMap) {
        if(effective.text.isNotBlank()) kotlinx.coroutines.delay(160)
        computed=vm.timeline.window(effective,state,today,budgetDay)
    }
    LaunchedEffect(computed,limit) {
        val window=computed ?: return@LaunchedEffect
        rows=vm.timeline.ordered(if(calendar) window.ids else window.ids.take(limit))
    }
    val displayRows=remember(rows,effective.cashDates) { rows.map { it.displayDate(effective.cashDates) } }
    val result=LedgerResult(displayRows,computed?.excluded?:0,computed?.range?:normal)
    val filtered=remember(displayRows,selected) { if(selected==null) displayRows else displayRows.filter { it.occurredAt.ledgerDate()==selected } }
    val allIds=remember(computed,selected,filtered) { if(selected==null) computed?.ids.orEmpty() else filtered.map { it.id } }
    LaunchedEffect(allIds) { onVisibleIds(allIds) }
    val allocation=state.refunds
    val totals=if(selected==null) computed?.totals?:ledgerTotals(emptyList(),allocation) else ledgerTotals(filtered,allocation)
    val uncatExpenses=remember(computed,selected,allIds) {
        if(selected==null) computed?.uncategorized.orEmpty() else computed?.uncategorized.orEmpty().intersect(allIds.toSet()).toList()
    }
    val uncatSum=if(selected==null) computed?.uncatSum?:0 else filtered.filter { it.id in uncatExpenses }.sumOf { it.baseAmountCents }
    val suspects=remember(allIds,state.duplicateSuspects) {
        val ids=allIds.toHashSet()
        state.duplicateSuspects.filter { it.primary.id in ids && it.duplicate.id in ids }
    }
    val listState = rememberLazyListState()
    val searchState = rememberLazyListState()
    val calendarState = rememberLazyListState()
    val isSearching = query.text.isNotBlank()
    val visibleState = if (calendar) calendarState else if (isSearching) searchState else listState
    val scopeLabel = if (selected != null) selected.toString() else result.range.label
    val format = { value: Long -> AmountFormatter.formatCentsPlain(value) }
    fun jump(value: YearMonth) {
        if (calendar) monthValue = value.toString() else query = query.month(value)
        selectedDate = null
        scope.launch { visibleState.scrollToItem(0) }
    }
    fun rememberSearch() {
        if (historyEnabled && isSearching) {
            history = (listOf(query.text.trim()) + history).distinct().take(10).toSet()
            prefs.edit().putStringSet("recent",history).apply()
        }
    }
    var exportRows by remember { mutableStateOf<List<TransactionEntity>>(emptyList()) }
    var confirmExport by remember { mutableStateOf(false) }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val rows = exportRows
        exportRows = emptyList()
        if (uri != null && rows.isNotEmpty()) scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    val text = ledgerCsv(rows,state.accounts,state.categories)
                    context.writeVerified(uri, text.toByteArray())
                }.isSuccess
            }
            Toast.makeText(context,if (success) "已写入 ${rows.size} 笔" else "导出失败，请检查文件权限",Toast.LENGTH_LONG).show()
        }
    }
    if (confirmExport) AlertDialog(onDismissRequest={confirmExport=false},title={Text("导出明文 CSV")},
        text={Text("$scopeLabel · ${allIds.size} 笔，包含备注、账户和订单号。请妥善保管。")},
        confirmButton={TextButton(onClick={confirmExport=false; scope.launch { exportRows=vm.timeline.ordered(allIds).map { it.displayDate(effective.cashDates) }; exporter.launch("HowMuch-$today.csv") }}){Text("选择位置")}},
        dismissButton={TextButton(onClick={confirmExport=false}){Text("取消")}})
    if (panel) LedgerFilters(state,query,today,month,{panel=false}, { q ->
        saved = saved + Json.encodeToString(LedgerQuery.serializer(),q)
        prefs.edit().putStringSet("saved",saved).apply()
    }) {
        query = it
        if (calendar) {
            calendar = false
            selectedDate = null
        }
        panel = false
        scope.launch { listState.scrollToItem(0); searchState.scrollToItem(0) }
    }
    if (savedOpen) AlertDialog(onDismissRequest = { savedOpen=false },title={Text("常用筛选和搜索历史")},
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (saved.isEmpty()) Text("在筛选面板底部保存常用组合。")
                saved.forEach { raw ->
                    val stored = runCatching { Json.decodeFromString(LedgerQuery.serializer(),raw) }.getOrNull()
                    if (stored != null) Row(verticalAlignment=Alignment.CenterVertically) {
                        TextButton(onClick = { query=stored; calendar=false; savedOpen=false },modifier=Modifier.weight(1f)) {
                            Text(listOf(stored.period.label,stored.text,stored.from,stored.to,stored.groups.keys.joinToString(" · "),
                                stored.min,stored.max,stored.sort.label).filter { it.isNotBlank() }.joinToString(" "))
                        }
                        IconButton(onClick={saved=saved-raw; prefs.edit().putStringSet("saved",saved).apply()}) { Icon(Icons.Default.Delete,"删除筛选") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("在本机记录已提交的搜索",Modifier.weight(1f))
                    Switch(historyEnabled,{ historyEnabled=it; prefs.edit().putBoolean("enabled",it).apply() })
                }
                history.forEach { past ->
                    TextButton(onClick={query=query.copy(text=past,searchAll=true); calendar=false; savedOpen=false}) { Text(past) }
                }
                TextButton(onClick={history=emptySet();prefs.edit().remove("recent").apply()}){Text("清空搜索历史")}
            }
        }, confirmButton = { TextButton(onClick={savedOpen=false}){ Text("关闭") } })
    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { jump(month.minusMonths(1)) }) { Icon(Icons.Default.ChevronLeft,"上个月") }
            TextButton(onClick = { panel = true },modifier = Modifier.weight(1f)) {
                Text(if (calendar || query.period !in listOf(LedgerPeriod.MONTH,LedgerPeriod.LAST_MONTH,LedgerPeriod.CUSTOM))
                    (if (calendar) "${month.year}年${month.monthValue}月" else query.period.label)
                    else "${month.year}年${month.monthValue}月",fontWeight=FontWeight.Bold)
            }
            IconButton(onClick = { jump(month.plusMonths(1)) }) { Icon(Icons.Default.ChevronRight,"下个月") }
            TextButton(onClick = {
                if (calendar) { jump(YearMonth.from(today)); selectedDate = today.toString() }
                else query=query.copy(period=LedgerPeriod.TODAY,searchAll=false)
            }) { Text("今天") }
            IconButton(onClick = {
                if (!calendar) monthValue=month.toString()
                selectedDate=null
                calendar=!calendar
            }) { Icon(if (calendar) Icons.Default.List else Icons.Default.CalendarMonth,if (calendar) "流水列表" else "收支日历") }
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            OutlinedTextField(value=query.text,onValueChange={ text ->
                query=query.copy(text=text,searchAll=if (text.isBlank() || query.text.isBlank()) true else query.searchAll)
                if (text.isNotBlank()) calendar=false
            },modifier=Modifier.weight(1f),singleLine=true,leadingIcon={Icon(Icons.Default.Search,null)},
                placeholder={Text("搜索全部历史")},trailingIcon={
                    if (isSearching) IconButton(onClick={query=query.copy(text="",searchAll=true)}) { Icon(Icons.Default.Close,"退出搜索") }
                },keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={rememberSearch();defaultKeyboardAction(ImeAction.Search)}))
            IconButton(onClick={panel=true}) { Icon(Icons.Default.Tune,"时间和组合筛选") }
            IconButton(onClick={savedOpen=true}) { Icon(Icons.Default.BookmarkBorder,"常用筛选和搜索历史") }
        }
        if (isSearching && !calendar) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={query=query.copy(searchAll=!query.searchAll)}) { Text(if (query.searchAll) "全部历史 ▾" else "当前范围 ▾") }
                Text("金额=20  尾号=4321  单号=A1", style=MaterialTheme.typography.labelSmall)
            }
        }
        LazyColumn(state=visibleState,modifier=Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            item {
                LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    item { FilterChip(query.groups.isEmpty(),{query=LedgerQuery(default);selectedDate=null},label={Text("清空筛选")}) }
                    item { FilterChip(query.groups.isNotEmpty(),{panel=true},label={Text("筛选 · ${query.groups.size}")}) }
                    item { FilterChip("待分类" in query.groups,{query=query.toggle("待分类","待分类")},label={Text("待分类")}) }
                    item { FilterChip("PENDING_REVIEW" in query.groups["状态"].orEmpty(),{query=query.toggle("状态","PENDING_REVIEW")},label={Text("待核对")}) }
                    items(TransactionType.entries) { type ->
                        FilterChip(type.name in query.groups["类型"].orEmpty(),{query=query.toggle("类型",type.name)},label={Text(type.label)})
                    }
                }
            }
            if (calendar) item {
                IncomeCalendar(month,result.rows,allocation,selected,today,netCalendar,{netCalendar=!netCalendar}) { selectedDate = it?.toString() }
            }
            item {
                Surface(shape = MaterialTheme.shapes.large,color=MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(5.dp)) {
                        Text("$scopeLabel · ${allIds.size} 笔 · 待核对 ${totals.pending}",style=MaterialTheme.typography.labelMedium)
                        Text("支出 ${format(totals.expense)}   收入 ${format(totals.income)}",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                        Text("退款到账 ${format(totals.refunds)}   转账 ${format(totals.transfers)}",style=MaterialTheme.typography.bodySmall)
                        Text("消费净额 ${format(totals.netExpense)} · 仅汇总已入账", style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (result.excluded>0) item {
                TextButton(onClick={query=query.copy(includeUndatedTimes=!query.includeUndatedTimes)}) {
                    Text("${result.excluded} 笔仅有日期 · " + if (query.includeUndatedTimes) "移出结果" else "纳入查看")
                }
            }
            item {
                LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    if (!calendar && query.cashDates) item {
                        AssistChip(onClick={query=query.copy(cashDates=false)},label={Text("资金日期 · 切回发生时间")})
                    }
                    if (uncatExpenses.isNotEmpty()) item {
                        AssistChip(onClick={showBatchSheet=true},label={Text("批量归类 ${uncatExpenses.size}")})
                    }
                    if (suspects.isNotEmpty()) item {
                        AssistChip(onClick={showDuplicateDialog=true},label={Text("疑似重复 ${suspects.size}")})
                    }
                    if (filtered.isNotEmpty()) item {
                        AssistChip(onClick={confirmExport=true},label={Text("导出结果")})
                    }
                    item { AssistChip(onClick={vm.previewUndoTimes()},label={Text("撤销批量改时")}) }
                    if (filtered.isNotEmpty()) item {
                        AssistChip(onClick={mergeSelectMode=!mergeSelectMode;mergeSelectedIds=emptyList()},
                            label={Text(if (mergeSelectMode) "取消多选" else "多选 · 合并或改时")})
                    }
                    if(mergeSelectMode && mergeSelectedIds.isNotEmpty()) item {
                        Button(onClick={batchTime=true}) { Text("批量改时 ${mergeSelectedIds.size}") }
                    }
                    if (mergeSelectMode && mergeSelectedIds.size==2) item {
                        Button(onClick={
                            onManualMerge(mergeSelectedIds[0],mergeSelectedIds[1])
                            mergeSelectMode=false
                            mergeSelectedIds=emptyList()
                        }) { Text("保留首笔并合并") }
                    }
                }
            }
            if (computed == null) item {
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (computed != null && filtered.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("当前条件下没有流水")
                    TextButton(onClick={query=LedgerQuery(LedgerPeriod.ALL);calendar=false}) { Text("查看全部历史") }
                }
            }
            itemsIndexed(filtered,key={_,tx->tx.id}) { position,tx ->
                if(!calendar && position==filtered.size-1 && limit<allIds.size) LaunchedEffect(position) { limit+=100 }
                Column {
                    if (position==0 || filtered[position-1].occurredAt.ledgerDate()!=tx.occurredAt.ledgerDate()) {
                        Text(tx.occurredAt.ledgerDate().toString(),style=MaterialTheme.typography.labelLarge,
                            fontWeight=FontWeight.Bold,modifier=Modifier.padding(vertical=6.dp))
                    }
                    tx.reviewDisplayText?.let { reason ->
                        Text(reason, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    }
                    val isSelected=tx.id in mergeSelectedIds
                    TransactionRowCard(
                        tx=tx, accountName=if (tx.unknownAccount) "账户待定" else accountMap[tx.accountId]?.name ?: "账户",
                        targetAccountName=tx.targetAccountId?.let { accountMap[it]?.name },
                        categoryName=tx.categoryId?.let { categoryMap[it]?.name },
                        tagNames=state.txTagMap[tx.id].orEmpty().mapNotNull { tagMap[it]?.name },
                        selected=isSelected,onClick={
                            if (mergeSelectMode) {
                                mergeSelectedIds=when {
                                    isSelected -> mergeSelectedIds-tx.id
                                    else -> mergeSelectedIds+tx.id
                                }
                            } else {
                                rememberSearch()
                                onOpenTransaction(rows.first { it.id==tx.id })
                            }
                        })
                }
            }
            item { Spacer(Modifier.height(88.dp)) }
        }
    }

    if (showDuplicateDialog && suspects.isNotEmpty()) {
        DuplicateReviewDialog(
            suspects = suspects,
            accountMap = accountMap,
            onDismiss = { showDuplicateDialog = false },
            onMergeGroup = onMergeDuplicateGroup,
            onMergeAllHighConfidence = { suspects.filter { it.highConfidence }.forEach(onMergeDuplicateGroup) },
            onDismissPair = onDismissDuplicateGroup
        )
    }

    if(batchTime) com.howmuch.app.ui.components.BatchTimeDialog(vm,rows.filter { it.id in mergeSelectedIds }) {
        batchTime=false;mergeSelectMode=false;mergeSelectedIds=emptyList()
    }
    if (showBatchSheet) {
        val expCats = state.categories.filter { it.type == TransactionType.EXPENSE && !it.isUncategorized }
        var chosenCatId by remember { mutableStateOf(expCats.firstOrNull()?.id.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showBatchSheet = false },
            title = { Text("一键批量归类 (${uncatExpenses.size} 笔待分类支出)") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("$scopeLabel · 合计 ${format(uncatSum)} · 仅本次筛选内的待分类支出，不学习商户")
                    expCats.forEach { cat ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = chosenCatId == cat.id,
                                onClick = { chosenCatId = cat.id },
                                label = { Text(cat.name) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = chosenCatId.isNotBlank(),
                    onClick = {
                        onBatchCategorize(uncatExpenses, chosenCatId)
                        showBatchSheet = false
                    }
                ) { Text("全部归类") }
            },
            dismissButton = {
                TextButton(onClick = { showBatchSheet = false }) { Text("取消") }
            }
        )
    }
}

@Composable
fun DuplicateReviewDialog(
    suspects: List<DuplicateSuspectGroup>,
    accountMap: Map<String, AccountEntity>,
    onDismiss: () -> Unit,
    onMergeGroup: (DuplicateSuspectGroup) -> Unit,
    onMergeAllHighConfidence: () -> Unit,
    onDismissPair: (String) -> Unit
) {
    val highCount = suspects.count { it.highConfidence }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("疑似重复账单核对 (${suspects.size}组)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (highCount > 0) {
                    Button(
                        onClick = onMergeAllHighConfidence,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("一键合并高置信度组 ($highCount 组)")
                    }
                }
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().height(360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(suspects, key = { it.pairKey }) { initial ->
                        var chosen by remember(initial) { mutableStateOf(initial.alternatives.size <= 1) }
                        var selected by remember(initial) { mutableStateOf(initial.primary) }
                        val group = initial.copy(primary = selected, pairKey = DuplicateDetector.pairKeyFor(selected.id,initial.duplicate.id))
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${if (group.highConfidence) "【高置信】" else "【疑似】"}${group.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (group.highConfidence) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "凭据一 · ${group.primary.title}  ${AmountFormatter.formatSigned(group.primary.baseAmountCents, group.primary.type)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "  ${AmountFormatter.formatDateTimeShort(group.primary.occurredAt)} · ${if (group.primary.unknownAccount) "账户待定" else accountMap[group.primary.accountId]?.name ?: "账户"} · ${group.primary.mergedSources}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "凭据二 · ${group.duplicate.title}  ${AmountFormatter.formatSigned(group.duplicate.baseAmountCents, group.duplicate.type)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "  ${AmountFormatter.formatDateTimeShort(group.duplicate.occurredAt)} · ${if (group.duplicate.unknownAccount) "账户待定" else accountMap[group.duplicate.accountId]?.name ?: "账户"} · ${group.duplicate.mergedSources}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (initial.alternatives.size > 1) {
                                    Text("请选择对应的银行流水，共 ${initial.alternatives.size} 条")
                                    initial.alternatives.forEachIndexed { i, candidate ->
                                        val balance = candidate.evidence.firstOrNull()?.reportedBalance
                                        TextButton(onClick = { selected = candidate; chosen = true }) {
                                            Text((if (chosen && selected.id == candidate.id) "✓ " else "") + "${i+1} · ${candidate.title}" +
                                                (balance?.let { " · 余额 " + AmountFormatter.formatCentsPlain(it) } ?: ""))
                                        }
                                    }
                                }
                                val block = mergeBlock(group.primary, group.duplicate)
                                val rows = listOf(group.primary,group.duplicate)
                                val booked = rows.count { it.status == TransactionStatus.BOOKED }
                                Text(block ?: when {
                                    !chosen -> "请先指定银行流水，未选时不执行合并"
                                    group.duplicate.type == TransactionType.TRANSFER && initial.alternatives.isNotEmpty() ->
                                        "银行侧只记一次，同时补记钱包侧变动，请核对双方"
                                    booked == 2 -> "合并将冲回一笔重复分录，请核对余额基准"
                                    booked == 1 -> "保留已入账记录，仅补充凭据"
                                    rows.all { it.unknownAccount } -> "合并后待确认，不变动余额"
                                    else -> "确认同笔后按已识别账户入账，已覆盖部分只调整差额"
                                }, style = MaterialTheme.typography.bodySmall)
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(enabled = chosen && block == null, onClick = { onMergeGroup(group) }, modifier = Modifier.weight(1f)) {
                                        Text("合并为一笔")
                                    }
                                    OutlinedButton(enabled = chosen, onClick = { onDismissPair(group.pairKey) }, modifier = Modifier.weight(1f)) {
                                        Text("不是重复")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionDetailSheet(
    vm:com.howmuch.app.ui.MainViewModel,
    tx: TransactionEntity,
    state: MainUiState,
    loadRawEvents: suspend (String) -> List<RawEventEntity>,
    onDismiss: () -> Unit,
    onSave: suspend (
        newType: TransactionType,
        newTitle: String,
        newCategoryId: String?,
        newAccountId: String,
        newTargetAccountId: String?,
        newUserNote: String,
        newTagIds: List<String>,
        learnMerchant: Boolean,
        newAmountCents: Long?, time:BookTime
    ) -> TransactionSaveResult,
    onConfirmPending: () -> Unit,
    onRefund: (String?) -> Unit,
    onSame: (String) -> Unit,
    visibleIds: List<String>,
    onNavigate: (String) -> Unit,
    onReloadLatest: (TransactionEntity) -> Unit,
    onSplit: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScope = rememberCoroutineScope()
    var selectedType by remember(tx.id) { mutableStateOf(tx.type) }
    var titleText by remember(tx.id) { mutableStateOf(tx.title) }
    var amountText by remember(tx.id) {
        mutableStateOf(
            if (tx.baseAmountCents > 0L) String.format(Locale.US, "%.2f", tx.baseAmountCents / 100.0) else ""
        )
    }
    val repay = tx.transferSubType == com.howmuch.app.domain.model.TransferSubType.CREDIT_CARD_REPAY
    val onlyCard = repay && tx.targetAccountId == null &&
        state.accounts.any { it.id == tx.accountId && it.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD }
    var selectedAccountId by remember(tx.id) { mutableStateOf(if (onlyCard || tx.unknownAccount) "" else tx.accountId) }
    var selectedTargetAccountId by remember(tx.id) { mutableStateOf(if (onlyCard) tx.accountId else tx.targetAccountId) }
    var selectedCategoryId by remember(tx.id) { mutableStateOf(tx.categoryId) }
    var userNote by remember(tx.id) { mutableStateOf(tx.userNote) }
    var selectedTagIds by remember(tx.id) { mutableStateOf(state.txTagMap[tx.id].orEmpty().toSet()) }
    var learnMerchant by remember(tx.id) { mutableStateOf(true) }
    var time by remember(tx.id) { mutableStateOf(tx.bookTime()) }
    var rawEvents by remember(tx.id) { mutableStateOf<List<RawEventEntity>>(emptyList()) }
    var saving by remember(tx.id) { mutableStateOf(false) }
    var saveError by remember(tx.id) { mutableStateOf<String?>(null) }
    var conflictTx by remember(tx.id) { mutableStateOf<TransactionEntity?>(null) }
    var requestSeq by remember(tx.id) { androidx.compose.runtime.mutableIntStateOf(0) }

    val needsFee = tx.status == TransactionStatus.PENDING_REVIEW &&
        tx.evidence.any { it.business == "零钱提现" && (it.feeCents ?: 0) > 0 }
    val isZeroPlaceholder = tx.baseAmountCents == 0L
    val resolvedAmountCents = if (isZeroPlaceholder) {
        ((amountText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L)
    } else {
        tx.baseAmountCents
    }

    LaunchedEffect(tx.id) {
        rawEvents = loadRawEvents(tx.id)
    }

    val filteredCats = remember(state.categories, selectedType) {
        val catType = if (selectedType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
        state.categories.filter { it.type == catType }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("流水详情与编辑", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    text = if (isZeroPlaceholder && resolvedAmountCents <= 0L) {
                        "待补金额"
                    } else {
                        AmountFormatter.formatSigned(
                            baseCents = resolvedAmountCents,
                            type = selectedType,
                            originalCents = if (isZeroPlaceholder) resolvedAmountCents else tx.originalAmountCents,
                            originalCurrency = tx.originalCurrency
                        )
                    },
                    style = tabularNumberStyle(MaterialTheme.typography.headlineSmall, bold = true),
                    color = colorForTransactionType(selectedType)
                )
            }

            val position = visibleIds.indexOf(tx.id)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                if (position > 0) TextButton(onClick = { onNavigate(visibleIds[position-1]) }) { Text("上一笔") }
                tx.relatedTransactionId?.let { id ->
                    TextButton(onClick = { onNavigate(id) }) { Text("查看关联流水") }
                }
                if (position >= 0 && position+1 < visibleIds.size)
                    TextButton(onClick = { onNavigate(visibleIds[position+1]) }) { Text("下一笔") }
            }
            if (tx.status == TransactionStatus.PENDING_REVIEW) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (isZeroPlaceholder) "此条来自微信无金额通知，请补填金额或导入微信账单自动核销"
                            else tx.reviewDisplayText ?: "请核实这笔流水",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        if (!isZeroPlaceholder && !tx.hasReviewReason) {
                            Button(onClick = { onConfirmPending(); onDismiss() }) { Text("确认入账") }
                        }
                    }
                }
            }

            if (tx.status == TransactionStatus.BOOKED && tx.type == TransactionType.REFUND) {
                var showOriginals by remember(tx.id) { mutableStateOf(false) }
                tx.reviewDisplayText?.let { Text(it,color=MaterialTheme.colorScheme.error) }
                if (needsFee) Text("请在账单导入中绑定银行卡并重选原文件，确认提现手续费口径。")
                TextButton(onClick = { showOriginals = true }) {
                    Text(if (tx.relatedTransactionId == null) "选择退款原单" else "更改退款原单")
                }
                if (showOriginals) {
                    val available by androidx.compose.runtime.produceState(emptyList<TransactionEntity>(),tx,state.revision) {
                        value=vm.timeline.refundCandidates(tx.occurredAt,tx.originalCurrency,tx.baseAmountCents)
                    }
                    val candidates = remember(available,state.transactions,tx) {
                        val allocation = refundAllocations(state.transactions.filterNot { it.id == tx.id })
                        available.filter { x ->
                            x.status == TransactionStatus.BOOKED && x.type == TransactionType.EXPENSE &&
                            x.occurredAt <= tx.occurredAt && x.originalCurrency == tx.originalCurrency &&
                            x.baseAmountCents - (allocation[x.id] ?: 0L) >= tx.baseAmountCents
                        }.sortedWith(compareByDescending<TransactionEntity> { it.merchant == tx.merchant }
                            .thenByDescending { it.accountId == tx.accountId }.thenByDescending { it.occurredAt })
                    }
                    AlertDialog(onDismissRequest = { showOriginals = false },
                        title = { Text("选择原支出 · 仅调整消费归属") },
                        text = { LazyColumn {
                            if (candidates.isEmpty()) item { Text("没有可用原支出，请先核对消费记录") }
                            items(candidates) { original ->
                                TextButton(onClick = { onRefund(original.id); onDismiss() }) {
                                    Text(AmountFormatter.formatDateTimeShort(original.occurredAt) + " · " +
                                        original.title + " · " + AmountFormatter.formatCentsPlain(original.baseAmountCents) +
                                        " · " + state.accounts.find { it.id == original.accountId }?.name.orEmpty())
                                }
                            }
                        } },
                        confirmButton = { TextButton(onClick = { showOriginals = false }) { Text("取消") } },
                        dismissButton = { if (tx.relatedTransactionId != null) TextButton(onClick = {
                            onRefund(null); onDismiss()
                        }) { Text("解除关联") } })
                }
            }
            tx.evidence.forEach { proof ->
                Text(listOfNotNull(proof.source, proof.channel, proof.merchant, proof.last4?.let { "尾号 $it" },
                    proof.order?.let { "单号 $it" }, BookTime(proof.time,proof.dateOnly).display(),
                    AmountFormatter.formatCentsPlain(proof.amount)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            tx.candidateId?.let { id ->
                val found by androidx.compose.runtime.produceState<TransactionEntity?>(null,id,state.revision) { value=vm.fetch(id) }
                found?.takeIf { it.status==TransactionStatus.BOOKED }?.let { candidate ->
                    Text("已有记录 · ${candidate.title} · ${state.accounts.find { it.id == candidate.accountId }?.name} · ${AmountFormatter.formatCentsPlain(candidate.baseAmountCents)}")
                    if (candidate.type == tx.type && candidate.baseAmountCents == tx.baseAmountCents && tx.type != TransactionType.TRANSFER) {
                        OutlinedButton(onClick = { onSame(id); onDismiss() }) { Text("同一笔，合并来源，余额不变") }
                    }
                }
            }
            if (isZeroPlaceholder) {
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("补全真实金额 (元)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Text("发生时间 · 中国标准时间")
            com.howmuch.app.ui.components.TimeField(time) { time=it }
            if(time!=tx.bookTime()) Text(vm.impact(tx,time))
            tx.fundsAt?.let { Text("实际资金时间  "+BookTime(it,tx.sourceDateOnly?:false).display()) }
            tx.sourceAt?.let { Text("原记录  "+BookTime(it,tx.sourceDateOnly?:false).display()) }
            OutlinedTextField(
                value = titleText,
                onValueChange = { titleText = it },
                label = { Text("标题/商户") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TransactionType.entries.forEach { t ->
                    FilterChip(
                        selected = selectedType == t,
                        onClick = {
                            selectedType = t
                            if (t == TransactionType.TRANSFER) selectedCategoryId = null
                            else if (state.categories.none { it.id == selectedCategoryId && it.type == t }) {
                                selectedCategoryId = state.categories.firstOrNull { it.type == t && !it.isUncategorized }?.id
                            }
                        },
                        label = { Text(t.label) }
                    )
                }
            }

            if (selectedType != TransactionType.TRANSFER) {
                Text("${selectedType.label}分类", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    filteredCats.forEach { cat ->
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = cat.id },
                            leadingIcon = if (selectedCategoryId == cat.id) {
                                { Icon(Icons.Default.Check, null) }
                            } else null,
                            label = { Text(cat.name) }
                        )
                    }
                }
            }

            Text(if (selectedType == TransactionType.TRANSFER) "转出账户" else "账户", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                state.accounts.forEach { acc ->
                    FilterChip(
                        selected = selectedAccountId == acc.id,
                        onClick = { selectedAccountId = acc.id },
                        label = { Text(acc.name) }
                    )
                }
            }

            if (selectedType == TransactionType.TRANSFER) {
                Text("转入账户", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.accounts.filter { it.id != selectedAccountId }.forEach { acc ->
                        FilterChip(
                            selected = selectedTargetAccountId == acc.id,
                            onClick = { selectedTargetAccountId = acc.id },
                            label = { Text(acc.name) }
                        )
                    }
                }
            }

            if (state.tags.isNotEmpty()) {
                Text("标签", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.tags.forEach { tag ->
                        val active = tag.id in selectedTagIds
                        FilterChip(
                            selected = active,
                            onClick = {
                                selectedTagIds = if (active) selectedTagIds - tag.id else selectedTagIds + tag.id
                            },
                            label = { Text("#${tag.name}") }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = userNote,
                onValueChange = { userNote = it },
                label = { Text("个人备注（手动填写，不会被系统覆盖）") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )

            if (tx.autoNote.isNotBlank()) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("系统自动明细（只读审计）", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        Text(tx.autoNote, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            if (!tx.merchant.isNullOrBlank() && selectedType != TransactionType.TRANSFER) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("记住「${tx.merchant}」的分类习惯", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = learnMerchant, onCheckedChange = { learnMerchant = it })
                }
            }

            if (rawEvents.isNotEmpty()) {
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("原始渠道快照 (${rawEvents.size}条)", style = MaterialTheme.typography.labelLarge)
                    if (tx.evidence.size > 1 && tx.type != TransactionType.TRANSFER) {
                        OutlinedButton(onClick = { onSplit(); onDismiss() }) {
                            Icon(Icons.Default.CallSplit, null)
                            Spacer(Modifier.width(4.dp))
                            Text("拆出待核对来源")
                        }
                    }
                }
                rawEvents.forEach { raw ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text("${raw.source.displayName} · ${AmountFormatter.formatDateTimeShort(raw.occurredAt)}", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text("${raw.rawTitle} ${raw.rawContent}".trim(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            saveError?.let { message ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        conflictTx?.let { latest ->
                            TextButton(
                                onClick = { onReloadLatest(latest) }
                            ) { Text("加载最新版本（丢弃当前草稿）") }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OutlinedButton(enabled = !saving, onClick = { onDelete(); onDismiss() }) {
                    Icon(Icons.Default.Delete, null)
                    Spacer(Modifier.width(4.dp))
                    Text("删除")
                }
                Row {
                    OutlinedButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = !saving && !needsFee && resolvedAmountCents > 0L && selectedAccountId.isNotBlank() &&
                            (selectedType != TransactionType.TRANSFER || (!selectedTargetAccountId.isNullOrBlank() &&
                                selectedAccountId != selectedTargetAccountId && (!repay || state.accounts.any {
                                    it.id == selectedTargetAccountId && it.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD
                                }))),
                        onClick = {
                            if (saving) return@Button
                            saving = true
                            saveError = null
                            conflictTx = null
                            val seq = ++requestSeq
                            sheetScope.launch {
                                val result = onSave(
                                    selectedType,
                                    titleText,
                                    selectedCategoryId,
                                    selectedAccountId,
                                    selectedTargetAccountId,
                                    userNote,
                                    selectedTagIds.toList(),
                                    learnMerchant,
                                    if (isZeroPlaceholder) resolvedAmountCents else null,
                                    time
                                )
                                if (seq != requestSeq) return@launch
                                saving = false
                                when (result) {
                                    is TransactionSaveResult.Success -> onDismiss()
                                    is TransactionSaveResult.Conflict -> {
                                        saveError = result.message
                                        conflictTx = result.latest
                                    }
                                    is TransactionSaveResult.ValidationError -> {
                                        saveError = result.message
                                    }
                                    is TransactionSaveResult.Failure -> {
                                        saveError = result.message
                                    }
                                }
                            }
                        }
                    ) {
                        Text(
                            when {
                                saving -> "保存中..."
                                tx.status == TransactionStatus.PENDING_REVIEW -> "单独入账"
                                else -> "保存"
                            }
                        )
                    }
                }
            }
        }
    }
}
