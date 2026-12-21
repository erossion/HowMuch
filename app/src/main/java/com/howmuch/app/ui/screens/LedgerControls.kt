package com.howmuch.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.*
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.theme.colorForTransactionType
import java.time.LocalDate
import java.time.YearMonth
import java.math.BigDecimal

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LedgerFilters(
    state: MainUiState, initial: LedgerQuery, today: LocalDate, month: YearMonth,
    onClose: () -> Unit, onSave: (LedgerQuery) -> Unit, onApply: (LedgerQuery) -> Unit
) {
    var q by remember { mutableStateOf(initial) }
    var year by remember { mutableStateOf(month.year) }
    val valid = runCatching { q.range(today, state.settings.budgetCycleStartDay) }.isSuccess &&
        (q.min.isBlank() || cents(q.min) != null) && (q.max.isBlank() || cents(q.max) != null) &&
        (cents(q.min) ?: 0L) <= (cents(q.max) ?: Long.MAX_VALUE)
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("筛选流水", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = { q = LedgerQuery() }) { Text("重置") }
                Button(onClick = { onApply(q) }, enabled = valid) { Text("应用") }
            }
            if (!valid) Text("请检查日期顺序、时间格式和金额范围", color = MaterialTheme.colorScheme.error)
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
                Text("时间范围 · 北京时间", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LedgerPeriod.entries.forEach { period ->
                        FilterChip(q.period == period, onClick = {
                            q = if (period == LedgerPeriod.CUSTOM) q.month(month) else q.copy(period = period,searchAll = false)
                        }, label = { Text(period.label) })
                    }
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement = Arrangement.SpaceBetween,verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { year-- }) { Icon(Icons.Default.ChevronLeft,"上一年") }
                    Text("${year}年", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { year++ }) { Icon(Icons.Default.ChevronRight,"下一年") }
                }
                repeat(3) { row ->
                    Row {
                        repeat(4) { col ->
                            val m = row * 4 + col + 1
                            TextButton(modifier = Modifier.weight(1f),onClick = { onApply(q.month(YearMonth.of(year,m))) },enabled = valid) {
                                Text("${m}月")
                            }
                        }
                    }
                }
                if (q.period == LedgerPeriod.CUSTOM) {
                    Text("输入日期或精确到分钟，含起止分钟", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(q.from,{ q = q.copy(from = it,searchAll = false) }, Modifier.fillMaxWidth(),
                        label = { Text("从  yyyy-MM-dd HH:mm") }, singleLine = true)
                    OutlinedTextField(q.to,{ q = q.copy(to = it,searchAll = false) }, Modifier.fillMaxWidth(),
                        label = { Text("至  yyyy-MM-dd HH:mm") }, singleLine = true)
                }
                Text("金额范围（人民币元）", modifier = Modifier.padding(top = 12.dp),fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(q.min, { q=q.copy(min=it) },Modifier.weight(1f),label={ Text("最低") },singleLine=true)
                    OutlinedTextField(q.max, { q=q.copy(max=it) },Modifier.weight(1f),label={ Text("最高") },singleLine=true)
                }
                val sections = listOf(
                    "类型" to TransactionType.entries.map { it.name to it.label },
                    "状态" to TransactionStatus.entries.map { it.name to it.label },
                    "账户" to state.accounts.map { it.id to (it.name + " " + it.cardLast4.orEmpty()) },
                    "渠道" to listOf("微信","支付宝","云闪付").map { it to it },
                    "分类" to state.categories.map { it.id to it.name },
                    "标签" to state.tags.map { it.id to it.name },
                    "来源" to DataSource.entries.map { it.name to it.displayName },
                    "对账" to listOf("已对账","未对账").map { it to it },
                    "退款关联" to listOf("已关联","未关联").map { it to it }
                )
                sections.filter { it.second.isNotEmpty() }.forEach { (name, entries) ->
                    Text(name,Modifier.padding(top = 10.dp),fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        entries.forEach { (id,label) ->
                            FilterChip(id in q.groups[name].orEmpty(), { q = q.toggle(name,id) }, label = { Text(label) })
                        }
                    }
                }
                Text("其他条件",fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("待分类","多来源","疑似重复","有备注").forEach { name ->
                        FilterChip(
                            selected = name in q.groups,
                            onClick = { q=q.toggle(name,name) },
                            label = { Text(name) },
                            modifier = Modifier.testTag("filter_extra_$name")
                        )
                    }
                }
                Text("排序",fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LedgerSort.entries.forEach { sort ->
                        FilterChip(
                            selected = q.sort == sort,
                            onClick = { q=q.copy(sort=sort) },
                            label = { Text(sort.label) },
                            modifier = Modifier.testTag("filter_sort_${sort.name}")
                        )
                    }
                }
                OutlinedButton(
                    onClick = { onSave(q); onApply(q) },
                    enabled = valid,
                    modifier = Modifier.fillMaxWidth().testTag("filter_save_apply")
                ) {
                    Text("保存为常用筛选并应用")
                }
            }
        }
    }
}

private fun compact(cents: Long): String {
    val value = BigDecimal.valueOf(cents,2)
    return if (cents >= 1000000L) value.movePointLeft(4).setScale(1, java.math.RoundingMode.DOWN).toString()+"万"
        else value.stripTrailingZeros().toPlainString()
}

@Composable
internal fun IncomeCalendar(
    month: YearMonth, rows: List<TransactionEntity>, allocation: Map<String,Long>,
    selected: LocalDate?, today: LocalDate, net:Boolean, toggle:()->Unit, onDay: (LocalDate?) -> Unit
) {
    val byDay = remember(rows,allocation) { rows.groupBy { it.occurredAt.ledgerDate() }.mapValues { ledgerTotals(it.value,allocation) } }
    val offset = month.atDay(1).dayOfWeek.value - 1

    Column {
        Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically) {
            Text("收支日历",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
            TextButton(onClick = toggle) { Text(if (net) "消费净额 ▾" else "实际收支 ▾") }
        }
        Row(Modifier.fillMaxWidth()) {
            "一二三四五六日".forEach { day ->
                Box(Modifier.weight(1f).padding(vertical = 8.dp),contentAlignment = Alignment.Center) {
                    Text(day.toString(),style=MaterialTheme.typography.labelMedium)
                }
            }
        }
        repeat((month.lengthOfMonth()+offset+6)/7) { week ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { column ->
                    val number = week*7 + column - offset + 1
                    if (number !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f))
                    else {
                        val date = month.atDay(number)
                        val day = byDay[date]
                        val active = date == selected
                        Surface(Modifier.weight(1f).padding(1.dp).clickable { onDay(if (active) null else date) },
                            shape=MaterialTheme.shapes.small,
                            color = when {
                                active -> MaterialTheme.colorScheme.primaryContainer
                                date == today -> MaterialTheme.colorScheme.tertiaryContainer
                                else -> MaterialTheme.colorScheme.surfaceContainerLow
                            }) {
                            Column(Modifier.heightIn(min=78.dp).padding(vertical=4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                                Text(number.toString(),fontWeight = if (active || date==today) FontWeight.Bold else FontWeight.Normal)
                                if (day != null) {
                                    val spend = if (net) day.netExpense else day.expense
                                    if (spend > 0) Text("−"+compact(spend),fontSize=10.sp,lineHeight=13.sp,color=colorForTransactionType(TransactionType.EXPENSE))
                                    if (day.income > 0) Text("+"+compact(day.income),fontSize=10.sp,lineHeight=13.sp,color=colorForTransactionType(TransactionType.INCOME))
                                    if (!net && day.refunds>0) Text("退"+compact(day.refunds),fontSize=10.sp,lineHeight=13.sp,color=MaterialTheme.colorScheme.primary)
                                    if (day.pending>0) Text("待核",fontSize=10.sp,lineHeight=13.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
        Text(if (net) "已关联退款冲回原消费日" else "退款在到账日单列 · 点击日期查看明细",style=MaterialTheme.typography.bodySmall)
    }
}
