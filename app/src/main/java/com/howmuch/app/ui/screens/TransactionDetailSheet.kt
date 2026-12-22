package com.howmuch.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallSplit
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.ActionFeedback
import com.howmuch.app.domain.engine.BookTime
import com.howmuch.app.domain.engine.TransactionSaveResult
import com.howmuch.app.domain.engine.bookTime
import com.howmuch.app.domain.engine.formatAccountLabel
import com.howmuch.app.domain.engine.refundAllocations
import com.howmuch.app.domain.engine.unknownAccount
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.domain.model.reviewDisplayText
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.components.TimeField
import com.howmuch.app.ui.theme.CategoryIconWell
import com.howmuch.app.ui.theme.colorForTransactionType
import com.howmuch.app.ui.theme.iconForCategoryKey
import com.howmuch.app.ui.theme.maskEmbeddedMoney
import com.howmuch.app.ui.theme.maskMoney
import com.howmuch.app.ui.theme.maskedMoneySemantics
import com.howmuch.app.ui.theme.parseCategoryColor
import com.howmuch.app.ui.theme.tabularNumberStyle
import com.howmuch.app.ui.theme.warningColor
import com.howmuch.app.ui.theme.warningContainerColor
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToLong

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TransactionDetailSheet(
    vm: MainViewModel,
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
        newAmountCents: Long?,
        time: BookTime
    ) -> TransactionSaveResult,
    onConfirmPending: suspend () -> ActionFeedback,
    onRefund: (String?) -> Unit,
    onSame: (String) -> Unit,
    visibleIds: List<String>,
    onNavigate: (String) -> Unit,
    onReloadLatest: (TransactionEntity) -> Unit,
    onSplit: suspend () -> ActionFeedback,
    onDelete: suspend () -> ActionFeedback
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sheetScope = rememberCoroutineScope()
    val hide = state.hideAmounts
    var activeTab by remember(tx.id) { mutableIntStateOf(0) } // 0=编辑账目, 1=来源与凭据
    var rawExpanded by remember(tx.id) { mutableStateOf(false) }

    var selectedType by remember(tx.id) { mutableStateOf(tx.type) }
    var titleText by remember(tx.id) { mutableStateOf(tx.title) }
    var amountText by remember(tx.id) {
        mutableStateOf(
            if (tx.baseAmountCents > 0L) String.format(Locale.US, "%.2f", tx.baseAmountCents / 100.0) else ""
        )
    }
    val repay = tx.transferSubType == TransferSubType.CREDIT_CARD_REPAY
    val onlyCard = repay && tx.targetAccountId == null &&
        state.accounts.any { it.id == tx.accountId && it.type == AccountType.CREDIT_CARD }
    var selectedAccountId by remember(tx.id) { mutableStateOf(if (onlyCard || tx.unknownAccount) "" else tx.accountId) }
    var selectedTargetAccountId by remember(tx.id) { mutableStateOf(if (onlyCard) tx.accountId else tx.targetAccountId) }
    var selectedCategoryId by remember(tx.id) { mutableStateOf(tx.categoryId) }
    var userNote by remember(tx.id) { mutableStateOf(tx.userNote) }
    var selectedTagIds by remember(tx.id) { mutableStateOf(state.txTagMap[tx.id].orEmpty().toSet()) }
    var learnMerchant by remember(tx.id) { mutableStateOf(true) }
    var time by remember(tx.id) { mutableStateOf(tx.bookTime()) }
    var rawEvents by remember(tx.id) { mutableStateOf<List<RawEventEntity>>(emptyList()) }
    var linkedPlan by remember(tx.id) { mutableStateOf<Schedule?>(null) }
    var saving by remember(tx.id) { mutableStateOf(false) }
    var saveError by remember(tx.id) { mutableStateOf<String?>(null) }
    var conflictTx by remember(tx.id) { mutableStateOf<TransactionEntity?>(null) }
    var showConflictDiff by remember(tx.id) { mutableStateOf(false) }
    var requestSeq by remember(tx.id) { mutableIntStateOf(0) }

    val needsFee = tx.status == TransactionStatus.PENDING_REVIEW &&
        tx.evidence.any { it.business == "零钱提现" && (it.feeCents ?: 0) > 0 }
    val isZeroPlaceholder = tx.baseAmountCents == 0L
    val resolvedAmountCents = if (isZeroPlaceholder) {
        ((amountText.toDoubleOrNull() ?: 0.0) * 100.0).roundToLong().coerceAtLeast(0L)
    } else {
        tx.baseAmountCents
    }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }

    LaunchedEffect(tx.id, tx.syncVersion) {
        rawEvents = loadRawEvents(tx.id)
        linkedPlan = vm.attachedPlan(tx.id)
    }

    val filteredCats = remember(state.categories, selectedType) {
        val catType = if (selectedType == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
        state.categories.filter { it.type == catType }
    }
    val currentCategory = selectedCategoryId?.let { categoryMap[it] }
    val position = visibleIds.indexOf(tx.id)

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            // Fixed Summary Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CategoryIconWell(category = currentCategory, type = selectedType, size = 44.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = titleText.ifBlank { tx.title },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            selectedAccountId.isBlank() -> "资金账户待定"
                            else -> accountMap[selectedAccountId]?.let { formatAccountLabel(it) } ?: "未知账户"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selectedAccountId.isBlank()) warningColor() else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    text = if (isZeroPlaceholder && resolvedAmountCents <= 0L) "待补金额"
                    else maskMoney(
                        AmountFormatter.formatSigned(
                            baseCents = resolvedAmountCents,
                            type = selectedType,
                            originalCents = if (isZeroPlaceholder) resolvedAmountCents else tx.originalAmountCents,
                            originalCurrency = tx.originalCurrency
                        ),
                        hide
                    ),
                    style = tabularNumberStyle(MaterialTheme.typography.headlineSmall, bold = true),
                    color = if (isZeroPlaceholder && resolvedAmountCents <= 0L) warningColor()
                    else colorForTransactionType(selectedType),
                    modifier = Modifier.maskedMoneySemantics(hide)
                )
            }

            if (position >= 0 || tx.relatedTransactionId != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (position > 0) {
                        TextButton(onClick = { onNavigate(visibleIds[position - 1]) }) {
                            Icon(Icons.Rounded.ChevronLeft, contentDescription = null)
                            Text("上一笔")
                        }
                    } else Spacer(Modifier.width(1.dp))
                    tx.relatedTransactionId?.let { id ->
                        TextButton(onClick = { onNavigate(id) }) { Text("查看关联流水") }
                    }
                    if (position >= 0 && position + 1 < visibleIds.size) {
                        TextButton(onClick = { onNavigate(visibleIds[position + 1]) }) {
                            Text("下一笔")
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                        }
                    } else Spacer(Modifier.width(1.dp))
                }
            } else {
                Spacer(Modifier.height(8.dp))
            }

            // 2-Tab Switcher
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                listOf("编辑账目", "来源与凭据 (${tx.evidence.size})").forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = activeTab == idx,
                        onClick = { activeTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, 2)
                    ) { Text(label) }
                }
            }

            Spacer(Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (activeTab == 0) {
                    linkedPlan?.let { plan ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (plan.seriesId != null) {
                                    "已关联循环计划（第 ${(plan.periodIndex ?: 0) + 1} 期）：不可直接修改类型、账户或金额，不可直接删除或拆分；分类、标签、备注与合规时间可正常编辑。"
                                } else {
                                    "已关联计划账单：不可直接修改类型、账户或金额；分类、标签、备注与合规时间可正常编辑。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                    if (tx.status == TransactionStatus.PENDING_REVIEW) {
                        Surface(color = warningContainerColor(), shape = RoundedCornerShape(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    if (isZeroPlaceholder) "此条来自无金额通知，请补填金额或导入账单自动核销"
                                    else tx.reviewDisplayText ?: "请核实这笔流水",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = warningColor(),
                                    modifier = Modifier.weight(1f)
                                )
                                if (!isZeroPlaceholder && !tx.hasReviewReason) {
                                    Button(
                                        enabled = !saving,
                                        onClick = {
                                            if (saving) return@Button
                                            saving = true
                                            saveError = null
                                            sheetScope.launch {
                                                try {
                                                    val res = onConfirmPending()
                                                    if (res.succeeded) onDismiss() else saveError = res.message
                                                } finally {
                                                    saving = false
                                                }
                                            }
                                        }
                                    ) { Text("确认入账") }
                                }
                            }
                        }
                    }

                    if (tx.status == TransactionStatus.BOOKED && tx.type == TransactionType.REFUND) {
                        var showOriginals by remember(tx.id) { mutableStateOf(false) }
                        tx.reviewDisplayText?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                        if (needsFee) Text("请在账单导入中绑定银行卡并重选原文件，确认提现手续费口径。", style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { showOriginals = true }) {
                            Text(if (tx.relatedTransactionId == null) "选择退款原单" else "更改退款原单")
                        }
                        if (showOriginals) {
                            val available by produceState(emptyList<TransactionEntity>(), tx, state.revision) {
                                value = vm.timeline.refundCandidates(tx.occurredAt, tx.originalCurrency, tx.baseAmountCents)
                            }
                            val candidates = remember(available, state.transactions, tx) {
                                val allocation = refundAllocations(state.transactions.filterNot { it.id == tx.id })
                                available.filter { x ->
                                    x.status == TransactionStatus.BOOKED && x.type == TransactionType.EXPENSE &&
                                        x.occurredAt <= tx.occurredAt && x.originalCurrency == tx.originalCurrency &&
                                        x.baseAmountCents - (allocation[x.id] ?: 0L) >= tx.baseAmountCents
                                }.sortedWith(
                                    compareByDescending<TransactionEntity> { it.merchant == tx.merchant }
                                        .thenByDescending { it.accountId == tx.accountId }
                                        .thenByDescending { it.occurredAt }
                                )
                            }
                            AlertDialog(
                                onDismissRequest = { showOriginals = false },
                                title = { Text("选择原支出 · 仅调整消费归属") },
                                text = {
                                    LazyColumn {
                                        if (candidates.isEmpty()) item { Text("没有可用原支出，请先核对消费记录") }
                                        items(candidates) { original ->
                                            TextButton(onClick = { onRefund(original.id); onDismiss() }) {
                                                Text(
                                                    AmountFormatter.formatDateTimeShort(original.occurredAt) + " · " +
                                                        original.title + " · " + maskMoney(AmountFormatter.formatCentsPlain(original.baseAmountCents), hide) +
                                                        " · " + (accountMap[original.accountId]?.name.orEmpty())
                                                )
                                            }
                                        }
                                    }
                                },
                                confirmButton = { TextButton(onClick = { showOriginals = false }) { Text("取消") } },
                                dismissButton = {
                                    if (tx.relatedTransactionId != null) {
                                        TextButton(onClick = { onRefund(null); onDismiss() }) { Text("解除关联") }
                                    }
                                }
                            )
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

                    Text("消费日期 · 中国标准时间", style = MaterialTheme.typography.labelLarge)
                    TimeField(time) { time = it }
                    if (time != tx.bookTime()) {
                        Text(maskEmbeddedMoney(vm.impact(tx, time), hide), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }

                    OutlinedTextField(
                        value = titleText,
                        onValueChange = { titleText = it },
                        label = { Text("标题 / 商户") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TransactionType.entries.forEach { t ->
                            FilterChip(
                                selected = selectedType == t,
                                onClick = {
                                    selectedType = t
                                    if (t == TransactionType.TRANSFER) {
                                        selectedCategoryId = null
                                    } else {
                                        val targetCatType = if (t == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
                                        if (state.categories.none { it.id == selectedCategoryId && it.type == targetCatType }) {
                                            selectedCategoryId = state.categories.firstOrNull { it.type == targetCatType && !it.isUncategorized }?.id
                                        }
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
                                val cColor = parseCategoryColor(cat.colorHex, colorForTransactionType(selectedType))
                                FilterChip(
                                    selected = selectedCategoryId == cat.id,
                                    onClick = { selectedCategoryId = cat.id },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = iconForCategoryKey(cat.iconKey, selectedType),
                                            contentDescription = null,
                                            tint = cColor,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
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
                                label = { Text(formatAccountLabel(acc)) }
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
                                    label = { Text(formatAccountLabel(acc)) }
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
                } else {
                    // Tab 1: 来源与凭据 (Read-only inspection)
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("消费日期", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(tx.bookTime().display(), style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true))
                            }
                            tx.fundsAt?.let { fundsTs ->
                                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                                    Text("实际扣款 / 到账日", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(
                                        BookTime(fundsTs, tx.sourceDateOnly ?: false).display(),
                                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true)
                                    )
                                }
                            }
                        }
                    }

                    tx.sourceAt?.let { src ->
                        Text(
                            "原始凭据时间：${BookTime(src, tx.sourceDateOnly ?: false).display()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    tx.candidateId?.let { id ->
                        val found by produceState<TransactionEntity?>(null, id, state.revision) { value = vm.fetch(id) }
                        found?.takeIf { it.status == TransactionStatus.BOOKED }?.let { candidate ->
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        "发现已入账候选 · ${candidate.title} · ${accountMap[candidate.accountId]?.let { formatAccountLabel(it) } ?: "未知账户"} · ${maskMoney(AmountFormatter.formatCentsPlain(candidate.baseAmountCents), hide)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.maskedMoneySemantics(hide)
                                    )
                                    if (candidate.type == tx.type && candidate.baseAmountCents == tx.baseAmountCents && tx.type != TransactionType.TRANSFER) {
                                        OutlinedButton(onClick = { onSame(id); onDismiss() }) {
                                            Text("同一笔，合并来源，余额不变")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (tx.evidence.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("已关联来源凭据 (${tx.evidence.size} 份)", style = MaterialTheme.typography.titleSmall)
                            if (tx.evidence.size > 1 && tx.type != TransactionType.TRANSFER) {
                                OutlinedButton(
                                    enabled = !saving,
                                    onClick = {
                                        if (saving) return@OutlinedButton
                                        saving = true
                                        saveError = null
                                        conflictTx = null
                                        val seq = ++requestSeq
                                        sheetScope.launch {
                                            val res = try {
                                                onSplit()
                                            } finally {
                                                if (seq == requestSeq) saving = false
                                            }
                                            if (seq != requestSeq) return@launch
                                            if (res.succeeded) onDismiss() else saveError = res.message
                                        }
                                    }
                                ) {
                                    Icon(Icons.Rounded.CallSplit, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("拆出待核对")
                                }
                            }
                        }
                        tx.evidence.forEach { proof ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(14.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        listOfNotNull(proof.source, proof.channel, proof.merchant).joinToString(" · "),
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    Text(
                                        listOfNotNull(
                                            proof.last4?.let { "尾号 $it" },
                                            proof.order?.let { "单号 $it" },
                                            BookTime(proof.time, proof.dateOnly).display(),
                                            maskMoney(AmountFormatter.formatCentsPlain(proof.amount), hide)
                                        ).joinToString(" · "),
                                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.maskedMoneySemantics(hide)
                                    )
                                }
                            }
                        }
                    }

                    if (tx.autoNote.isNotBlank()) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("系统自动明细（只读）", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    if (hide) "金额已隐藏 · 关闭隐藏开关后查看系统明细" else tx.autoNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.maskedMoneySemantics(hide)
                                )
                            }
                        }
                    }

                    if (rawEvents.isNotEmpty()) {
                        TextButton(onClick = { rawExpanded = !rawExpanded }) {
                            Text("原始渠道快照 (${rawEvents.size} 条)")
                            Icon(
                                if (rawExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = null
                            )
                        }
                        if (rawExpanded) {
                            rawEvents.forEach { raw ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
                                ) {
                                    Column(modifier = Modifier.padding(10.dp)) {
                                        Text(
                                            "${raw.source.displayName} · ${AmountFormatter.formatDateTimeShort(raw.occurredAt)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            if (hide) "金额已隐藏 · 关闭隐藏开关后查看原始快照" else "${raw.rawTitle} ${raw.rawContent}".trim(),
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.maskedMoneySemantics(hide)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }

            // Sticky Error + Conflict Diff Bar
            saveError?.let { message ->
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        if (conflictTx != null) {
                            TextButton(onClick = { showConflictDiff = true }) { Text("查看差异") }
                        }
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 8.dp))
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    enabled = !saving,
                    onClick = {
                        if (saving) return@OutlinedButton
                        saving = true
                        saveError = null
                        conflictTx = null
                        val seq = ++requestSeq
                        sheetScope.launch {
                            val res = try {
                                onDelete()
                            } finally {
                                if (seq == requestSeq) saving = false
                            }
                            if (seq != requestSeq) return@launch
                            if (res.succeeded) onDismiss() else saveError = res.message
                        }
                    }
                ) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("删除")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
                    val canSave = !saving && !needsFee && resolvedAmountCents > 0L && selectedAccountId.isNotBlank() &&
                        (selectedType != TransactionType.TRANSFER || (!selectedTargetAccountId.isNullOrBlank() &&
                            selectedAccountId != selectedTargetAccountId && (!repay || state.accounts.any {
                                it.id == selectedTargetAccountId && it.type == AccountType.CREDIT_CARD
                            })))
                    Button(
                        enabled = canSave,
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
                                        saveError = "账本已更新，已保留你的草稿未覆盖"
                                        conflictTx = result.latest
                                    }
                                    is TransactionSaveResult.ValidationError -> saveError = result.message
                                    is TransactionSaveResult.Failure -> saveError = result.message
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

    if (showConflictDiff && conflictTx != null) {
        val latest = conflictTx!!
        val diffs = buildList {
            if (titleText != latest.title) add(Triple("标题", titleText, latest.title))
            if (selectedType != latest.type) add(Triple("类型", selectedType.label, latest.type.label))
            if (selectedAccountId != latest.accountId) {
                add(Triple("账户", accountMap[selectedAccountId]?.name ?: "未选", accountMap[latest.accountId]?.name ?: "未知"))
            }
            if (selectedCategoryId != latest.categoryId) {
                add(Triple("分类", categoryMap[selectedCategoryId]?.name ?: "无", categoryMap[latest.categoryId]?.name ?: "无"))
            }
            if (userNote != latest.userNote) add(Triple("个人备注", userNote.ifBlank { "（空）" }, latest.userNote.ifBlank { "（空）" }))
            if (time != latest.bookTime()) add(Triple("消费日期", time.display(), latest.bookTime().display()))
        }
        AlertDialog(
            onDismissRequest = { showConflictDiff = false },
            title = { Text("查看草稿与最新记录差异") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "在确认放弃之前，你的输入不会被覆盖。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (diffs.isEmpty()) {
                        Text("版本已推进（可能为来源凭据或状态更新），可见字段一致。", style = MaterialTheme.typography.bodySmall)
                    } else {
                        diffs.forEach { (field, mine, remote) ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(field, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                    Text("你的草稿：$mine", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                    Text("最新版本：$remote", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showConflictDiff = false }) { Text("保留草稿继续编辑") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showConflictDiff = false
                    onReloadLatest(latest)
                }) { Text("放弃草稿并加载最新") }
            }
        )
    }
}
