package com.howmuch.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.LedgerPeriod
import com.howmuch.app.domain.engine.LedgerQuery
import com.howmuch.app.domain.engine.LedgerSort
import com.howmuch.app.domain.engine.cents
import com.howmuch.app.domain.engine.ledgerDate
import com.howmuch.app.domain.engine.ledgerTotals
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.theme.warningColor
import java.math.BigDecimal
import java.time.LocalDate
import java.time.YearMonth

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LedgerFilters(
    state: MainUiState,
    initial: LedgerQuery,
    today: LocalDate,
    month: YearMonth,
    onClose: () -> Unit,
    onSave: (LedgerQuery) -> Unit,
    onApply: (LedgerQuery) -> Unit
) {
    var q by remember { mutableStateOf(initial) }
    var year by remember { mutableStateOf(month.year) }
    val valid = runCatching { q.range(today, state.settings.budgetCycleStartDay) }.isSuccess &&
        (q.min.isBlank() || cents(q.min) != null) && (q.max.isBlank() || cents(q.max) != null) &&
        (cents(q.min) ?: 0L) <= (cents(q.max) ?: Long.MAX_VALUE)
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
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
                        FilterChip(
                            selected = q.period == period,
                            onClick = {
                                q = if (period == LedgerPeriod.CUSTOM) q.month(month) else q.copy(period = period, searchAll = false)
                            },
                            label = { Text(period.label) }
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { year-- }) { Icon(Icons.Rounded.ChevronLeft, "上一年") }
                    Text("${year}年", style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = { year++ }) { Icon(Icons.Rounded.ChevronRight, "下一年") }
                }
                repeat(3) { row ->
                    Row {
                        repeat(4) { col ->
                            val m = row * 4 + col + 1
                            TextButton(
                                modifier = Modifier.weight(1f),
                                onClick = { onApply(q.month(YearMonth.of(year, m))) },
                                enabled = valid
                            ) { Text("${m}月") }
                        }
                    }
                }
                if (q.period == LedgerPeriod.CUSTOM) {
                    Text("输入日期或精确到分钟，含起止分钟", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        q.from,
                        { q = q.copy(from = it, searchAll = false) },
                        Modifier.fillMaxWidth(),
                        label = { Text("从  yyyy-MM-dd HH:mm") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        q.to,
                        { q = q.copy(to = it, searchAll = false) },
                        Modifier.fillMaxWidth(),
                        label = { Text("至  yyyy-MM-dd HH:mm") },
                        singleLine = true
                    )
                }
                Text("金额范围（人民币元）", modifier = Modifier.padding(top = 12.dp), fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(q.min, { q = q.copy(min = it) }, Modifier.weight(1f), label = { Text("最低") }, singleLine = true)
                    OutlinedTextField(q.max, { q = q.copy(max = it) }, Modifier.weight(1f), label = { Text("最高") }, singleLine = true)
                }
                val sections = listOf(
                    "类型" to TransactionType.entries.map { it.name to it.label },
                    "状态" to TransactionStatus.entries.map { it.name to it.label },
                    "账户" to state.accounts.map { it.id to (it.name + " " + it.cardLast4.orEmpty()) },
                    "渠道" to listOf("微信", "支付宝", "云闪付").map { it to it },
                    "分类" to state.categories.map { it.id to it.name },
                    "标签" to state.tags.map { it.id to it.name },
                    "来源" to DataSource.entries.map { it.name to it.displayName },
                    "对账" to listOf("已对账", "未对账").map { it to it },
                    "退款关联" to listOf("已关联", "未关联").map { it to it }
                )
                sections.filter { it.second.isNotEmpty() }.forEach { (name, entries) ->
                    Text(name, Modifier.padding(top = 10.dp), fontWeight = FontWeight.Bold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        entries.forEach { (id, label) ->
                            FilterChip(id in q.groups[name].orEmpty(), { q = q.toggle(name, id) }, label = { Text(label) })
                        }
                    }
                }
                Text("其他条件", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("待分类", "多来源", "疑似重复", "有备注").forEach { name ->
                        FilterChip(
                            selected = name in q.groups,
                            onClick = { q = q.toggle(name, name) },
                            label = { Text(name) },
                            modifier = Modifier.testTag("filter_extra_$name")
                        )
                    }
                }
                Text("排序", fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LedgerSort.entries.forEach { sort ->
                        FilterChip(
                            selected = q.sort == sort,
                            onClick = { q = q.copy(sort = sort) },
                            label = { Text(sort.label) },
                            modifier = Modifier.testTag("filter_sort_${sort.name}")
                        )
                    }
                }
                OutlinedButton(
                    onClick = { onSave(q); onApply(q) },
                    enabled = valid,
                    modifier = Modifier.fillMaxWidth().testTag("filter_save_apply")
                ) { Text("保存为常用筛选并应用") }
            }
        }
    }
}

private fun compact(cents: Long): String {
    val value = BigDecimal.valueOf(cents, 2)
    return if (cents >= 1000000L) value.movePointLeft(4).setScale(1, java.math.RoundingMode.DOWN).toString() + "万"
    else value.stripTrailingZeros().toPlainString()
}

@Composable
internal fun IncomeCalendar(
    month: YearMonth,
    rows: List<TransactionEntity>,
    allocation: Map<String, Long>,
    selected: LocalDate?,
    today: LocalDate,
    net: Boolean,
    toggle: () -> Unit,
    onQuickAddDay: (LocalDate) -> Unit = {},
    onDay: (LocalDate?) -> Unit
) {
    val byDay = remember(rows, allocation) {
        rows.groupBy { it.occurredAt.ledgerDate() }.mapValues { ledgerTotals(it.value, allocation) }
    }
    val offset = month.atDay(1).dayOfWeek.value - 1
    val maxDayExpense = remember(byDay, net) {
        byDay.values.maxOfOrNull { if (net) it.netExpense else it.expense }?.coerceAtLeast(1L) ?: 1L
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("收支日历", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp))
                TextButton(onClick = toggle) { Text(if (net) "消费净额 ▾" else "实际收支 ▾") }
            }
            Row(Modifier.fillMaxWidth()) {
                "一二三四五六日".forEach { day ->
                    Box(Modifier.weight(1f).padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                        Text(day.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            repeat((month.lengthOfMonth() + offset + 6) / 7) { week ->
                Row(Modifier.fillMaxWidth()) {
                    repeat(7) { column ->
                        val number = week * 7 + column - offset + 1
                        if (number !in 1..month.lengthOfMonth()) Spacer(Modifier.weight(1f))
                        else {
                            val date = month.atDay(number)
                            val day = byDay[date]
                            val active = date == selected
                            val spend = if (day != null) (if (net) day.netExpense else day.expense) else 0L
                            val heatAlpha = (spend.toFloat() / maxDayExpense.toFloat()).coerceIn(0f, 1f)
                            val cellColor = when {
                                active -> MaterialTheme.colorScheme.primaryContainer
                                date == today -> MaterialTheme.colorScheme.tertiaryContainer
                                spend > 0L -> colorForTransactionType(TransactionType.EXPENSE).copy(alpha = 0.06f + heatAlpha * 0.14f)
                                else -> MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.55f)
                            }
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(1.5.dp)
                                    .clickable { onDay(if (active) null else date) },
                                shape = RoundedCornerShape(10.dp),
                                color = cellColor
                            ) {
                                Column(
                                    Modifier.heightIn(min = 66.dp).padding(vertical = 4.dp, horizontal = 1.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        number.toString(),
                                        style = tabularNumberStyle(MaterialTheme.typography.labelMedium, bold = active || date == today)
                                    )
                                    if (day != null) {
                                        if (spend > 0) {
                                            Text(
                                                "−" + compact(spend),
                                                fontSize = 10.sp,
                                                lineHeight = 12.sp,
                                                color = colorForTransactionType(TransactionType.EXPENSE),
                                                maxLines = 1
                                            )
                                        }
                                        if (day.income > 0) {
                                            Text(
                                                "+" + compact(day.income),
                                                fontSize = 10.sp,
                                                lineHeight = 12.sp,
                                                color = colorForTransactionType(TransactionType.INCOME),
                                                maxLines = 1
                                            )
                                        }
                                        if (!net && day.refunds > 0) {
                                            Text(
                                                "退" + compact(day.refunds),
                                                fontSize = 10.sp,
                                                lineHeight = 12.sp,
                                                color = colorForTransactionType(TransactionType.REFUND),
                                                maxLines = 1
                                            )
                                        }
                                        if (day.pending > 0) {
                                            Text("待核", fontSize = 10.sp, lineHeight = 12.sp, color = warningColor(), maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (net) "已关联退款冲回原消费日" else "退款在到账日单列 · 点日查明细",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                selected?.let { chosen ->
                    TextButton(onClick = { onQuickAddDay(chosen) }) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Text("补记 ${chosen.monthValue}/${chosen.dayOfMonth}")
                    }
                }
            }
        }
    }
}
