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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.howmuch.app.domain.engine.CategoryBreakdownItem
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.theme.CategoryIconWell
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.parseCategoryColor
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.theme.warningColor
import kotlin.math.abs
import kotlin.math.roundToLong

@Composable
fun StatsScreen(
    vm:com.howmuch.app.ui.MainViewModel,
    state: MainUiState,
    onChangeCycleOffset: (Int) -> Unit,
    onViewCategory: (String, TransactionType, Boolean) -> Unit,
    onSetCycleStartDay: (Int) -> Unit,
    onUpsertBudget: (BudgetEntity) -> Unit,
    onDeleteBudget: (BudgetEntity) -> Unit
) {
    var selectedTab by remember { mutableStateOf(TransactionType.EXPENSE) }
    var showAddBudgetDialog by remember { mutableStateOf(false) }
    var showCycleStartDialog by remember { mutableStateOf(false) }
    var showBasisInfo by remember { mutableStateOf(false) }
    var cash by remember { mutableStateOf(false) }

    val stats = if (cash) state.cashStats else state.cycleStats
    val hide = state.hideAmounts
    val breakdown: List<CategoryBreakdownItem> = remember(stats, selectedTab, cash) {
        if (selectedTab == TransactionType.INCOME) stats?.incomeByCategory.orEmpty()
        else stats?.expenseByCategory.orEmpty().map { if (cash) it.copy(netCents = it.grossCents) else it }
    }
    val totalForTab = remember(breakdown) { breakdown.sumOf { it.netCents } }
    val trendData = state.trends.map { if (cash) it.second else it.first }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { onChangeCycleOffset(state.cycleOffset - 1) }) {
                    Icon(Icons.Rounded.ChevronLeft, contentDescription = "上一周期")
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
                    Icon(Icons.Rounded.ChevronRight, contentDescription = "下一周期")
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                    listOf("消费分析", "实际资金流").forEachIndexed { i, title ->
                        SegmentedButton(
                            selected = (i == 1) == cash,
                            onClick = { cash = i == 1 },
                            shape = SegmentedButtonDefaults.itemShape(i, 2)
                        ) { Text(title) }
                    }
                }
                IconButton(onClick = { showBasisInfo = !showBasisInfo }) {
                    Icon(
                        Icons.Rounded.Info,
                        contentDescription = "统计口径说明",
                        tint = if (showBasisInfo) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (showBasisInfo) {
                Spacer(Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val refunds = if (cash) stats?.cashRefundCents else stats?.refundOffsetCents
                        Text(
                            text = if (cash) "实际资金流按实际扣款/到账日汇总，内部划转不计收支；趋势图流入含退款，收入分类单列正常收入。"
                            else "消费分析按消费发生日汇总，已关联退款自动冲回原支出类别并扣减预算净额。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            text = (if (cash) "本期实际退款到账 " else "冲回本期原消费 ") +
                                maskMoney(AmountFormatter.formatCentsPlain(refunds ?: 0L), hide),
                            style = tabularNumberStyle(MaterialTheme.typography.labelSmall, bold = true),
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        if ((stats?.unallocatedRefundCents ?: 0L) > 0) {
                            Text(
                                text = "本期到账待分配退款 ${maskMoney(AmountFormatter.formatCentsPlain(stats!!.unallocatedRefundCents), hide)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }
        }

        item {
            var expanded by remember { mutableStateOf(false) }
            TextButton(onClick={expanded=!expanded}) { Text(if(expanded) "收起收支速览" else "收支同比、环比与常用商户") }
            if(expanded) androidx.compose.runtime.key(state.revision,state.cycleOffset,cash,state.settings.budgetCycleStartDay,hide) {
                val result = androidx.compose.runtime.produceState<String?>(null,hide) {
                    value=vm.overview(state,cash,hide)
                }
                Text(result.value?:"汇总中…",style=MaterialTheme.typography.bodyMedium)
            }
        }
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(if (cash) "实际支出" else "净支出", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            maskMoney(AmountFormatter.formatCentsPlain((if (cash) stats?.grossExpenseCents else stats?.netExpenseCents) ?: 0L), hide),
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true),
                            color = colorForTransactionType(TransactionType.EXPENSE)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("总收入", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(
                            maskMoney(AmountFormatter.formatCentsPlain(stats?.incomeCents ?: 0L), hide),
                            style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true),
                            color = colorForTransactionType(TransactionType.INCOME)
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text("结余", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val sav = if (cash && stats != null) stats.incomeCents + stats.cashRefundCents - stats.grossExpenseCents
                        else stats?.netSavingsCents ?: 0L
                        Text(
                            maskMoney("${if (sav >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(abs(sav))}", hide),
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
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("投资与理财盈亏（预算隔离）", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("盈利 +${maskMoney(AmountFormatter.formatCentsPlain(gain), hide)}", style = MaterialTheme.typography.bodySmall, color = colorForTransactionType(TransactionType.INCOME))
                            Text("亏损 -${maskMoney(AmountFormatter.formatCentsPlain(loss), hide)}", style = MaterialTheme.typography.bodySmall, color = colorForTransactionType(TransactionType.EXPENSE))
                            Text(
                                "净 ${maskMoney("${if (netInvest >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(abs(netInvest))}", hide)}",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                            )
                        }
                        Text(
                            "投资亏损不计入日常消费总预算（日常净支出：${maskMoney(AmountFormatter.formatCentsPlain(dailyExp), hide)}）。",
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
                        ) { Text(label) }
                    }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("${selectedTab.label}分类占比", style = MaterialTheme.typography.titleSmall)
                    if (breakdown.isEmpty() || totalForTab <= 0L) {
                        Text("本周期暂无${selectedTab.label}数据", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        Box(
                            modifier = Modifier.fillMaxWidth().height(166.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            DonutChart(breakdown = breakdown, totalCents = totalForTab)
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(selectedTab.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    maskMoney(AmountFormatter.formatCentsPlain(totalForTab), hide),
                                    style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true)
                                )
                            }
                        }
                        breakdown.forEach { item ->
                            val pct = ((item.netCents * 100.0) / totalForTab.toDouble()).toInt()
                            val barColor = parseCategoryColor(item.category.colorHex, colorForTransactionType(selectedTab))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onViewCategory(item.category.id, selectedTab, cash) }
                                    .padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CategoryIconWell(category = item.category, type = selectedTab, size = 34.dp)
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("${item.category.name} · $pct% (${item.count} 笔)", style = MaterialTheme.typography.bodySmall)
                                        Text(
                                            maskMoney(AmountFormatter.formatCentsPlain(item.netCents), hide),
                                            style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                                        )
                                    }
                                    LinearProgressIndicator(
                                        progress = { (item.netCents.toFloat() / totalForTab.toFloat()).coerceIn(0f, 1f) },
                                        color = barColor,
                                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp))
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("近 6 期收支趋势", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "支出 / 收入",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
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
                Text("预算与超支提醒", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = { showAddBudgetDialog = true }) {
                    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新建预算")
                }
            }
        }

        if (state.budgetProgresses.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        "尚未设置预算，可点击右上角添加月度总预算或分类预算。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(state.budgetProgresses, key = { it.budget.id }) { bp ->
                val statusColor = when {
                    bp.percent >= bp.budget.alertPercent2 -> colorForTransactionType(TransactionType.EXPENSE)
                    bp.percent >= bp.budget.alertPercent1 -> warningColor()
                    else -> colorForTransactionType(TransactionType.INCOME)
                }
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(bp.budget.name, style = MaterialTheme.typography.titleSmall)
                            IconButton(onClick = { onDeleteBudget(bp.budget) }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "删除预算")
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(
                                "已用 ${maskMoney(AmountFormatter.formatCentsPlain(bp.spentCents), hide)} / 限额 ${maskMoney(AmountFormatter.formatCentsPlain(bp.budget.limitCents), hide)}",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "${bp.percent}%",
                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true),
                                color = statusColor
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (bp.percent / 100f).coerceIn(0f, 1f) },
                            color = statusColor,
                            modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(999.dp))
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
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
            dismissButton = { TextButton(onClick = { showCycleStartDialog = false }) { Text("取消") } }
        )
    }
}

@Composable
private fun DonutChart(breakdown: List<CategoryBreakdownItem>, totalCents: Long) {
    Canvas(modifier = Modifier.size(146.dp)) {
        val stroke = Stroke(width = 24.dp.toPx(), cap = StrokeCap.Butt)
        var startAngle = -90f
        breakdown.forEach { item ->
            val sweep = (item.netCents.toFloat() / totalCents.toFloat()) * 360f
            drawArc(
                color = parseCategoryColor(item.category.colorHex, Color(0xFF0F6A5A)),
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
            val barW = groupW * 0.26f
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
        Spacer(Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround) {
            data.forEach { (label, _, _) ->
                Text(label, style = tabularNumberStyle(MaterialTheme.typography.labelSmall), color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
