package com.howmuch.app.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.CreditCardCycleCalculator
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.unknownAccount
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DashboardCardType
import com.howmuch.app.domain.model.NotificationMode
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.components.TransactionRowCard
import com.howmuch.app.ui.theme.HowMuchColors
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.tabularNumberStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: MainUiState,
    onOpenPendingFilter: () -> Unit,
    onOpenTransaction: (TransactionEntity) -> Unit,
    onSetNotificationMode: (NotificationMode) -> Unit,
    onSaveDashboardCards: (List<DashboardCardType>) -> Unit,
    onClearAutoTag: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenAccounts: () -> Unit,
    onMergeDuplicateGroup: (DuplicateSuspectGroup) -> Unit = {},
    onMergeAllHighConfidenceDuplicates: () -> Unit = {},
    onDismissDuplicateGroup: (String) -> Unit = {}
) {
    var showCustomizeDialog by remember { mutableStateOf(false) }
    var showDuplicateDialog by remember { mutableStateOf(false) }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val tagMap = remember(state.tags) { state.tags.associateBy { it.id } }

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
                Column {
                    Text(
                        text = state.cycleStats?.cycle?.label ?: "本月账本",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "自动记账 · 当前通知模式：${state.settings.notificationMode.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = { showCustomizeDialog = true }) {
                    Icon(Icons.Default.Tune, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("定制首页")
                }
            }
        }

        state.settings.activeAutoTagId?.let { autoId ->
            val tag = tagMap[autoId]
            if (tag != null) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("自动标签进行中：#${tag.name}", style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = onClearAutoTag) { Text("停止") }
                        }
                    }
                }
            }
        }

        if (state.duplicateSuspects.isNotEmpty()) {
            item(key = "duplicate_suspects_banner") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showDuplicateDialog = true },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("发现 ${state.duplicateSuspects.size} 组疑似重复账", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            val highCnt = state.duplicateSuspects.count { it.highConfidence }
                            Text(
                                text = if (highCnt > 0) "含 $highCnt 组高度疑似重复（同日无时分秒流水/相近时间同额）" else "包含跨日 T+1 或相近时间同额流水",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        AssistChip(onClick = { showDuplicateDialog = true }, label = { Text("一键核对") })
                    }
                }
            }
        }

        state.settings.enabledDashboardCards.forEach { cardType ->
            when (cardType) {
                DashboardCardType.MONTHLY_OVERVIEW -> {
                    item(key = cardType.name) {
                        val stats = state.cycleStats
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text("本期净支出", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            text = AmountFormatter.formatCentsPlain(stats?.netExpenseCents ?: 0L),
                                            style = tabularNumberStyle(MaterialTheme.typography.headlineMedium, bold = true),
                                            color = colorForTransactionType(TransactionType.EXPENSE)
                                        )
                                        if ((stats?.refundOffsetCents ?: 0L) > 0L) {
                                            Text(
                                                text = "已扣减退款 ${AmountFormatter.formatCentsPlain(stats!!.refundOffsetCents)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colorForTransactionType(TransactionType.REFUND)
                                            )
                                        }
                                    }
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text("本期总收入", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(
                                            text = AmountFormatter.formatCentsPlain(stats?.incomeCents ?: 0L),
                                            style = tabularNumberStyle(MaterialTheme.typography.headlineMedium, bold = true),
                                            color = colorForTransactionType(TransactionType.INCOME)
                                        )
                                        val net = stats?.netSavingsCents ?: 0L
                                        Text(
                                            text = "结余 ${if (net >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(kotlin.math.abs(net))}",
                                            style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.PENDING_ACTIONS -> {
                    if (state.pendingUncategorizedCount > 0 || state.pendingReviewCount > 0) {
                        item(key = cardType.name) {
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(onClick = onOpenPendingFilter),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("待处理账目提醒", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                        Text(
                                            text = "待分类 ${state.pendingUncategorizedCount} 笔 · 待核对 ${state.pendingReviewCount} 笔",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    AssistChip(onClick = onOpenPendingFilter, label = { Text("一键处理") })
                                }
                            }
                        }
                    }
                }

                DashboardCardType.NOTIFICATION_MODE_SWITCH -> {
                    item(key = cardType.name) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("通知降噪模式快切", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    NotificationMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = state.settings.notificationMode == mode,
                                            onClick = { onSetNotificationMode(mode) },
                                            label = { Text(mode.label) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.NET_WORTH -> {
                    item(key = cardType.name) {
                        val assets = state.accounts.sumOf { if (it.type == AccountType.CREDIT_CARD) (-it.creditUsedCents).coerceAtLeast(0L) else it.balanceCents }
                        val debt = state.accounts.filter { it.type == AccountType.CREDIT_CARD }.sumOf { it.creditUsedCents.coerceAtLeast(0L) }
                        val netWorth = assets - debt
                        Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAccounts)) {
                            Row(
                                modifier = Modifier.padding(14.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text("净资产", style = MaterialTheme.typography.labelMedium)
                                    Text(
                                        text = AmountFormatter.formatCentsPlain(netWorth),
                                        style = tabularNumberStyle(MaterialTheme.typography.titleLarge, bold = true)
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text("总资产 ${AmountFormatter.formatCentsPlain(assets)}", style = MaterialTheme.typography.bodySmall)
                                    Text("信用卡欠款 ${AmountFormatter.formatCentsPlain(debt)}", style = MaterialTheme.typography.bodySmall, color = colorForTransactionType(TransactionType.EXPENSE))
                                }
                            }
                        }
                    }
                }

                DashboardCardType.BUDGET_PROGRESS -> {
                    if (state.budgetProgresses.isNotEmpty()) {
                        item(key = cardType.name) {
                            Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenStats)) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("预算进度", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    state.budgetProgresses.take(3).forEach { bp ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(bp.budget.name, style = MaterialTheme.typography.bodySmall)
                                            Text(
                                                text = "${bp.percent}% (${AmountFormatter.formatCentsPlain(bp.spentCents)}/${AmountFormatter.formatCentsPlain(bp.budget.limitCents)})",
                                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                                color = if (bp.percent >= 100) HowMuchColors.ExpenseLight else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                        LinearProgressIndicator(
                                            progress = { (bp.percent / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.CREDIT_CARD_DUE -> {
                    val cards = state.accounts.filter { it.type == AccountType.CREDIT_CARD && it.billingDay != null && it.repaymentDay != null }
                    if (cards.isNotEmpty()) {
                        item(key = cardType.name) {
                            Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAccounts)) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("信用卡还款提醒", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    cards.forEach { card ->
                                        val info = CreditCardCycleCalculator.calculate(card.billingDay!!, card.repaymentDay!!)
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${card.name} · 距还款日 ${info.daysUntilRepayment} 天", style = MaterialTheme.typography.bodySmall)
                                            Text(
                                                text = (if (card.creditUsedCents < 0) "溢缴款 " else "账面欠款 ") + AmountFormatter.formatCentsPlain(card.creditUsedCents),
                                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.TOP_CATEGORIES -> {
                    val top = state.cycleStats?.expenseByCategory?.take(4).orEmpty()
                    if (top.isNotEmpty()) {
                        item(key = cardType.name) {
                            Card(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenStats)) {
                                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("支出分类排行", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    top.forEach { item ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${item.category.name} (${item.count}笔)", style = MaterialTheme.typography.bodySmall)
                                            Text(AmountFormatter.formatCentsPlain(item.netCents), style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.RECENT_LEDGER -> {
                    item(key = "recent_header") {
                        Text("近期会计流水", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    val recent = state.transactions.take(8)
                    if (recent.isEmpty()) {
                        item(key = "recent_empty") {
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "暂无流水。开启通知监听/无障碍后将自动记账，或点击右下角「+」手动记一笔。",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp)
                                )
                            }
                        }
                    } else {
                        items(recent, key = { it.id }) { tx ->
                            val accName = if (tx.unknownAccount) "账户待定" else accountMap[tx.accountId]?.name ?: "账户"
                            val targetName = tx.targetAccountId?.let { accountMap[it]?.name }
                            val catName = tx.categoryId?.let { categoryMap[it]?.name }
                            val tags = state.txTagMap[tx.id].orEmpty().mapNotNull { tagMap[it]?.name }
                            TransactionRowCard(
                                tx = tx,
                                accountName = accName,
                                targetAccountName = targetName,
                                categoryName = catName,
                                tagNames = tags,
                                onClick = { onOpenTransaction(tx) }
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(80.dp)) }
    }

    if (showCustomizeDialog) {
        CustomizeDashboardDialog(
            currentCards = state.settings.enabledDashboardCards,
            onDismiss = { showCustomizeDialog = false },
            onSave = {
                onSaveDashboardCards(it)
                showCustomizeDialog = false
            }
        )
    }

    if (showDuplicateDialog && state.duplicateSuspects.isNotEmpty()) {
        DuplicateReviewDialog(
            suspects = state.duplicateSuspects,
            accountMap = accountMap,
            onDismiss = { showDuplicateDialog = false },
            onMergeGroup = { group -> onMergeDuplicateGroup(group) },
            onMergeAllHighConfidence = { onMergeAllHighConfidenceDuplicates() },
            onDismissPair = { pairKey -> onDismissDuplicateGroup(pairKey) }
        )
    }
}

@Composable
private fun CustomizeDashboardDialog(
    currentCards: List<DashboardCardType>,
    onDismiss: () -> Unit,
    onSave: (List<DashboardCardType>) -> Unit
) {
    var orderedCards by remember {
        mutableStateOf(
            currentCards + DashboardCardType.entries.filter { it !in currentCards }
        )
    }
    var enabledSet by remember { mutableStateOf(currentCards.toSet()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义首页展示模块") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                orderedCards.forEachIndexed { idx, card ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Checkbox(
                                checked = card in enabledSet,
                                onCheckedChange = { checked ->
                                    enabledSet = if (checked) enabledSet + card else enabledSet - card
                                }
                            )
                            Text(card.title, style = MaterialTheme.typography.bodyMedium)
                        }
                        Row {
                            IconButton(
                                enabled = idx > 0,
                                onClick = {
                                    val mutable = orderedCards.toMutableList()
                                    val tmp = mutable[idx - 1]
                                    mutable[idx - 1] = mutable[idx]
                                    mutable[idx] = tmp
                                    orderedCards = mutable
                                }
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "上移")
                            }
                            IconButton(
                                enabled = idx < orderedCards.lastIndex,
                                onClick = {
                                    val mutable = orderedCards.toMutableList()
                                    val tmp = mutable[idx + 1]
                                    mutable[idx + 1] = mutable[idx]
                                    mutable[idx] = tmp
                                    orderedCards = mutable
                                }
                            ) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "下移")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val chosen = orderedCards.filter { it in enabledSet }
                    .ifEmpty { listOf(DashboardCardType.MONTHLY_OVERVIEW) }
                onSave(chosen)
            }) { Text("保存布局") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
