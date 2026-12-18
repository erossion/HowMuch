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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.domain.engine.CreditCardCycleCalculator
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.tabularNumberStyle
import kotlin.math.roundToLong

@Composable
fun AccountsScreen(
    state: MainUiState,
    onUpsertAccount: (AccountEntity) -> Unit,
    onViewLedger: (String) -> Unit,
    onRepayCreditCard: (fromId: String, creditId: String, amountCents: Long, note: String) -> Unit,
    onResolveCalibrationLog: (BalanceCalibrationLogEntity) -> Unit,
    onCalibrateInvestmentEquity: (accountId: String, newEquityCents: Long, note: String) -> Unit = { _, _, _ -> }
) {
    var editingAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var createAccountType by remember { mutableStateOf<AccountType?>(null) }
    var repayTargetCard by remember { mutableStateOf<AccountEntity?>(null) }
    var calibrateTarget by remember { mutableStateOf<AccountEntity?>(null) }

    val allAssets = state.accounts.filter { it.type != AccountType.CREDIT_CARD }
    val regularAssetAccounts = allAssets.filter { it.type != AccountType.INVESTMENT }
    val investmentAccounts = allAssets.filter { it.type == AccountType.INVESTMENT }
    val creditCards = state.accounts.filter { it.type == AccountType.CREDIT_CARD }
    val totalAssets = allAssets.sumOf { it.balanceCents } + creditCards.sumOf { (-it.creditUsedCents).coerceAtLeast(0L) }
    val totalDebt = creditCards.sumOf { it.creditUsedCents.coerceAtLeast(0L) }
    val netWorth = totalAssets - totalDebt

    val unresolvedLogs = state.calibrationLogs.filter { !it.resolved }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Spacer(Modifier.height(4.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column {
                            Text("净资产", style = MaterialTheme.typography.labelMedium)
                            Text(
                                AmountFormatter.formatCentsPlain(netWorth),
                                style = tabularNumberStyle(MaterialTheme.typography.headlineMedium, bold = true)
                            )
                        }
                        OutlinedButton(onClick = { createAccountType = AccountType.DEBIT_CARD }) {
                            Icon(Icons.Default.Add, null)
                            Spacer(Modifier.width(4.dp))
                            Text("添加账户")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("总资产 ${AmountFormatter.formatCentsPlain(totalAssets)}", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "总待还 ${AmountFormatter.formatCentsPlain(totalDebt)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colorForTransactionType(TransactionType.EXPENSE)
                        )
                    }
                }
            }
        }

        if (unresolvedLogs.isNotEmpty()) {
            item {
                Text("自动余额校准提示 (${unresolvedLogs.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            items(unresolvedLogs, key = { it.id }) { log ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(log.note + "\n未解释差额 " + java.math.BigDecimal.valueOf(log.unexplainedCents ?: log.deltaCents, 2).toPlainString() + " 元", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onResolveCalibrationLog(log) }) { Text("已知晓") }
                    }
                }
            }
        }

        item {
            Text("储蓄卡与电子钱包", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        items(regularAssetAccounts, key = { it.id }) { acc ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { editingAccount = acc }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = acc.name + (acc.cardLast4?.let { " ($it)" } ?: ""),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "${acc.type.label} · ${acc.institution.ifBlank { "点击校准余额或绑定卡尾号" }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = { onViewLedger(acc.id) }) { Text("查看流水") }
                    Text(
                        text = AmountFormatter.formatCentsPlain(acc.balanceCents),
                        style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true)
                    )
                    }
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("投资与理财（期货 / 基金 / 理财）", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                TextButton(onClick = { createAccountType = AccountType.INVESTMENT }) {
                    Text("+ 添加期货/理财")
                }
            }
        }
        if (investmentAccounts.isEmpty()) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { createAccountType = AccountType.INVESTMENT }
                ) {
                    Text(
                        text = "尚未添加投资账户。点击添加「期货保证金 / 朝朝宝 / 基金」账户：银期或理财划转会自动记为内部转账，并支持一键权益市值校准算盈亏（与日常消费预算隔离）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(investmentAccounts, key = { it.id }) { acc ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingAccount = acc }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = acc.name + (acc.cardLast4?.let { " ($it)" } ?: ""),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "${acc.type.label} · ${acc.institution.ifBlank { "银期/理财独立权益账户" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = AmountFormatter.formatCentsPlain(acc.balanceCents),
                                style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true)
                            )
                            OutlinedButton(onClick = { calibrateTarget = acc }) {
                                Text("校准权益")
                            }
                        }
                    }
                }
            }
        }

        item {
            Text("信用卡与信用账户", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        items(creditCards, key = { it.id }) { card ->
            val info = if (card.billingDay != null && card.repaymentDay != null) {
                CreditCardCycleCalculator.calculate(card.billingDay, card.repaymentDay)
            } else null
            val billedAmount = if (info != null) {
                state.transactions.filter {
                    it.accountId == card.id &&
                        it.status == TransactionStatus.BOOKED &&
                        it.type == TransactionType.EXPENSE &&
                        (it.fundsAt ?: it.occurredAt) in info.billedStartMs..info.billedEndMs
                }.sumOf { it.baseAmountCents }
            } else 0L
            val unbilledAmount = if (info != null) {
                state.transactions.filter {
                    it.accountId == card.id &&
                        it.status == TransactionStatus.BOOKED &&
                        it.type == TransactionType.EXPENSE &&
                        (it.fundsAt ?: it.occurredAt) >= info.unbilledStartMs
                }.sumOf { it.baseAmountCents }
            } else 0L
            val available = (card.creditLimitCents - card.creditUsedCents).coerceAtLeast(0L)
            val usageRatio = if (card.creditLimitCents > 0L) {
                (card.creditUsedCents.toFloat() / card.creditLimitCents.toFloat()).coerceIn(0f, 1f)
            } else 0f

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { editingAccount = card }
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CreditCard, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    card.name + (card.cardLast4?.let { " ($it)" } ?: ""),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                if (info != null) {
                                    Text(
                                        "账单日每月${card.billingDay}日 · 还款日${card.repaymentDay}日 (剩${info.daysUntilRepayment}天)",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        OutlinedButton(onClick = { repayTargetCard = card }) {
                            Text("还款")
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            (if (card.creditUsedCents < 0) "溢缴款 " else "账面欠款 ") + AmountFormatter.formatCentsPlain(card.creditUsedCents),
                            style = tabularNumberStyle(MaterialTheme.typography.bodyMedium, bold = true),
                            color = colorForTransactionType(TransactionType.EXPENSE)
                        )
                        Text(
                            "可用额度 ${AmountFormatter.formatCentsPlain(available)}",
                            style = tabularNumberStyle(MaterialTheme.typography.bodySmall)
                        )
                    }
                    TextButton(onClick = { onViewLedger(card.id) }) { Text("查看流水") }
                    LinearProgressIndicator(progress = { usageRatio }, modifier = Modifier.fillMaxWidth())
                    if (info != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("已出账期消费 ${AmountFormatter.formatCentsPlain(billedAmount)}", style = MaterialTheme.typography.labelSmall)
                            Text("未出账期消费 ${AmountFormatter.formatCentsPlain(unbilledAmount)}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(80.dp)) }
    }

    editingAccount?.let { acc ->
        EditAccountDialog(
            initial = acc,
            defaultType = acc.type,
            onDismiss = { editingAccount = null },
            onSave = {
                onUpsertAccount(it)
                editingAccount = null
            }
        )
    }

    createAccountType?.let { defaultType ->
        EditAccountDialog(
            initial = null,
            defaultType = defaultType,
            onDismiss = { createAccountType = null },
            onSave = {
                onUpsertAccount(it)
                createAccountType = null
            }
        )
    }

    repayTargetCard?.let { card ->
        RepayCreditCardDialog(
            card = card,
            sourceAccounts = regularAssetAccounts,
            onDismiss = { repayTargetCard = null },
            onConfirm = { fromId, amountCents, note ->
                onRepayCreditCard(fromId, card.id, amountCents, note)
                repayTargetCard = null
            }
        )
    }

    calibrateTarget?.let { acc ->
        CalibrateEquityDialog(
            account = acc,
            onDismiss = { calibrateTarget = null },
            onConfirm = { newEquityCents, note ->
                onCalibrateInvestmentEquity(acc.id, newEquityCents, note)
                calibrateTarget = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditAccountDialog(
    initial: AccountEntity?,
    defaultType: AccountType = AccountType.DEBIT_CARD,
    onDismiss: () -> Unit,
    onSave: (AccountEntity) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var type by remember { mutableStateOf(initial?.type ?: defaultType) }
    var institution by remember { mutableStateOf(initial?.institution.orEmpty()) }
    var last4 by remember { mutableStateOf(initial?.cardLast4.orEmpty()) }
    var balanceText by remember {
        mutableStateOf(
            if (initial == null) "0.00"
            else if (initial.type == AccountType.CREDIT_CARD) String.format(java.util.Locale.US, "%.2f", initial.creditUsedCents / 100.0)
            else String.format(java.util.Locale.US, "%.2f", initial.balanceCents / 100.0)
        )
    }
    var limitText by remember {
        mutableStateOf(String.format(java.util.Locale.US, "%.2f", (initial?.creditLimitCents ?: 20000_00L) / 100.0))
    }
    var billDay by remember { mutableStateOf((initial?.billingDay ?: 10).toString()) }
    var repayDay by remember { mutableStateOf((initial?.repaymentDay ?: 28).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新增账户" else "编辑账户与校准") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("账户名称") }, singleLine = true)
                if (initial == null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AccountType.entries.forEach { t ->
                            FilterChip(selected = type == t, onClick = { type = t }, label = { Text(t.label) })
                        }
                    }
                }
                OutlinedTextField(value = institution, onValueChange = { institution = it }, label = { Text("所属银行/平台") }, singleLine = true)
                OutlinedTextField(
                    value = last4,
                    onValueChange = { last4 = it.filter(Char::isDigit).take(4) },
                    label = { Text("卡号尾号4位（用于自动匹配通知）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true
                )
                OutlinedTextField(
                    value = balanceText,
                    onValueChange = { balanceText = it },
                    label = { Text(if (type == AccountType.CREDIT_CARD) "账面欠款，溢缴款填负数 (元)" else if (type == AccountType.INVESTMENT) "当前账户总权益 (元)" else "当前余额 (元)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                if (type == AccountType.CREDIT_CARD) {
                    OutlinedTextField(
                        value = limitText,
                        onValueChange = { limitText = it },
                        label = { Text("信用总额度 (元)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = billDay,
                            onValueChange = { billDay = it.filter(Char::isDigit).take(2) },
                            label = { Text("账单日") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = repayDay,
                            onValueChange = { repayDay = it.filter(Char::isDigit).take(2) },
                            label = { Text("还款日") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = {
                    val amtCents = ((balanceText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    val limCents = ((limitText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong()
                    val entity = (initial ?: AccountEntity(name = name.trim(), type = type)).copy(
                        name = name.trim(),
                        type = type,
                        institution = institution.trim(),
                        cardLast4 = last4.takeIf { it.length == 4 },
                        balanceCents = if (type == AccountType.CREDIT_CARD) 0L else amtCents,
                        creditUsedCents = if (type == AccountType.CREDIT_CARD) amtCents else 0L,
                        creditLimitCents = if (type == AccountType.CREDIT_CARD) limCents.coerceAtLeast(0L) else 0L,
                        billingDay = if (type == AccountType.CREDIT_CARD) (billDay.toIntOrNull() ?: 10).coerceIn(1, 31) else null,
                        repaymentDay = if (type == AccountType.CREDIT_CARD) (repayDay.toIntOrNull() ?: 28).coerceIn(1, 31) else null
                    )
                    onSave(entity)
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun CalibrateEquityDialog(
    account: AccountEntity,
    onDismiss: () -> Unit,
    onConfirm: (newEquityCents: Long, note: String) -> Unit
) {
    var equityText by remember {
        mutableStateOf(String.format(java.util.Locale.US, "%.2f", account.balanceCents / 100.0))
    }
    var note by remember { mutableStateOf("") }
    val newCents = equityText.toDoubleOrNull()?.let { (it * 100.0).roundToLong() }
    val delta = newCents?.let { it - account.balanceCents } ?: 0L

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("一键权益市值校准 · ${account.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("当前账面权益：${AmountFormatter.formatCentsPlain(account.balanceCents)}", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(
                    value = equityText,
                    onValueChange = { equityText = it },
                    label = { Text("最新账户总权益 (元)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                if (newCents != null && delta != 0L) {
                    val isProfit = delta > 0L
                    Text(
                        text = "将自动生成：${if (isProfit) "投资盈利 +" else "投资亏损 -"}${AmountFormatter.formatCentsPlain(kotlin.math.abs(delta))}（投资亏损已与日常消费预算隔离）",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorForTransactionType(if (isProfit) TransactionType.INCOME else TransactionType.EXPENSE)
                    )
                }
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("备注（如：本周螺纹钢平仓结算）") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(
                enabled = newCents != null && delta != 0L,
                onClick = { if (newCents != null) onConfirm(newCents, note) }
            ) { Text("确认生成盈亏流水") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepayCreditCardDialog(
    card: AccountEntity,
    sourceAccounts: List<AccountEntity>,
    onDismiss: () -> Unit,
    onConfirm: (fromId: String, amountCents: Long, note: String) -> Unit
) {
    var fromId by remember { mutableStateOf(sourceAccounts.firstOrNull()?.id.orEmpty()) }
    var amountText by remember {
        mutableStateOf(String.format(java.util.Locale.US, "%.2f", card.creditUsedCents / 100.0))
    }
    var note by remember { mutableStateOf("手动还${card.name}") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("还款至 ${card.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("选择扣款账户", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sourceAccounts.forEach { acc ->
                        FilterChip(selected = fromId == acc.id, onClick = { fromId = acc.id }, label = { Text(acc.name) })
                    }
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it },
                    label = { Text("还款金额 (元)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("备注") }, singleLine = true)
            }
        },
        confirmButton = {
            val yuan = amountText.toDoubleOrNull()
            Button(
                enabled = fromId.isNotBlank() && yuan != null && yuan > 0.0,
                onClick = { onConfirm(fromId, ((yuan ?: 0.0) * 100.0).roundToLong(), note) }
            ) { Text("确认还款") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
