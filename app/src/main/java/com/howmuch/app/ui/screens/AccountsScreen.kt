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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.TrendingUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.domain.engine.CreditCardCycleCalculator
import com.howmuch.app.domain.engine.formatAccountLabel
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.components.MiniStatusPill
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.theme.warningColor
import com.howmuch.app.ui.theme.warningContainerColor
import kotlin.math.abs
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

    val hide = state.hideAmounts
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
            Spacer(Modifier.height(2.dp))
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top
                    ) {
                        Column {
                            Text("净资产", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f))
                            Text(
                                maskMoney(AmountFormatter.formatCentsPlain(netWorth), hide),
                                style = tabularNumberStyle(MaterialTheme.typography.headlineMedium, bold = true),
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        OutlinedButton(onClick = { createAccountType = AccountType.DEBIT_CARD }) {
                            Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("添加账户")
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            "总资产 ${maskMoney(AmountFormatter.formatCentsPlain(totalAssets), hide)}",
                            style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            "账面总欠款 ${maskMoney(AmountFormatter.formatCentsPlain(totalDebt), hide)}",
                            style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true),
                            color = colorForTransactionType(TransactionType.EXPENSE)
                        )
                    }
                }
            }
        }

        if (unresolvedLogs.isNotEmpty()) {
            item {
                Text("未解释余额差额 (${unresolvedLogs.size})", style = MaterialTheme.typography.titleSmall)
            }
            items(unresolvedLogs, key = { it.id }) { log ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            log.note + "\n未解释差额 " +
                                java.math.BigDecimal.valueOf(log.unexplainedCents ?: log.deltaCents, 2).toPlainString() + " 元",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { onResolveCalibrationLog(log) }) { Text("已知晓") }
                    }
                }
            }
        }

        item {
            Text("储蓄卡与电子钱包", style = MaterialTheme.typography.titleMedium)
        }
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    regularAssetAccounts.forEachIndexed { idx, acc ->
                        if (idx > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 58.dp, end = 14.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { editingAccount = acc }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = if (acc.type == AccountType.DEBIT_CARD) Icons.Rounded.AccountBalance
                                    else Icons.Rounded.AccountBalanceWallet,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column {
                                    Text(formatAccountLabel(acc), style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${acc.type.label} · ${acc.institution.ifBlank { "点击校准余额或绑定卡尾号" }}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    maskMoney(AmountFormatter.formatCentsPlain(acc.balanceCents), hide),
                                    style = tabularNumberStyle(MaterialTheme.typography.titleMedium, bold = true)
                                )
                                TextButton(onClick = { onViewLedger(acc.id) }) { Text("查看流水") }
                            }
                        }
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
                Text("投资与理财", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { createAccountType = AccountType.INVESTMENT }) {
                    Text("+ 添加期货/理财")
                }
            }
        }
        if (investmentAccounts.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().clickable { createAccountType = AccountType.INVESTMENT }
                ) {
                    Text(
                        "尚未添加投资账户。添加「期货保证金 / 基金 / 理财」账户后，划转会自动记为内部转账，支持权益校准算盈亏且与日常消费预算隔离。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(investmentAccounts, key = { it.id }) { acc ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().clickable { editingAccount = acc }
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Rounded.TrendingUp, contentDescription = null, tint = colorForTransactionType(TransactionType.REFUND))
                                Text(formatAccountLabel(acc), style = MaterialTheme.typography.titleSmall)
                            }
                            MiniStatusPill(
                                text = "不计日常预算",
                                bg = MaterialTheme.colorScheme.tertiaryContainer,
                                fg = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                maskMoney(AmountFormatter.formatCentsPlain(acc.balanceCents), hide),
                                style = tabularNumberStyle(MaterialTheme.typography.titleLarge, bold = true)
                            )
                            OutlinedButton(onClick = { calibrateTarget = acc }) { Text("校准权益") }
                        }
                    }
                }
            }
        }

        item {
            Text("信用卡与信用账户", style = MaterialTheme.typography.titleMedium)
        }
        items(creditCards, key = { it.id }) { card ->
            val info = if (card.billingDay != null && card.repaymentDay != null) {
                CreditCardCycleCalculator.calculate(card.billingDay, card.repaymentDay)
            } else null
            val billedAmount = if (info != null) {
                state.transactions.filter {
                    it.accountId == card.id && it.status == TransactionStatus.BOOKED &&
                        it.type == TransactionType.EXPENSE &&
                        (it.fundsAt ?: it.occurredAt) in info.billedStartMs..info.billedEndMs
                }.sumOf { it.baseAmountCents }
            } else 0L
            val unbilledAmount = if (info != null) {
                state.transactions.filter {
                    it.accountId == card.id && it.status == TransactionStatus.BOOKED &&
                        it.type == TransactionType.EXPENSE &&
                        (it.fundsAt ?: it.occurredAt) >= info.unbilledStartMs
                }.sumOf { it.baseAmountCents }
            } else 0L
            val available = (card.creditLimitCents - card.creditUsedCents).coerceAtLeast(0L)
            val usageRatio = if (card.creditLimitCents > 0L) {
                (card.creditUsedCents.toFloat() / card.creditLimitCents.toFloat()).coerceIn(0f, 1f)
            } else 0f

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().clickable { editingAccount = card }
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.CreditCard, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(formatAccountLabel(card), style = MaterialTheme.typography.titleSmall)
                                if (info != null) {
                                    Text(
                                        "账单日 ${card.billingDay}日 · 还款日 ${card.repaymentDay}日",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (info != null) {
                            MiniStatusPill(
                                text = "剩 ${info.daysUntilRepayment} 天",
                                bg = if (info.daysUntilRepayment <= 7) warningContainerColor() else MaterialTheme.colorScheme.surfaceContainerHigh,
                                fg = if (info.daysUntilRepayment <= 7) warningColor() else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column {
                            Text(
                                if (card.creditUsedCents < 0) "溢缴款" else "账面总欠款",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                maskMoney(AmountFormatter.formatCentsPlain(card.creditUsedCents), hide),
                                style = tabularNumberStyle(MaterialTheme.typography.titleLarge, bold = true),
                                color = colorForTransactionType(TransactionType.EXPENSE)
                            )
                        }
                        OutlinedButton(onClick = { repayTargetCard = card }) { Text("记录还款") }
                    }

                    LinearProgressIndicator(
                        progress = { usageRatio },
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp))
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            "可用额度 ${maskMoney(AmountFormatter.formatCentsPlain(available), hide)}",
                            style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = { onViewLedger(card.id) }) { Text("查看流水") }
                    }
                    if (info != null) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("已出账期消费 ${maskMoney(AmountFormatter.formatCentsPlain(billedAmount), hide)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("未出账期消费 ${maskMoney(AmountFormatter.formatCentsPlain(unbilledAmount), hide)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(24.dp)) }
    }

    editingAccount?.let { acc ->
        EditAccountDialog(
            initial = acc,
            defaultType = acc.type,
            onDismiss = { editingAccount = null },
            onSave = { onUpsertAccount(it); editingAccount = null }
        )
    }
    createAccountType?.let { defaultType ->
        EditAccountDialog(
            initial = null,
            defaultType = defaultType,
            onDismiss = { createAccountType = null },
            onSave = { onUpsertAccount(it); createAccountType = null }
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
                    label = {
                        Text(
                            if (type == AccountType.CREDIT_CARD) "账面欠款，溢缴款填负数 (元)"
                            else if (type == AccountType.INVESTMENT) "当前账户总权益 (元)"
                            else "当前余额 (元)"
                        )
                    },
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
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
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
                        text = "将自动生成：${if (isProfit) "投资盈利 +" else "投资亏损 -"}${AmountFormatter.formatCentsPlain(abs(delta))}（投资亏损已与日常消费预算隔离）",
                        style = MaterialTheme.typography.bodySmall,
                        color = colorForTransactionType(if (isProfit) TransactionType.INCOME else TransactionType.EXPENSE)
                    )
                }
                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text("备注（如：本周结算）") }, singleLine = true)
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
        mutableStateOf(String.format(java.util.Locale.US, "%.2f", card.creditUsedCents.coerceAtLeast(0L) / 100.0))
    }
    var note by remember { mutableStateOf("手动还${card.name}") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("记录还款至 ${card.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "仅更新本地账本内部转账记录，不会向银行发起实际转账。",
                    style = MaterialTheme.typography.bodySmall,
                    color = warningColor()
                )
                Text("选择扣款账户", style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    sourceAccounts.forEach { acc ->
                        FilterChip(selected = fromId == acc.id, onClick = { fromId = acc.id }, label = { Text(formatAccountLabel(acc)) })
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
            ) { Text("记录还款") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
