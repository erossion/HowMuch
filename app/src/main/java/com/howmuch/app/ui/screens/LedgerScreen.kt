package com.howmuch.app.ui.screens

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
import com.howmuch.app.ui.MainUiState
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
    state: MainUiState,
    initialFilter: LedgerFilter = LedgerFilter.ALL,
    onOpenTransaction: (TransactionEntity) -> Unit,
    onBatchCategorize: (List<String>, String) -> Unit,
    onManualMerge: (String, String) -> Unit,
    onMergeDuplicateGroup: (DuplicateSuspectGroup) -> Unit = {},
    onMergeAllHighConfidenceDuplicates: () -> Unit = {},
    onDismissDuplicateGroup: (String) -> Unit = {}
) {
    var activeFilter by remember(initialFilter) { mutableStateOf(initialFilter) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedAccountId by remember { mutableStateOf<String?>(null) }
    var selectedTagId by remember { mutableStateOf<String?>(null) }

    var mergeSelectMode by remember { mutableStateOf(false) }
    var mergeSelectedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    var showBatchSheet by remember { mutableStateOf(false) }
    var showDuplicateDialog by remember { mutableStateOf(false) }

    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val tagMap = remember(state.tags) { state.tags.associateBy { it.id } }

    val filtered = remember(state.transactions, activeFilter, searchQuery, selectedAccountId, selectedTagId, state.txTagMap) {
        state.transactions.filter { tx ->
            if (tx.status == TransactionStatus.IGNORED && activeFilter != LedgerFilter.PENDING) return@filter false
            val matchesFilter = when (activeFilter) {
                LedgerFilter.ALL -> tx.status != TransactionStatus.IGNORED
                LedgerFilter.EXPENSE -> tx.type == TransactionType.EXPENSE
                LedgerFilter.INCOME -> tx.type == TransactionType.INCOME
                LedgerFilter.TRANSFER -> tx.type == TransactionType.TRANSFER
                LedgerFilter.REFUND -> tx.type == TransactionType.REFUND
                LedgerFilter.PENDING -> tx.status == TransactionStatus.PENDING_REVIEW ||
                    tx.categoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED ||
                    tx.categoryId == SeedData.CAT_INCOME_UNCATEGORIZED
            }
            val matchesAccount = selectedAccountId == null ||
                tx.accountId == selectedAccountId ||
                tx.targetAccountId == selectedAccountId
            val matchesTag = selectedTagId == null ||
                selectedTagId in state.txTagMap[tx.id].orEmpty()
            val q = searchQuery.trim()
            val matchesSearch = q.isBlank() ||
                tx.title.contains(q, true) ||
                tx.userNote.contains(q, true) ||
                tx.autoNote.contains(q, true) ||
                tx.merchant?.contains(q, true) == true
            matchesFilter && matchesAccount && matchesTag && matchesSearch
        }
    }

    val dayFormat = remember { SimpleDateFormat("yyyy-MM-dd", Locale.CHINA) }
    val groupedByDay = remember(filtered) {
        filtered.groupBy { dayFormat.format(Date(it.occurredAt)) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            placeholder = { Text("搜索商户、备注、明细...") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Spacer(Modifier.height(8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(LedgerFilter.entries) { filter ->
                FilterChip(
                    selected = activeFilter == filter,
                    onClick = { activeFilter = filter },
                    label = { Text(filter.label) }
                )
            }
        }

        if (state.accounts.isNotEmpty() || state.tags.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = selectedAccountId == null && selectedTagId == null,
                        onClick = { selectedAccountId = null; selectedTagId = null },
                        label = { Text("全账户/全标签") }
                    )
                }
                items(state.accounts) { acc ->
                    FilterChip(
                        selected = selectedAccountId == acc.id,
                        onClick = { selectedAccountId = if (selectedAccountId == acc.id) null else acc.id },
                        label = { Text(acc.name) }
                    )
                }
                items(state.tags) { tag ->
                    FilterChip(
                        selected = selectedTagId == tag.id,
                        onClick = { selectedTagId = if (selectedTagId == tag.id) null else tag.id },
                        label = { Text("#${tag.name}") }
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val uncatExpenses = state.transactions.filter {
                it.status == TransactionStatus.BOOKED && it.categoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED
            }
            if (uncatExpenses.isNotEmpty()) {
                AssistChip(
                    onClick = { showBatchSheet = true },
                    leadingIcon = { Icon(Icons.Default.DoneAll, null) },
                    label = { Text("批量归类 (${uncatExpenses.size})") }
                )
            }
            AssistChip(
                onClick = {
                    mergeSelectMode = !mergeSelectMode
                    mergeSelectedIds = emptyList()
                },
                leadingIcon = { Icon(Icons.Default.CallMerge, null) },
                label = { Text(if (mergeSelectMode) "取消合并" else "手动合并两笔") }
            )
            if (mergeSelectMode && mergeSelectedIds.size == 2) {
                Button(onClick = {
                    onManualMerge(mergeSelectedIds[0], mergeSelectedIds[1])
                    mergeSelectMode = false
                    mergeSelectedIds = emptyList()
                }) {
                    Text("确认合并")
                }
            }
        }

        if (state.duplicateSuspects.isNotEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("检测到 ${state.duplicateSuspects.size} 组疑似重复账", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        Text("含同日银行无时分秒流水/相近时间同额", style = MaterialTheme.typography.bodySmall)
                    }
                    Button(onClick = { showDuplicateDialog = true }) {
                        Text("核对/合并")
                    }
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            groupedByDay.forEach { (_, dayTxs) ->
                val dayExpense = dayTxs.filter { it.type == TransactionType.EXPENSE && it.status == TransactionStatus.BOOKED }
                    .sumOf { it.baseAmountCents }
                val dayIncome = dayTxs.filter { it.type == TransactionType.INCOME && it.status == TransactionStatus.BOOKED }
                    .sumOf { it.baseAmountCents }

                item(key = "hdr_${dayTxs.first().id}") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = AmountFormatter.formatDateHeader(dayTxs.first().occurredAt),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (dayExpense > 0L) {
                                Text(
                                    text = "支 -${AmountFormatter.formatCentsPlain(dayExpense)}",
                                    style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                    color = colorForTransactionType(TransactionType.EXPENSE)
                                )
                            }
                            if (dayIncome > 0L) {
                                Text(
                                    text = "收 +${AmountFormatter.formatCentsPlain(dayIncome)}",
                                    style = tabularNumberStyle(MaterialTheme.typography.labelMedium),
                                    color = colorForTransactionType(TransactionType.INCOME)
                                )
                            }
                        }
                    }
                }

                items(dayTxs, key = { it.id }) { tx ->
                    val isSelected = tx.id in mergeSelectedIds
                    TransactionRowCard(
                        tx = tx,
                        accountName = accountMap[tx.accountId]?.name ?: "账户",
                        targetAccountName = tx.targetAccountId?.let { accountMap[it]?.name },
                        categoryName = tx.categoryId?.let { categoryMap[it]?.name },
                        tagNames = state.txTagMap[tx.id].orEmpty().mapNotNull { tagMap[it]?.name },
                        selected = isSelected,
                        onClick = {
                            if (mergeSelectMode) {
                                mergeSelectedIds = when {
                                    isSelected -> mergeSelectedIds - tx.id
                                    mergeSelectedIds.size < 2 -> mergeSelectedIds + tx.id
                                    else -> listOf(mergeSelectedIds[1], tx.id)
                                }
                            } else {
                                onOpenTransaction(tx)
                            }
                        }
                    )
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }

    if (showDuplicateDialog && state.duplicateSuspects.isNotEmpty()) {
        DuplicateReviewDialog(
            suspects = state.duplicateSuspects,
            accountMap = accountMap,
            onDismiss = { showDuplicateDialog = false },
            onMergeGroup = onMergeDuplicateGroup,
            onMergeAllHighConfidence = onMergeAllHighConfidenceDuplicates,
            onDismissPair = onDismissDuplicateGroup
        )
    }

    if (showBatchSheet) {
        val uncatExpenses = state.transactions.filter {
            it.status == TransactionStatus.BOOKED && it.categoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED
        }
        val expCats = state.categories.filter { it.type == TransactionType.EXPENSE && !it.isUncategorized }
        var chosenCatId by remember { mutableStateOf(expCats.firstOrNull()?.id.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showBatchSheet = false },
            title = { Text("一键批量归类 (${uncatExpenses.size} 笔待分类支出)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                        onBatchCategorize(uncatExpenses.map { it.id }, chosenCatId)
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
                    items(suspects, key = { it.pairKey }) { group ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = "${if (group.highConfidence) "【高置信】" else "【疑似】"}${group.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (group.highConfidence) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    "保留主记录：${group.primary.title}  ${AmountFormatter.formatSigned(group.primary.baseAmountCents, group.primary.type)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "  ${AmountFormatter.formatDateTimeShort(group.primary.occurredAt)} · ${accountMap[group.primary.accountId]?.name ?: "账户"} · ${group.primary.mergedSources}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "并入记录：${group.duplicate.title}  ${AmountFormatter.formatSigned(group.duplicate.baseAmountCents, group.duplicate.type)}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    "  ${AmountFormatter.formatDateTimeShort(group.duplicate.occurredAt)} · ${accountMap[group.duplicate.accountId]?.name ?: "账户"} · ${group.duplicate.mergedSources}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = { onMergeGroup(group) }, modifier = Modifier.weight(1f)) {
                                        Text("合并为一笔")
                                    }
                                    OutlinedButton(onClick = { onDismissPair(group.pairKey) }, modifier = Modifier.weight(1f)) {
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
    tx: TransactionEntity,
    state: MainUiState,
    loadRawEvents: suspend (String) -> List<RawEventEntity>,
    onDismiss: () -> Unit,
    onSave: (
        newType: TransactionType,
        newTitle: String,
        newCategoryId: String?,
        newAccountId: String,
        newTargetAccountId: String?,
        newUserNote: String,
        newTagIds: List<String>,
        learnMerchant: Boolean,
        newAmountCents: Long?
    ) -> Unit,
    onConfirmPending: () -> Unit,
    onSame: (String) -> Unit,
    onSplit: () -> Unit,
    onDelete: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedType by remember { mutableStateOf(tx.type) }
    var titleText by remember { mutableStateOf(tx.title) }
    var amountText by remember(tx.id) {
        mutableStateOf(
            if (tx.baseAmountCents > 0L) String.format(Locale.US, "%.2f", tx.baseAmountCents / 100.0) else ""
        )
    }
    val repay = tx.transferSubType == com.howmuch.app.domain.model.TransferSubType.CREDIT_CARD_REPAY
    val onlyCard = repay && tx.targetAccountId == null &&
        state.accounts.any { it.id == tx.accountId && it.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD }
    var selectedAccountId by remember { mutableStateOf(if (onlyCard || tx.reviewReason?.startsWith("资金账户") == true) "" else tx.accountId) }
    var selectedTargetAccountId by remember { mutableStateOf(if (onlyCard) tx.accountId else tx.targetAccountId) }
    var selectedCategoryId by remember { mutableStateOf(tx.categoryId) }
    var userNote by remember { mutableStateOf(tx.userNote) }
    var selectedTagIds by remember { mutableStateOf(state.txTagMap[tx.id].orEmpty().toSet()) }
    var learnMerchant by remember { mutableStateOf(true) }
    var rawEvents by remember { mutableStateOf<List<RawEventEntity>>(emptyList()) }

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

            if (tx.status == TransactionStatus.PENDING_REVIEW) {
                Surface(color = MaterialTheme.colorScheme.errorContainer, shape = MaterialTheme.shapes.small) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (isZeroPlaceholder) "此条来自微信无金额通知，请补填金额或导入微信账单自动核销"
                            else tx.reviewReason ?: "请核实这笔流水",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        if (!isZeroPlaceholder && tx.reviewReason == null) {
                            Button(onClick = { onConfirmPending(); onDismiss() }) { Text("确认入账") }
                        }
                    }
                }
            }

            tx.evidence.forEach { proof ->
                Text(listOfNotNull(proof.source, proof.channel, proof.merchant, proof.last4?.let { "尾号 $it" },
                    proof.order?.let { "单号 $it" }, if (proof.dateOnly) "仅日期" else AmountFormatter.formatDateTimeShort(proof.time),
                    AmountFormatter.formatCentsPlain(proof.amount)).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
            tx.candidateId?.let { id ->
                state.transactions.singleOrNull { it.id == id && it.status == TransactionStatus.BOOKED }?.let { candidate ->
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

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                OutlinedButton(onClick = { onDelete(); onDismiss() }) {
                    Icon(Icons.Default.Delete, null)
                    Spacer(Modifier.width(4.dp))
                    Text("删除")
                }
                Row {
                    OutlinedButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = resolvedAmountCents > 0L && selectedAccountId.isNotBlank() &&
                            (selectedType != TransactionType.TRANSFER || (!selectedTargetAccountId.isNullOrBlank() &&
                                selectedAccountId != selectedTargetAccountId && (!repay || state.accounts.any {
                                    it.id == selectedTargetAccountId && it.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD
                                }))),
                        onClick = {
                            onSave(
                                selectedType,
                                titleText,
                                selectedCategoryId,
                                selectedAccountId,
                                selectedTargetAccountId,
                                userNote,
                                selectedTagIds.toList(),
                                learnMerchant,
                                if (isZeroPlaceholder) resolvedAmountCents else null
                            )
                            onDismiss()
                        }
                    ) { Text(if (tx.status == TransactionStatus.PENDING_REVIEW) "单独入账" else "保存") }
                }
            }
        }
    }
}
