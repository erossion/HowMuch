package com.howmuch.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.domain.engine.BudgetCycleCalculator
import com.howmuch.app.domain.engine.CategoryBreakdownItem
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.theme.HowMuchColors
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.tabularNumberStyle
import kotlin.math.roundToLong

@Composable
fun StatsScreen(
    state: MainUiState,
    onChangeCycleOffset: (Int) -> Unit,
    onViewCategory: (String,TransactionType) -> Unit,
    onSetCycleStartDay: (Int) -> Unit,
    onUpsertBudget: (BudgetEntity) -> Unit,
    onDeleteBudget: (BudgetEntity) -> Unit
) {
    var selectedTab by remember { mutableStateOf(TransactionType.EXPENSE) }
    var showAddBudgetDialog by remember { mutableStateOf(false) }
    var showCycleStartDialog by remember { mutableStateOf(false) }

    val stats = state.cycleStats
    var cash by remember { mutableStateOf(false) }
    val allocated = remember(state.transactions) { com.howmuch.app.domain.engine.refundAllocations(state.transactions) }
    val breakdown: List<CategoryBreakdownItem> = remember(stats, selectedTab,cash) {
        if (selectedTab == TransactionType.INCOME) stats?.incomeByCategory.orEmpty()
        else stats?.expenseByCategory.orEmpty().map { if (cash) it.copy(netCents = it.grossCents) else it }
    }
    val totalForTab = remember(breakdown) { breakdown.sumOf { it.netCents } }

    // Build 6-cycle Expense vs Income trend directly from transactions
    val trendData = remember(state.transactions, state.settings.budgetCycleStartDay, state.cycleOffset,cash) {
        (-5..0).map { delta ->
            val range = BudgetCycleCalculator.cycleForOffset(
                state.settings.budgetCycleStartDay,
                state.cycleOffset + delta
            )
            val inRange = state.transactions.filter {
                it.status == TransactionStatus.BOOKED && it.occurredAt in range.startMs..range.endMs
            }
            val grossExp = inRange.filter { it.type == TransactionType.EXPENSE }.sumOf { it.baseAmountCents }
            val refSum = inRange.filter { it.type == TransactionType.EXPENSE }.sumOf { allocated[it.id] ?: 0L }
            val exp = if (cash) grossExp else grossExp - refSum
            val inc = inRange.filter { it.type == TransactionType.INCOME || (cash && it.type == TransactionType.REFUND) }.sumOf { it.baseAmountCents }
            Triple(range.label.takeLast(5), exp, inc)
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { onChangeCycleOffset(state.cycleOffset - 1) }) {
                    Icon(Icons.Default.ChevronLeft, contentDescription = "上一周期")
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = stats?.cycle?.label ?: "",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    TextButton(onClick = { showCycleStartDialog = true }) {
                        Text("结算起始日：每月 ${state.settings.budgetCycleStartDay} 日", style = MaterialTheme.typography.labelSmall)
                    }
                }
                IconButton(onClick = { onChangeCycleOffset(state.cycleOffset + 1) }) {
                    Icon(Icons.Default.ChevronRight, contentDescription = "下一周期")
                }
            }
        }

        item {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf("消费分析","实际资金流").forEachIndexed { i, title ->
                    SegmentedButton(selected = (i == 1) == cash,onClick = { cash = i == 1 },
                        shape = SegmentedButtonDefaults.itemShape(i,2)) { Text(title) }
                }
            }
            val refunds = if (cash) stats?.cashRefundCents else stats?.refundOffsetCents
            Text((if (cash) "实际退款到账 " else "冲回本期原消费 ") + AmountFormatter.formatCentsPlain(refunds ?: 0L))
            if ((stats?.unallocatedRefundCents ?: 0L) > 0)
                Text("本期到账待分配 " + AmountFormatter.formatCentsPlain(stats!!.unallocatedRefundCents), style=MaterialTheme.typography.bodySmall)
            if (cash) Text("内部划转不计收支。趋势图流入含退款，收入分类单列正常收入。", style=MaterialTheme.typography.bodySmall)
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(if (cash) "实际支出" else "净支出", style = MaterialTheme.typography.labelSmall)
                        Text(
                            AmountFormatter.formatCentsPlain((if (cash) stats?.grossExpenseCents else stats?.netExpenseCents) ?: 0L),
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true),
                            color = colorForTransactionType(TransactionType.EXPENSE)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("总收入", style = MaterialTheme.typography.labelSmall)
                        Text(
                            AmountFormatter.formatCentsPlain(stats?.incomeCents ?: 0L),
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true),
                            color = colorForTransactionType(TransactionType.INCOME)
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("结余", style = MaterialTheme.typography.labelSmall)
                        val sav = if (cash && stats != null) stats.incomeCents + stats.cashRefundCents - stats.grossExpenseCents else stats?.netSavingsCents ?: 0L
                        Text(
                            "${if (sav >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(kotlin.math.abs(sav))}",
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true)
                        )
                    }
                }
            }
        }

        if ((stats?.investmentGainCents ?: 0L) > 0L || (stats?.investmentLossCents ?: 0L) > 0L) {
            item {
                val gain = stats?.investmentGainCents ?: 0L
                val loss = stats?.investmentLossCents ?: 0L
                val netInvest = gain - loss
                val dailyExp = stats?.dailyNetExpenseCents ?: 0L
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("投资/理财盈亏（预算隔离）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("投资盈利 +${AmountFormatter.formatCentsPlain(gain)}", style = MaterialTheme.typography.bodySmall, color = colorForTransactionType(TransactionType.INCOME))
                            Text("投资亏损 -${AmountFormatter.formatCentsPlain(loss)}", style = MaterialTheme.typography.bodySmall, color = colorForTransactionType(TransactionType.EXPENSE))
                            Text(
                                "净盈亏 ${if (netInvest >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(kotlin.math.abs(netInvest))}",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                            )
                        }
                        Text(
                            "投资亏损不计入日常消费总预算（日常消费净支出：${AmountFormatter.formatCentsPlain(dailyExp)}）。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf(TransactionType.EXPENSE to "支出分布", TransactionType.INCOME to "收入分布")
                    .forEachIndexed { idx, (type, label) ->
                        SegmentedButton(
                            selected = selectedTab == type,
                            onClick = { selectedTab = type },
                            shape = SegmentedButtonDefaults.itemShape(index = idx, count = 2)
                        ) {
                            Text(label)
                        }
                    }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("${selectedTab.label}分类占比", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    if (breakdown.isEmpty() || totalForTab <= 0L) {
                        Text("本周期暂无${selectedTab.label}数据", style = MaterialTheme.typography.bodySmall)
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(170.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            DonutChart(breakdown = breakdown, totalCents = totalForTab)
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(selectedTab.label, style = MaterialTheme.typography.labelSmall)
                                Text(
                                    AmountFormatter.formatCentsPlain(totalForTab),
                                    style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true)
                                )
                            }
                        }
                        breakdown.forEach { item ->
                            val pct = ((item.netCents * 100.0) / totalForTab.toDouble()).toInt()
                            val barColor = parseHexColor(item.category.colorHex)
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable { onViewCategory(item.category.id,selectedTab) },
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${item.category.name} · $pct% (${item.count}笔)", style = MaterialTheme.typography.bodySmall)
                                Text(
                                    AmountFormatter.formatCentsPlain(item.netCents),
                                    style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                                )
                            }
                            LinearProgressIndicator(
                                progress = { (item.netCents.toFloat() / totalForTab.toFloat()).coerceIn(0f, 1f) },
                                color = barColor,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("近6期收支趋势（红=支出 / 绿=收入）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    ExpenseIncomeBarChart(
                        data = trendData,
                        expenseColor = colorForTransactionType(TransactionType.EXPENSE),
                        incomeColor = colorForTransactionType(TransactionType.INCOME)
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("预算与超支提醒", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { showAddBudgetDialog = true }) {
                    Icon(Icons.Default.Add, null)
                    Spacer(Modifier.width(4.dp))
                    Text("新建预算")
                }
            }
        }

        if (state.budgetProgresses.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "尚未设置预算，可点击右上角添加月度总预算或分类预算。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(state.budgetProgresses, key = { it.budget.id }) { bp ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(bp.budget.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            IconButton(onClick = { onDeleteBudget(bp.budget) }) {
                                Icon(Icons.Default.Delete, contentDescription = "删除预算")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                "已用 ${AmountFormatter.formatCentsPlain(bp.spentCents)} / 限额 ${AmountFormatter.formatCentsPlain(bp.budget.limitCents)}",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall)
                            )
                            Text(
                                "${bp.percent}%",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true),
                                color = when {
                                    bp.percent >= bp.budget.alertPercent2 -> HowMuchColors.ExpenseLight
                                    bp.percent >= bp.budget.alertPercent1 -> HowMuchColors.WarningAmber
                                    else -> HowMuchColors.IncomeLight
                                }
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (bp.percent / 100f).coerceIn(0f, 1f) },
                            color = if (bp.percent >= 100) HowMuchColors.ExpenseLight else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(80.dp)) }
    }

    if (showAddBudgetDialog) {
        AddBudgetDialog(
            expenseCategories = state.categories.filter { it.type == TransactionType.EXPENSE && !it.isUncategorized },
            onDismiss = { showAddBudgetDialog = false },
            onSave = { budget ->
                onUpsertBudget(budget)
                showAddBudgetDialog = false
            }
        )
    }

    if (showCycleStartDialog) {
        var dayText by remember { mutableStateOf(state.settings.budgetCycleStartDay.toString()) }
        AlertDialog(
            onDismissRequest = { showCycleStartDialog = false },
            title = { Text("设置预算与统计周期起始日") },
            text = {
                OutlinedTextField(
                    value = dayText,
                    onValueChange = { dayText = it.filter(Char::isDigit).take(2) },
                    label = { Text("每月起始日 (1 - 31)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val d = dayText.toIntOrNull()?.coerceIn(1, 31) ?: 1
                    onSetCycleStartDay(d)
                    showCycleStartDialog = false
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showCycleStartDialog = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun DonutChart(breakdown: List<CategoryBreakdownItem>, totalCents: Long) {
    Canvas(modifier = Modifier.size(150.dp)) {
        val stroke = Stroke(width = 28.dp.toPx(), cap = StrokeCap.Butt)
        var startAngle = -90f
        breakdown.forEach { item ->
            val sweep = (item.netCents.toFloat() / totalCents.toFloat()) * 360f
            drawArc(
                color = parseHexColor(item.category.colorHex),
                startAngle = startAngle,
                sweepAngle = sweep.coerceAtLeast(1f),
                useCenter = false,
                style = stroke
            )
            startAngle += sweep
        }
    }
}

@Composable
private fun ExpenseIncomeBarChart(
    data: List<Triple<String, Long, Long>>,
    expenseColor: Color,
    incomeColor: Color
) {
    val maxVal = (data.maxOfOrNull { maxOf(it.second, it.third) } ?: 1L).coerceAtLeast(1L)
    Column {
        Canvas(modifier = Modifier.fillMaxWidth().height(120.dp)) {
            val groupW = size.width / data.size.coerceAtLeast(1)
            val barW = groupW * 0.28f
            data.forEachIndexed { idx, (_, exp, inc) ->
                val centerX = idx * groupW + groupW / 2f
                val expH = (exp.toFloat() / maxVal.toFloat()) * size.height
                val incH = (inc.toFloat() / maxVal.toFloat()) * size.height
                drawRect(
                    color = expenseColor,
                    topLeft = Offset(centerX - barW - 2f, size.height - expH),
                    size = Size(barW, expH)
                )
                drawRect(
                    color = incomeColor,
                    topLeft = Offset(centerX + 2f, size.height - incH),
                    size = Size(barW, incH)
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            data.forEach { (label, _, _) ->
                Text(label, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddBudgetDialog(
    expenseCategories: List<CategoryEntity>,
    onDismiss: () -> Unit,
    onSave: (BudgetEntity) -> Unit
) {
    var selectedCatId by remember { mutableStateOf<String?>(null) }
    var limitText by remember { mutableStateOf("3000") }
    var alert1Text by remember { mutableStateOf("80") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("新建支出预算") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("选择范围", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = selectedCatId == null,
                        onClick = { selectedCatId = null },
                        label = { Text("月度总支出预算") }
                    )
                    expenseCategories.forEach { cat ->
                        FilterChip(
                            selected = selectedCatId == cat.id,
                            onClick = { selectedCatId = cat.id },
                            label = { Text(cat.name) }
                        )
                    }
                }
                OutlinedTextField(
                    value = limitText,
                    onValueChange = { limitText = it },
                    label = { Text("预算限额 (元)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                OutlinedTextField(
                    value = alert1Text,
                    onValueChange = { alert1Text = it.filter(Char::isDigit).take(3) },
                    label = { Text("预警阈值 (%)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            val yuan = limitText.toDoubleOrNull()
            TextButton(
                enabled = yuan != null && yuan > 0.0,
                onClick = {
                    val catName = expenseCategories.firstOrNull { it.id == selectedCatId }?.name
                    val name = if (catName == null) "月度总预算" else "${catName}预算"
                    onSave(
                        BudgetEntity(
                            name = name,
                            categoryId = selectedCatId,
                            limitCents = ((yuan ?: 0.0) * 100.0).roundToLong(),
                            alertPercent1 = (alert1Text.toIntOrNull() ?: 80).coerceIn(10, 100),
                            alertPercent2 = 100
                        )
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private fun parseHexColor(hex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color(0xFF4CAF50))
