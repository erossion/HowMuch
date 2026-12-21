package com.howmuch.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CreditCard
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.CreditCardCycleCalculator
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.formatAccountLabel
import com.howmuch.app.domain.engine.unknownAccount
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DashboardCardType
import com.howmuch.app.domain.model.NotificationMode
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.components.MiniStatusPill
import com.howmuch.app.ui.components.TransactionRowCard
import com.howmuch.app.ui.theme.HowMuchColors
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.theme.warningColor
import com.howmuch.app.ui.theme.warningContainerColor
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    state: MainUiState,
    onOpenPendingCenter: (PendingCenterTab) -> Unit,
    onOpenTransaction: (TransactionEntity) -> Unit,
    onOpenDuplicateGroup: (DuplicateSuspectGroup) -> Unit,
    onSetNotificationMode: (NotificationMode) -> Unit,
    onSaveDashboardCards: (List<DashboardCardType>) -> Unit,
    onClearAutoTag: () -> Unit,
    onOpenLedger: () -> Unit,
    onOpenStats: () -> Unit,
    onOpenAccounts: () -> Unit
) {
    var showCustomizeSheet by remember { mutableStateOf(false) }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val tagMap = remember(state.tags) { state.tags.associateBy { it.id } }

    // Home is strictly pinned to the current cycle (offset 0), decoupled from Stats browsing.
    val homeStats = state.homeCycleStats ?: state.cycleStats
    val homeBudgets = state.homeBudgetProgresses.ifEmpty { state.budgetProgresses }
    val hide = state.hideAmounts
    val dark = isSystemInDarkTheme()

    val hasAnyPending = state.duplicateSuspects.isNotEmpty() ||
        state.pendingReviewCount > 0 ||
        state.pendingUncategorizedCount > 0

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Spacer(Modifier.height(2.dp)) }

        state.settings.activeAutoTagId?.let { autoId ->
            val tag = tagMap[autoId]
            if (tag != null) {
                item(key = "active_auto_tag") {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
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

        val orderedCards = state.settings.enabledDashboardCards
        orderedCards.forEach { cardType ->
            when (cardType) {
                DashboardCardType.MONTHLY_OVERVIEW -> {
                    item(key = cardType.name) {
                        val heroBrush = if (dark) {
                            Brush.linearGradient(
                                listOf(HowMuchColors.HeroPineContainerDark, MaterialTheme.colorScheme.primaryContainer)
                            )
                        } else {
                            Brush.linearGradient(
                                listOf(HowMuchColors.HeroPineStart, MaterialTheme.colorScheme.primary)
                            )
                        }
                        val heroText = Color.White
                        val heroSubText = Color.White.copy(alpha = 0.82f)
                        val masterBudget = homeBudgets.firstOrNull { it.budget.categoryId == null }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(24.dp))
                                .background(heroBrush)
                                .clickable(onClick = onOpenStats)
                                .padding(18.dp)
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "本期净支出",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = heroSubText
                                    )
                                    Text(
                                        text = homeStats?.cycle?.label ?: "本月账期",
                                        style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                        color = heroSubText
                                    )
                                }

                                Text(
                                    text = maskMoney(AmountFormatter.formatCentsPlain(homeStats?.netExpenseCents ?: 0L), hide),
                                    style = tabularNumberStyle(MaterialTheme.typography.displaySmall, bold = true),
                                    color = heroText
                                )

                                if ((homeStats?.refundOffsetCents ?: 0L) > 0L) {
                                    Text(
                                        text = "已扣减退款 ${maskMoney(AmountFormatter.formatCentsPlain(homeStats!!.refundOffsetCents), hide)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = heroSubText
                                    )
                                }

                                HorizontalDivider(color = Color.White.copy(alpha = 0.22f))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    val net = homeStats?.netSavingsCents ?: 0L
                                    Text(
                                        text = "收入 ${maskMoney(AmountFormatter.formatCentsPlain(homeStats?.incomeCents ?: 0L), hide)}",
                                        style = tabularNumberStyle(MaterialTheme.typography.bodyMedium, bold = true),
                                        color = heroText
                                    )
                                    Text(
                                        text = "结余 ${maskMoney("${if (net >= 0) "+" else "-"}${AmountFormatter.formatCentsPlain(abs(net))}", hide)}",
                                        style = tabularNumberStyle(MaterialTheme.typography.bodyMedium, bold = true),
                                        color = heroText
                                    )
                                }

                                masterBudget?.let { bp ->
                                    val barColor = when {
                                        bp.percent >= 100 -> HowMuchColors.ExpenseDark
                                        bp.percent >= bp.budget.alertPercent1 -> HowMuchColors.WarningAmberDark
                                        else -> Color(0xFF9EE8CF)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        LinearProgressIndicator(
                                            progress = { (bp.percent / 100f).coerceIn(0f, 1f) },
                                            color = barColor,
                                            trackColor = Color.White.copy(alpha = 0.2f),
                                            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(999.dp))
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "总预算已用 ${bp.percent}%",
                                                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                                color = heroSubText
                                            )
                                            Text(
                                                text = if (bp.remainingCents >= 0L) {
                                                    "剩余 ${maskMoney(AmountFormatter.formatCentsPlain(bp.remainingCents), hide)}"
                                                } else {
                                                    "超支 ${maskMoney(AmountFormatter.formatCentsPlain(abs(bp.remainingCents)), hide)}"
                                                },
                                                style = tabularNumberStyle(MaterialTheme.typography.labelSmall),
                                                color = heroSubText
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.PENDING_ACTIONS -> {
                    if (hasAnyPending) {
                        item(key = cardType.name) {
                            val singleDupOnly = state.duplicateSuspects.size == 1 &&
                                state.pendingReviewCount == 0 &&
                                state.pendingUncategorizedCount == 0
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (state.duplicateSuspects.isNotEmpty()) {
                                    val firstDup = state.duplicateSuspects.first()
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = warningContainerColor(),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                if (state.duplicateSuspects.size == 1) onOpenDuplicateGroup(firstDup)
                                                else onOpenPendingCenter(PendingCenterTab.DUPLICATES)
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.MergeType,
                                                contentDescription = null,
                                                tint = warningColor(),
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = "核对 ${state.duplicateSuspects.size} 组疑似重复",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    color = MaterialTheme.colorScheme.onSurface
                                                )
                                                val sub = if (state.duplicateSuspects.size == 1) {
                                                    "${firstDup.duplicate.title} · ${maskMoney(AmountFormatter.formatCentsPlain(firstDup.duplicate.baseAmountCents), hide)}"
                                                } else {
                                                    "含 ${state.duplicateSuspects.count { it.highConfidence }} 组高置信疑似 · 逐组查看余额影响"
                                                }
                                                Text(
                                                    text = sub,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.Rounded.ChevronRight,
                                                contentDescription = null,
                                                tint = warningColor()
                                            )
                                        }
                                    }
                                }

                                if (!singleDupOnly && (state.pendingReviewCount > 0 || state.pendingUncategorizedCount > 0)) {
                                    // Keep overlapping queue counts strictly separated, never added together.
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                val target = if (state.pendingReviewCount > 0) PendingCenterTab.REVIEW
                                                else PendingCenterTab.UNCATEGORIZED
                                                onOpenPendingCenter(target)
                                            }
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            val parts = buildList {
                                                if (state.pendingReviewCount > 0) add("待确认 ${state.pendingReviewCount} 笔")
                                                if (state.pendingUncategorizedCount > 0) add("待分类 ${state.pendingUncategorizedCount} 笔")
                                            }
                                            Text(
                                                text = "全部历史 · ${parts.joinToString(" · ")}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Text(
                                                    "查看",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                                Icon(
                                                    imageVector = Icons.Rounded.ChevronRight,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.RECENT_LEDGER -> {
                    item(key = "recent_ledger_section") {
                        val recentBooked = remember(state.transactions) {
                            state.transactions.filter { it.status == TransactionStatus.BOOKED && it.deletedAt == null }.take(5)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("近期已入账", style = MaterialTheme.typography.titleMedium)
                                Row(
                                    modifier = Modifier.clickable(onClick = onOpenLedger).padding(vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("全部流水", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    Icon(
                                        Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }

                            if (recentBooked.isEmpty()) {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "暂无已入账流水。开启通知监听后将自动记账，或点击底栏「＋」手动记一笔。",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(18.dp)
                                    )
                                }
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column {
                                        recentBooked.forEachIndexed { idx, tx ->
                                            if (idx > 0) {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(start = 66.dp, end = 14.dp),
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                                                )
                                            }
                                            val accName = if (tx.unknownAccount) "账户待定"
                                            else accountMap[tx.accountId]?.let { formatAccountLabel(it) } ?: "账户"
                                            val targetName = tx.targetAccountId?.let { accountMap[it]?.name }
                                            val cat = tx.categoryId?.let { categoryMap[it] }
                                            val tags = state.txTagMap[tx.id].orEmpty().mapNotNull { tagMap[it]?.name }
                                            TransactionRowCard(
                                                tx = tx,
                                                accountName = accName,
                                                targetAccountName = targetName,
                                                categoryName = cat?.name,
                                                tagNames = tags,
                                                category = cat,
                                                grouped = true,
                                                hideAmounts = hide,
                                                onClick = { onOpenTransaction(tx) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.BUDGET_PROGRESS -> {
                    val catBudgets = homeBudgets.filter { it.budget.categoryId != null }
                    if (catBudgets.isNotEmpty()) {
                        item(key = cardType.name) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenStats)
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("分类预算进度", style = MaterialTheme.typography.titleSmall)
                                        Text("查看详情", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                    catBudgets.take(4).forEach { bp ->
                                        val barColor = when {
                                            bp.percent >= 100 -> colorForTransactionType(TransactionType.EXPENSE)
                                            bp.percent >= bp.budget.alertPercent1 -> warningColor()
                                            else -> MaterialTheme.colorScheme.primary
                                        }
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(bp.budget.name, style = MaterialTheme.typography.bodySmall)
                                                Text(
                                                    text = "${bp.percent}% · ${maskMoney(AmountFormatter.formatCentsPlain(bp.spentCents), hide)} / ${maskMoney(AmountFormatter.formatCentsPlain(bp.budget.limitCents), hide)}",
                                                    style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                                    color = if (bp.percent >= bp.budget.alertPercent1) barColor else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            LinearProgressIndicator(
                                                progress = { (bp.percent / 100f).coerceIn(0f, 1f) },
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

                DashboardCardType.CREDIT_CARD_DUE -> {
                    val cards = state.accounts.filter { it.type == AccountType.CREDIT_CARD && it.billingDay != null && it.repaymentDay != null }
                    if (cards.isNotEmpty()) {
                        item(key = cardType.name) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAccounts)
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Icon(Icons.Rounded.CreditCard, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                        Text("信用卡还款提醒", style = MaterialTheme.typography.titleSmall)
                                    }
                                    cards.forEach { card ->
                                        val info = CreditCardCycleCalculator.calculate(card.billingDay!!, card.repaymentDay!!)
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Text(formatAccountLabel(card), style = MaterialTheme.typography.bodySmall)
                                                MiniStatusPill(
                                                    text = "剩 ${info.daysUntilRepayment} 天",
                                                    bg = if (info.daysUntilRepayment <= 7) warningContainerColor() else MaterialTheme.colorScheme.surfaceContainerHigh,
                                                    fg = if (info.daysUntilRepayment <= 7) warningColor() else MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Text(
                                                text = (if (card.creditUsedCents < 0) "溢缴款 " else "账面欠款 ") +
                                                    maskMoney(AmountFormatter.formatCentsPlain(card.creditUsedCents), hide),
                                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                DashboardCardType.NET_WORTH -> {
                    item(key = cardType.name) {
                        val assets = state.accounts.sumOf {
                            if (it.type == AccountType.CREDIT_CARD) (-it.creditUsedCents).coerceAtLeast(0L) else it.balanceCents
                        }
                        val debt = state.accounts.filter { it.type == AccountType.CREDIT_CARD }.sumOf { it.creditUsedCents.coerceAtLeast(0L) }
                        val netWorth = assets - debt
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenAccounts)
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp).fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text("净资产速览", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        text = maskMoney(AmountFormatter.formatCentsPlain(netWorth), hide),
                                        style = tabularNumberStyle(MaterialTheme.typography.titleLarge, bold = true)
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        "总资产 ${maskMoney(AmountFormatter.formatCentsPlain(assets), hide)}",
                                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        "账面欠款 ${maskMoney(AmountFormatter.formatCentsPlain(debt), hide)}",
                                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                        color = colorForTransactionType(TransactionType.EXPENSE)
                                    )
                                }
                            }
                        }
                    }
                }

                DashboardCardType.NOTIFICATION_MODE_SWITCH -> {
                    // Preserved strictly for users who explicitly enable this optional dashboard card.
                    item(key = cardType.name) {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("通知降噪模式", style = MaterialTheme.typography.titleSmall)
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

                DashboardCardType.TOP_CATEGORIES -> {
                    val top = homeStats?.expenseByCategory?.take(4).orEmpty()
                    if (top.isNotEmpty()) {
                        item(key = cardType.name) {
                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth().clickable(onClick = onOpenStats)
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("分类支出排行", style = MaterialTheme.typography.titleSmall)
                                    top.forEach { item ->
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text("${item.category.name} (${item.count} 笔)", style = MaterialTheme.typography.bodySmall)
                                            Text(
                                                maskMoney(AmountFormatter.formatCentsPlain(item.netCents), hide),
                                                style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            OutlinedButton(
                onClick = { showCustomizeSheet = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp)
            ) {
                Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("定制首页布局")
            }
        }

        item { Spacer(Modifier.height(20.dp)) }
    }

    if (showCustomizeSheet) {
        CustomizeDashboardSheet(
            currentCards = state.settings.enabledDashboardCards,
            onDismiss = { showCustomizeSheet = false },
            onSave = {
                onSaveDashboardCards(it)
                showCustomizeSheet = false
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomizeDashboardSheet(
    currentCards: List<DashboardCardType>,
    onDismiss: () -> Unit,
    onSave: (List<DashboardCardType>) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var orderedCards by remember {
        mutableStateOf(currentCards + DashboardCardType.entries.filter { it !in currentCards })
    }
    var enabledSet by remember { mutableStateOf(currentCards.toSet()) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("自定义首页展示模块", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            orderedCards.forEachIndexed { idx, card ->
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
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
                            ) { Icon(Icons.Rounded.ArrowUpward, contentDescription = "上移") }
                            IconButton(
                                enabled = idx < orderedCards.lastIndex,
                                onClick = {
                                    val mutable = orderedCards.toMutableList()
                                    val tmp = mutable[idx + 1]
                                    mutable[idx + 1] = mutable[idx]
                                    mutable[idx] = tmp
                                    orderedCards = mutable
                                }
                            ) { Icon(Icons.Rounded.ArrowDownward, contentDescription = "下移") }
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) { Text("取消") }
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.Button(onClick = {
                    val chosen = orderedCards.filter { it in enabledSet }
                        .ifEmpty { listOf(DashboardCardType.MONTHLY_OVERVIEW) }
                    onSave(chosen)
                }) { Text("保存布局") }
            }
        }
    }
}
