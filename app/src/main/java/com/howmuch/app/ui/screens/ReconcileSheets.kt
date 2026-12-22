package com.howmuch.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MergeType
import androidx.compose.material.icons.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.BatchMatch
import com.howmuch.app.domain.engine.BatchMergeReport
import com.howmuch.app.domain.engine.DuplicateDetector
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.MergeCaseKind
import com.howmuch.app.domain.engine.MergeExecutionResult
import com.howmuch.app.domain.engine.MergeImpactPreview
import com.howmuch.app.domain.engine.bookTime
import com.howmuch.app.domain.engine.formatAccountLabel
import com.howmuch.app.domain.engine.isFxBaseMismatchWith
import com.howmuch.app.domain.engine.mergeBlock
import com.howmuch.app.domain.engine.sameOriginalPayment
import com.howmuch.app.domain.engine.samePayment
import com.howmuch.app.domain.engine.statementPair
import com.howmuch.app.domain.engine.template
import com.howmuch.app.domain.engine.unknownAccount
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.domain.model.reviewDisplayText
import com.howmuch.app.ui.MainUiState
import com.howmuch.app.ui.MainViewModel
import com.howmuch.app.ui.components.MiniStatusPill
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

enum class PendingCenterTab(val label: String) {
    REVIEW("待核对"),
    DUPLICATES("疑似重复"),
    UNCATEGORIZED("待分类"),
    PLANS("计划与差额")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SingleDuplicateReconcileSheet(
    vm: MainViewModel,
    state: MainUiState,
    group: DuplicateSuspectGroup,
    lastOperationToken: String?,
    onDismiss: () -> Unit,
    onViewLedger: () -> Unit,
    onUndoLastOp: (String) -> Unit,
    onDismissPair: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val hide = state.hideAmounts
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }

    var chosen by remember(group.pairKey) { mutableStateOf(group.alternatives.size <= 1) }
    var selectedPrimary by remember(group.pairKey) { mutableStateOf(group.primary) }
    var secondConfirm by remember(group.pairKey) { mutableStateOf(false) }
    var submitting by remember(group.pairKey) { mutableStateOf(false) }
    var errorMessage by remember(group.pairKey) { mutableStateOf<String?>(null) }
    var receipt by remember(group.pairKey) { mutableStateOf<MergeExecutionResult?>(null) }

    val effectiveGroup = remember(group, selectedPrimary) {
        group.copy(
            primary = selectedPrimary,
            pairKey = DuplicateDetector.pairKeyFor(selectedPrimary.id, group.duplicate.id)
        )
    }

    val preview by produceState<MergeImpactPreview?>(
        initialValue = null,
        effectiveGroup.primary,
        effectiveGroup.duplicate,
        chosen,
        state.accounts,
        state.calibrationLogs
    ) {
        value = vm.previewMerge(effectiveGroup.primary, effectiveGroup.duplicate, chosen)
    }

    ModalBottomSheet(onDismissRequest = { if (!submitting) onDismiss() }, sheetState = sheetState) {
        val done = receipt
        if (done != null && done.succeeded) {
            MergeResultReceiptContent(
                result = done,
                remainingGroups = state.duplicateSuspects.size,
                remainingPending = state.pendingReviewCount,
                lastOperationToken = lastOperationToken,
                hideAmounts = hide,
                onViewLedger = {
                    onDismiss()
                    onViewLedger()
                },
                onUndo = { token ->
                    onUndoLastOp(token)
                    onDismiss()
                },
                onDone = onDismiss
            )
            return@ModalBottomSheet
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (preview?.caseKind == MergeCaseKind.BLOCKED) "这两笔不能合并"
                        else if (group.alternatives.size > 1) "请选择对应的流水"
                        else "核对这笔${effectiveGroup.duplicate.type.label}",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${effectiveGroup.duplicate.title} · ${maskMoney(AmountFormatter.formatSigned(effectiveGroup.duplicate.baseAmountCents, effectiveGroup.duplicate.type, effectiveGroup.duplicate.originalAmountCents, effectiveGroup.duplicate.originalCurrency), hide)}",
                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true),
                        color = colorForTransactionType(effectiveGroup.duplicate.type),
                        modifier = Modifier.maskedMoneySemantics(hide)
                    )
                }
                IconButton(enabled = !submitting, onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }

            Spacer(Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = maskEmbeddedMoney(effectiveGroup.reason, hide),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).maskedMoneySemantics(hide)
                    )
                }

                if (group.alternatives.size > 1) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "共找到 ${group.alternatives.size} 笔同额银行候选，请核实后手动选择（默认不预选）：",
                            style = MaterialTheme.typography.labelLarge
                        )
                        group.alternatives.forEachIndexed { idx, candidate ->
                            val isPicked = chosen && selectedPrimary.id == candidate.id
                            val balance = candidate.evidence.firstOrNull()?.reportedBalance
                            val acct = accountMap[candidate.accountId]?.let { formatAccountLabel(it) } ?: "未知账户"
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isPicked) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(
                                    width = if (isPicked) 1.5.dp else 1.dp,
                                    color = if (isPicked) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedPrimary = candidate
                                        chosen = true
                                        secondConfirm = false
                                        errorMessage = null
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "候选 ${idx + 1} · ${candidate.title}",
                                            style = MaterialTheme.typography.titleSmall
                                        )
                                        Text(
                                            text = "$acct · ${if (candidate.dateOnly) "仅日期" else AmountFormatter.formatDateTimeShort(candidate.occurredAt)}" +
                                                (balance?.let { " · 汇报余额 ${maskMoney(AmountFormatter.formatCentsPlain(it), hide)}" } ?: ""),
                                            style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.maskedMoneySemantics(hide && balance != null)
                                        )
                                    }
                                    MiniStatusPill(
                                        text = if (isPicked) "已选" else "选择",
                                        bg = if (isPicked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        fg = if (isPicked) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val sideBySide = maxWidth >= 360.dp
                    val leftCard: @Composable (Modifier) -> Unit = { mod ->
                        EvidenceCompareCard(
                            badge = "凭据一",
                            tx = effectiveGroup.primary,
                            account = accountMap[effectiveGroup.primary.accountId],
                            modifier = mod
                        )
                    }
                    val rightCard: @Composable (Modifier) -> Unit = { mod ->
                        EvidenceCompareCard(
                            badge = "凭据二",
                            tx = effectiveGroup.duplicate,
                            account = accountMap[effectiveGroup.duplicate.accountId],
                            modifier = mod
                        )
                    }
                    if (sideBySide) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            leftCard(Modifier.weight(1f))
                            rightCard(Modifier.weight(1f))
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            leftCard(Modifier.fillMaxWidth())
                            rightCard(Modifier.fillMaxWidth())
                        }
                    }
                }

                val currentPreview = preview
                if (currentPreview == null) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                } else {
                    MergeImpactCard(currentPreview, hide)
                }

                if (secondConfirm && preview != null) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = warningContainerColor(),
                        border = BorderStroke(1.dp, warningColor()),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = "请再次确认本次资金变动",
                                style = MaterialTheme.typography.titleSmall,
                                color = warningColor()
                            )
                            Text(
                                text = if (preview!!.caseKind == MergeCaseKind.D_REVERSAL_DUPLICATE) {
                                    "将冲回 1 笔重复支出并保留两份凭据，账面仅保留 1 笔有效分录。仅更新账本，不会向银行发起退款。"
                                } else {
                                    maskEmbeddedMoney(preview!!.explanation, hide)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.maskedMoneySemantics(hide)
                            )
                        }
                    }
                }

                errorMessage?.let { msg ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                Text(
                    text = "金额相同或时间接近仅作为线索；若实际消费了两次，请选「分开保留」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider()
            Spacer(Modifier.height(10.dp))

            val currentPreview = preview
            val canMerge = !submitting &&
                chosen &&
                currentPreview != null &&
                currentPreview.caseKind != MergeCaseKind.BLOCKED &&
                currentPreview.caseKind != MergeCaseKind.NEEDS_CHOICE

            val mainCtaText = when {
                submitting -> "正在写入账本..."
                secondConfirm && currentPreview?.caseKind == MergeCaseKind.D_REVERSAL_DUPLICATE -> "确认冲回并保留 1 笔"
                secondConfirm -> "确认执行合并"
                else -> currentPreview?.actionLabel(hide) ?: "计算影响中..."
            }

            Button(
                enabled = canMerge,
                onClick = {
                    val snap = currentPreview ?: return@Button
                    if (snap.requiresSecondConfirm && !secondConfirm) {
                        secondConfirm = true
                        return@Button
                    }
                    submitting = true
                    errorMessage = null
                    scope.launch {
                        val res = vm.mergeTransactionsWithResult(
                            primaryId = effectiveGroup.primary.id,
                            secondaryId = effectiveGroup.duplicate.id,
                            preview = snap
                        )
                        submitting = false
                        if (res.succeeded) {
                            receipt = res
                        } else {
                            errorMessage = res.message
                            secondConfirm = false
                        }
                    }
                },
                colors = if (secondConfirm && currentPreview?.caseKind == MergeCaseKind.D_REVERSAL_DUPLICATE) {
                    ButtonDefaults.buttonColors(
                        containerColor = warningColor(),
                        contentColor = MaterialTheme.colorScheme.surface
                    )
                } else ButtonDefaults.buttonColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            ) {
                Icon(Icons.Rounded.MergeType, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(mainCtaText)
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 14.dp, top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (secondConfirm) {
                    TextButton(
                        enabled = !submitting,
                        onClick = { secondConfirm = false },
                        modifier = Modifier.weight(1f)
                    ) { Text("返回核对") }
                } else {
                    TextButton(
                        enabled = !submitting && chosen,
                        onClick = {
                            onDismissPair(effectiveGroup.pairKey)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (group.alternatives.size > 1) "与这笔不同" else "分开保留")
                    }
                }
                TextButton(
                    enabled = !submitting,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                ) { Text("稍后处理") }
            }
        }
    }
}

@Composable
private fun EvidenceCompareCard(
    badge: String,
    tx: TransactionEntity,
    account: AccountEntity?,
    modifier: Modifier = Modifier
) {
    val isBank = tx.evidence.any { it.platform in setOf("CMB", "ICBC") }
    val acctText = if (tx.unknownAccount) "资金账户待定"
    else account?.let { formatAccountLabel(it) } ?: "未知账户"
    val timeText = if (tx.dateOnly) "${AmountFormatter.formatDateOnly(tx.occurredAt)} 仅日期"
    else AmountFormatter.formatDateTimeShort(tx.occurredAt)

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = if (isBank) Icons.Rounded.AccountBalance else Icons.Rounded.ReceiptLong,
                    contentDescription = null,
                    tint = if (isBank) colorForTransactionType(TransactionType.TRANSFER)
                    else colorForTransactionType(TransactionType.INCOME),
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "$badge · ${tx.mergedSources.ifBlank { "未知来源" }}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = tx.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = acctText,
                style = MaterialTheme.typography.bodySmall,
                color = if (tx.unknownAccount) warningColor() else MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = timeText,
                style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            tx.evidence.firstOrNull()?.order?.let { order ->
                Text(
                    text = "单号：$order",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            MiniStatusPill(
                text = if (tx.status == TransactionStatus.BOOKED) "已入账" else "待确认",
                bg = if (tx.status == TransactionStatus.BOOKED) MaterialTheme.colorScheme.primaryContainer
                else warningContainerColor(),
                fg = if (tx.status == TransactionStatus.BOOKED) MaterialTheme.colorScheme.onPrimaryContainer
                else warningColor()
            )
        }
    }
}

@Composable
private fun MergeImpactCard(preview: MergeImpactPreview, hideAmounts: Boolean) {
    val isWarn = preview.caseKind in setOf(
        MergeCaseKind.BLOCKED,
        MergeCaseKind.D_REVERSAL_DUPLICATE,
        MergeCaseKind.A_NEEDS_ACCOUNT,
        MergeCaseKind.NEEDS_CHOICE,
        MergeCaseKind.TRANSFER_PAIR
    )
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isWarn) warningContainerColor() else MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (isWarn) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = if (isWarn) warningColor() else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "操作前账面影响 · 已记 ${preview.bookedBefore} 笔 → 处理后 ${preview.bookedAfter} 笔",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (isWarn) warningColor() else MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            preview.affectedAccountName?.let { acct ->
                Text(
                    text = "影响账户：$acct",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isWarn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            if (preview.balanceBeforeCents != null && preview.balanceAfterCents != null) {
                val label = if (preview.isCreditCardBalance) "账面欠款" else "账面余额"
                Text(
                    text = "$label：${maskMoney(AmountFormatter.formatCentsPlain(preview.balanceBeforeCents), hideAmounts)} → ${maskMoney(AmountFormatter.formatCentsPlain(preview.balanceAfterCents), hideAmounts)}",
                    style = tabularNumberStyle(MaterialTheme.typography.titleLarge, bold = true),
                    color = if (isWarn) warningColor() else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.maskedMoneySemantics(hideAmounts)
                )
            } else if (preview.uncertaintyNote != null) {
                Text(
                    text = "暂不预估精确余额：${maskEmbeddedMoney(preview.uncertaintyNote, hideAmounts)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isWarn) warningColor() else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.maskedMoneySemantics(hideAmounts)
                )
            }
            Text(
                text = maskEmbeddedMoney(preview.explanation, hideAmounts),
                style = MaterialTheme.typography.bodySmall,
                color = if (isWarn) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.maskedMoneySemantics(hideAmounts)
            )
        }
    }
}

@Composable
private fun MergeResultReceiptContent(
    result: MergeExecutionResult,
    remainingGroups: Int,
    remainingPending: Int,
    lastOperationToken: String?,
    hideAmounts: Boolean,
    onViewLedger: () -> Unit,
    onUndo: (String) -> Unit,
    onDone: () -> Unit
) {
    val preview = result.preview
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = Icons.Rounded.CheckCircle,
            contentDescription = null,
            tint = colorForTransactionType(TransactionType.INCOME),
            modifier = Modifier.size(48.dp)
        )
        Text(
            text = when (preview?.caseKind) {
                MergeCaseKind.D_REVERSAL_DUPLICATE -> "已冲回重复支出"
                MergeCaseKind.C_SUPPLEMENT_ONLY -> "已补充凭据"
                MergeCaseKind.A_NEEDS_ACCOUNT -> "凭据已合并（仍待选账户）"
                else -> "合并完成"
            },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = maskEmbeddedMoney(result.message, hideAmounts),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.maskedMoneySemantics(hideAmounts)
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (preview?.balanceBeforeCents != null && preview.balanceAfterCents != null) {
                    ReceiptRow(
                        "操作前 · ${preview.affectedAccountName ?: "账户"}",
                        maskMoney(AmountFormatter.formatCentsPlain(preview.balanceBeforeCents), hideAmounts),
                        hideSemantics = hideAmounts
                    )
                    ReceiptRow(
                        "操作后 · ${preview.affectedAccountName ?: "账户"}",
                        maskMoney(AmountFormatter.formatCentsPlain(preview.balanceAfterCents), hideAmounts),
                        hideSemantics = hideAmounts
                    )
                }
                if (preview != null) {
                    ReceiptRow("有效分录变化", "${preview.bookedBefore} 笔 → ${preview.bookedAfter} 笔")
                }
                ReceiptRow("剩余疑似重复", "$remainingGroups 组")
                ReceiptRow("全部历史待确认", "$remainingPending 笔")
            }
        }
        Button(onClick = onViewLedger, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("查看流水")
        }
        if (lastOperationToken != null) {
            OutlinedButton(onClick = { onUndo(lastOperationToken) }, modifier = Modifier.fillMaxWidth()) {
                Text("撤销本次操作")
            }
        }
        TextButton(onClick = onDone, modifier = Modifier.padding(bottom = 12.dp)) { Text("完成") }
    }
}

@Composable
private fun ReceiptRow(label: String, value: String, hideSemantics: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = tabularNumberStyle(MaterialTheme.typography.bodySmall, bold = true),
            modifier = Modifier.maskedMoneySemantics(hideSemantics)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PendingCenterSheet(
    vm: MainViewModel,
    state: MainUiState,
    plans: List<Schedule>,
    initialTab: PendingCenterTab,
    onDismiss: () -> Unit,
    onOpenTransaction: (TransactionEntity) -> Unit,
    onOpenDuplicateGroup: (DuplicateSuspectGroup) -> Unit,
    onResolveCalibrationLog: (BalanceCalibrationLogEntity) -> Unit,
    onBatchCategorize: (List<String>, String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val hide = state.hideAmounts
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }
    var confirmingId by remember { mutableStateOf<String?>(null) }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }

    val uncatIds = remember { listOf(SeedData.CAT_EXPENSE_UNCATEGORIZED, SeedData.CAT_INCOME_UNCATEGORIZED) }
    var grouped by remember { mutableStateOf(false) }
    var pageLimit by remember(activeTab,state.revision) { mutableIntStateOf(100) }
    var pageRows by remember(activeTab,state.revision) { mutableStateOf<List<TransactionEntity>?>(null) }
    androidx.compose.runtime.LaunchedEffect(activeTab,state.revision,pageLimit,grouped) {
        if(grouped && activeTab==PendingCenterTab.UNCATEGORIZED || pageRows?.size==pageLimit) return@LaunchedEffect
        val before = pageRows.orEmpty()
        val last = before.lastOrNull()
        val next = when (activeTab) {
            PendingCenterTab.REVIEW -> if (last==null) vm.timeline.pendingReviewList(100)
                else vm.timeline.nextPending(last.occurredAt,last.id)
            PendingCenterTab.UNCATEGORIZED -> if(last==null) vm.timeline.unclassifiedList(uncatIds,100)
                else vm.timeline.nextUnclassified(uncatIds,last.occurredAt,last.id)
            else -> return@LaunchedEffect
        }
        pageRows = before + next
    }
    val unresolvedLogs = remember(state.calibrationLogs) { state.calibrationLogs.filter { !it.resolved } }

    var pickAccountForTx by remember { mutableStateOf<TransactionEntity?>(null) }
    var batchReport by remember { mutableStateOf<BatchMergeReport?>(null) }
    var preview by remember { mutableStateOf<List<Pair<DuplicateSuspectGroup,BatchMatch>>>(emptyList()) }
    var processing by remember { mutableStateOf(false) }
    val options by produceState<List<Pair<DuplicateSuspectGroup,BatchMatch>>>(emptyList(),activeTab,state.revision,state.duplicateSuspects) {
        value = if(activeTab==PendingCenterTab.DUPLICATES) vm.batchOptions(state.duplicateSuspects) else emptyList()
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("待处理中心", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        text = "各队列分别计数（同一笔可能同时待确认与疑似重复）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, contentDescription = "关闭") }
            }

            Spacer(Modifier.height(8.dp))

            val counts = mapOf(
                PendingCenterTab.REVIEW to state.pendingReviewCount,
                PendingCenterTab.DUPLICATES to state.duplicateSuspects.size,
                PendingCenterTab.UNCATEGORIZED to state.pendingUncategorizedCount,
                PendingCenterTab.PLANS to (plans.size + unresolvedLogs.size)
            )
            val tabLabels = mapOf(
                PendingCenterTab.REVIEW to "待确认",
                PendingCenterTab.DUPLICATES to "疑似重复",
                PendingCenterTab.UNCATEGORIZED to "待分类",
                PendingCenterTab.PLANS to "计划与差额"
            )
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(PendingCenterTab.entries) { tab ->
                    val cnt = counts[tab] ?: 0
                    val base = tabLabels[tab] ?: tab.label
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = {
                            Text(
                                text = if (cnt > 0) "$base $cnt" else base,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyColumn(
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (activeTab) {
                    PendingCenterTab.REVIEW -> {
                        val loaded = pageRows
                        if (loaded == null) {
                            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                        } else if (loaded.isEmpty()) {
                            item { EmptyQueueCard("全部历史待确认队列已清空") }
                        } else {
                            items(loaded, key = { it.id }) { tx ->
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(tx.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                            Text(
                                                if (tx.baseAmountCents == 0L) "待补金额" else maskMoney(AmountFormatter.formatSigned(tx.baseAmountCents, tx.type), hide),
                                                style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true),
                                                color = if (tx.baseAmountCents == 0L) warningColor() else colorForTransactionType(tx.type),
                                                modifier = Modifier.maskedMoneySemantics(hide && tx.baseAmountCents > 0L)
                                            )
                                        }
                                        val acctText = if (tx.unknownAccount) "资金账户待定" else accountMap[tx.accountId]?.let { formatAccountLabel(it) } ?: "未知账户"
                                        Text(
                                            "$acctText · ${if (tx.dateOnly) AmountFormatter.formatDateOnly(tx.occurredAt) else AmountFormatter.formatDateTimeShort(tx.occurredAt)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        tx.reviewDisplayText?.let { reason ->
                                            Text(reason, style = MaterialTheme.typography.bodySmall, color = warningColor())
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.End,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            TextButton(onClick = { onDismiss(); onOpenTransaction(tx) }) {
                                                Text(if (tx.baseAmountCents == 0L) "去补填金额" else "查看详情")
                                            }
                                            if (tx.unknownAccount && tx.baseAmountCents > 0L && tx.type != TransactionType.TRANSFER) {
                                                Button(onClick = { pickAccountForTx = tx }) {
                                                    Text("选择账户并入账")
                                                }
                                            } else if (tx.baseAmountCents > 0L && !tx.hasReviewReason) {
                                                Button(
                                                    enabled = confirmingId == null && !processing,
                                                    onClick = {
                                                        if (confirmingId != null || processing) return@Button
                                                        confirmingId = tx.id
                                                        scope.launch {
                                                            val res = try {
                                                                vm.confirmPendingTransactionChecked(tx.id, tx.syncVersion)
                                                            } finally {
                                                                confirmingId = null
                                                            }
                                                            Toast.makeText(context, res.message, Toast.LENGTH_LONG).show()
                                                        }
                                                    }
                                                ) { Text(if (confirmingId == tx.id) "入账中..." else "确认入账") }
                                            }
                                        }
                                    }
                                }
                            }
                            if (loaded.size < state.pendingReviewCount) {
                                item {
                                    OutlinedButton(
                                        onClick = { pageLimit = loaded.size + 100 },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("加载更多（已显示 ${loaded.size} / 共 ${state.pendingReviewCount} 笔）")
                                    }
                                }
                            }
                        }
                    }

                    PendingCenterTab.DUPLICATES -> {
                        if (options.isNotEmpty()) item {
                            Button(onClick = { preview=options }, enabled=!processing,
                                modifier=Modifier.fillMaxWidth()) {
                                Text("预览可补充凭据的组合 ("+options.size+" 组)")
                            }
                        }
                        batchReport?.let { rep ->
                            item {
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "批量核对结果：${rep.summary}（涉及双方已入账冲回/冲突/多候选的已自动跳过，需逐组核对）",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                        }
                        if (state.duplicateSuspects.isEmpty()) {
                            item { EmptyQueueCard("暂无疑似重复账目") }
                        } else {
                            items(state.duplicateSuspects, key = { it.pairKey }) { group ->
                                val block = mergeBlock(group.primary, group.duplicate)
                                val bookedCnt = listOf(group.primary, group.duplicate).count { it.status == TransactionStatus.BOOKED }
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenDuplicateGroup(group) }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            MiniStatusPill(
                                                text = when {
                                                    block != null -> "存在冲突"
                                                    group.alternatives.size > 1 -> "多候选 (${group.alternatives.size})"
                                                    bookedCnt == 2 -> "需核对冲回"
                                                    group.highConfidence -> "高置信疑似"
                                                    else -> "疑似重复"
                                                },
                                                bg = if (block != null || bookedCnt == 2) warningContainerColor()
                                                else MaterialTheme.colorScheme.primaryContainer,
                                                fg = if (block != null || bookedCnt == 2) warningColor()
                                                else MaterialTheme.colorScheme.onPrimaryContainer
                                            )
                                            Text(
                                                maskMoney(AmountFormatter.formatSigned(group.duplicate.baseAmountCents, group.duplicate.type), hide),
                                                style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true),
                                                color = colorForTransactionType(group.duplicate.type),
                                                modifier = Modifier.maskedMoneySemantics(hide)
                                            )
                                        }
                                        Text(group.duplicate.title, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            text = maskEmbeddedMoney(group.reason, hide),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.maskedMoneySemantics(hide)
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(onClick = { onOpenDuplicateGroup(group) }) {
                                                Text("查看凭据与余额影响")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    PendingCenterTab.UNCATEGORIZED -> {
                        item { TextButton(onClick={ grouped=!grouped }) { Text(if(grouped) "按时间查看" else "按商户批量归类") } }
                        val loaded = pageRows
                        if(grouped) {
                            item { com.howmuch.app.ui.MerchantTools(state,vm,false) }
                        } else if (loaded == null) {
                            item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
                        } else if (loaded.isEmpty()) {
                            item { EmptyQueueCard("已入账流水均已完成分类") }
                        } else {
                            items(loaded, key = { it.id }) { tx ->
                                val targetCatType = if (tx.type == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
                                val cats = state.categories.filter { it.type == targetCatType && !it.isUncategorized }
                                val acctText = if (tx.unknownAccount) "资金账户待定" else accountMap[tx.accountId]?.let { formatAccountLabel(it) } ?: "未知账户"
                                var expanded by remember(tx.id) { mutableStateOf(false) }
                                val shownCats = if (expanded) cats else cats.take(6)
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onDismiss(); onOpenTransaction(tx) }
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.Top
                                        ) {
                                            Text(tx.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                maskMoney(AmountFormatter.formatSigned(tx.baseAmountCents, tx.type), hide),
                                                style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true),
                                                color = colorForTransactionType(tx.type),
                                                modifier = Modifier.maskedMoneySemantics(hide)
                                            )
                                        }
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                "$acctText · ${if (tx.dateOnly) AmountFormatter.formatDateOnly(tx.occurredAt) else AmountFormatter.formatDateTimeShort(tx.occurredAt)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(onClick = { onDismiss(); onOpenTransaction(tx) }) {
                                                Text("详情")
                                            }
                                        }
                                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            shownCats.forEach { cat ->
                                                val cColor = parseCategoryColor(cat.colorHex, colorForTransactionType(tx.type))
                                                FilterChip(
                                                    selected = false,
                                                    onClick = { onBatchCategorize(listOf(tx.id), cat.id) },
                                                    leadingIcon = {
                                                        Icon(
                                                            imageVector = iconForCategoryKey(cat.iconKey, tx.type),
                                                            contentDescription = null,
                                                            tint = cColor,
                                                            modifier = Modifier.size(16.dp)
                                                        )
                                                    },
                                                    label = { Text(cat.name) }
                                                )
                                            }
                                            if (cats.size > 6) {
                                                AssistChip(
                                                    onClick = { expanded = !expanded },
                                                    label = { Text(if (expanded) "收起" else "展开全部 (${cats.size})") }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (loaded.size < state.pendingUncategorizedCount) {
                                item {
                                    OutlinedButton(
                                        onClick = { pageLimit = loaded.size + 100 },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("加载更多（已显示 ${loaded.size} / 共 ${state.pendingUncategorizedCount} 笔）")
                                    }
                                }
                            }
                        }
                    }

                    PendingCenterTab.PLANS -> {
                        if (plans.isEmpty() && unresolvedLogs.isEmpty()) {
                            item { EmptyQueueCard("暂无到期计划或未解释余额差额") }
                        }
                        items(plans, key = { "plan_" + it.id }) { plan ->
                            PlanPendingItem(vm = vm, state = state, plan = plan)
                        }
                        items(unresolvedLogs, key = { "cal_" + it.id }) { log ->
                            val diffText = java.math.BigDecimal.valueOf(log.unexplainedCents ?: log.deltaCents, 2).toPlainString() + " 元"
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("未解释余额差额", style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            if (hide) "已自动校准余额（金额已隐藏）\n差额 ${maskMoney(diffText, true)}"
                                            else "${log.note}\n差额 $diffText",
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.maskedMoneySemantics(hide)
                                        )
                                    }
                                    TextButton(onClick = { onResolveCalibrationLog(log) }) { Text("已知晓") }
                                }
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }

    pickAccountForTx?.let { tx ->
        val candidates = state.accounts.filter { !it.isArchived }
        var selectedAccId by remember(tx.id) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pickAccountForTx = null },
            title = { Text("选择实际账户并入账") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${tx.title} · ${maskMoney(AmountFormatter.formatSigned(tx.baseAmountCents, tx.type), hide)}\n不会默认记入现金账户，请确认实际扣/收款账户。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.maskedMoneySemantics(hide)
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        candidates.forEach { acc ->
                            FilterChip(
                                selected = selectedAccId == acc.id,
                                onClick = { selectedAccId = acc.id },
                                label = { Text(formatAccountLabel(acc)) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = selectedAccId.isNotBlank(),
                    onClick = {
                        val targetId = selectedAccId
                        pickAccountForTx = null
                        scope.launch {
                            val ok = vm.confirmPendingWithAccount(tx.id, targetId)
                            Toast.makeText(
                                context,
                                if (ok) "已选择账户并入账" else "入账失败，账本已变动请刷新核对",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                ) { Text("确认入账") }
            },
            dismissButton = {
                TextButton(onClick = { pickAccountForTx = null }) { Text("取消") }
            }
        )
    }

    if (preview.isNotEmpty()) {
        var selected by remember(preview) { mutableStateOf(preview.filter { it.second==BatchMatch.ORDER }.map { it.first.pairKey }.toSet()) }
        AlertDialog(onDismissRequest={ preview=emptyList() },
            title={ Text("已选 "+selected.size+" 组 · 余额不变") },
            text={ LazyColumn(Modifier.heightIn(max=420.dp)) {
                items(preview) { (g,tier) ->
                    val checked=g.pairKey in selected
                    Column(Modifier.fillMaxWidth().clickable {
                        selected=if(checked) selected-g.pairKey else selected+g.pairKey
                    }.padding(vertical=8.dp)) {
                        Text((if(checked) "☑ " else "☐ ")+(if(tier==BatchMatch.ORDER) "同平台交易号" else "同卡跨渠道 · 请核对"))
                        listOf(g.primary,g.duplicate).forEach { tx ->
                            val time=java.time.Instant.ofEpochMilli(tx.occurredAt).atZone(java.time.ZoneId.of("Asia/Shanghai"))
                                .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss"))
                            Text((if(tx.status==TransactionStatus.BOOKED) "保留 " else "补充 ")+time+" · "+tx.mergedSources+
                                " · "+(tx.merchant?:tx.title)+" · "+maskMoney(AmountFormatter.formatSigned(tx.baseAmountCents,tx.type), hide)+
                                " · "+accountMap[tx.accountId]?.let { formatAccountLabel(it) },
                                style=MaterialTheme.typography.bodySmall,
                                modifier=Modifier.maskedMoneySemantics(hide))
                        }
                    }
                    HorizontalDivider()
                }
            } },
            confirmButton={ Button(enabled=selected.isNotEmpty() && !processing,onClick={
                val chosen=preview.filter { it.first.pairKey in selected }
                preview=emptyList()
                processing=true
                scope.launch {
                    try {
                        val result=vm.supplement(chosen)
                        batchReport=result
                        Toast.makeText(context,result.summary,Toast.LENGTH_LONG).show()
                    } finally { processing=false }
                }
            }) { Text("确认补充") } },
            dismissButton={ TextButton(onClick={ preview=emptyList() }) { Text("取消") } })
    }
}

@Composable
private fun PlanPendingItem(vm: MainViewModel, state: MainUiState, plan: Schedule) {
    val draft = plan.template()
    val hide = state.hideAmounts
    val rejectedSet = remember(plan.rejected) { plan.rejected.split(",").filter { it.isNotBlank() }.toSet() }
    var entire by remember(plan.id) { mutableStateOf(false) }
    var pendingFxResolve by remember(plan.id) { mutableStateOf<Pair<TransactionEntity, TransactionEntity?>?>(null) }
    val matches by produceState<List<TransactionEntity>?>(null, plan, state.revision, entire) {
        value = null
        value = vm.suggestions(plan, entire)
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(draft.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Text(
                    maskMoney(AmountFormatter.formatCentsPlain(draft.originalAmountCents, draft.originalCurrency), hide),
                    style = tabularNumberStyle(MaterialTheme.typography.titleSmall, bold = true),
                    modifier = Modifier.maskedMoneySemantics(hide)
                )
            }
            Text(
                (if (draft.bookTime().future()) "待发生 · " else "已到期 · ") + draft.bookTime().display() +
                    " · " + (state.accounts.find { it.id == draft.accountId }?.let { formatAccountLabel(it) } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = if (draft.bookTime().future()) MaterialTheme.colorScheme.onSurfaceVariant else warningColor()
            )
            if (matches == null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            matches.orEmpty().forEach { row ->
                val fxMismatch = draft.isFxBaseMismatchWith(row)
                val pair = state.duplicateSuspects.singleOrNull { group ->
                    group.primary.id == row.id &&
                        group.alternatives.size <= 1 &&
                        group.duplicate.id !in rejectedSet &&
                        (group.duplicate.unknownAccount || draft.sameOriginalPayment(group.duplicate)) &&
                        mergeBlock(row, group.duplicate) == null
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "${row.title} · ${row.bookTime().display()}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            if (fxMismatch) {
                                pendingFxResolve = row to null
                            } else {
                                vm.resolve(plan, row)
                            }
                        }) {
                            Text(if (row.status == TransactionStatus.BOOKED) "关联已有" else "核对并入账")
                        }
                        TextButton(onClick = { vm.resolve(plan, row, "reject") }) { Text("不匹配") }
                    }
                    if (fxMismatch) {
                        val diff = row.baseAmountCents - draft.baseAmountCents
                        val diffSign = if (diff >= 0) "+" else "−"
                        val absDiff = kotlin.math.abs(diff)
                        Text(
                            "外币折算差额 · 原币 ${maskMoney(AmountFormatter.formatCentsPlain(row.originalAmountCents, row.originalCurrency), hide)}" +
                                " · 计划基币 ${maskMoney(AmountFormatter.formatCentsPlain(draft.baseAmountCents), hide)}" +
                                " · 流水基币 ${maskMoney(AmountFormatter.formatCentsPlain(row.baseAmountCents), hide)}" +
                                " · 差额 ${maskMoney("$diffSign${AmountFormatter.formatCentsPlain(absDiff)}", hide)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = warningColor(),
                            modifier = Modifier.maskedMoneySemantics(hide)
                        )
                    }
                    if (pair != null) {
                        val pairFxMismatch = fxMismatch || draft.isFxBaseMismatchWith(pair.duplicate)
                        Text(
                            "另一来源 · ${pair.duplicate.title} · ${pair.duplicate.bookTime().display()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        TextButton(onClick = {
                            if (pairFxMismatch) {
                                pendingFxResolve = row to pair.duplicate
                            } else {
                                vm.resolve(
                                    plan,
                                    row,
                                    companion = pair.duplicate,
                                    expectedCandidateIds = matches.orEmpty().map { it.id }
                                )
                            }
                        }) {
                            Text("同一笔，合并并完成计划")
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { entire = !entire }) {
                    Text(if (entire) "回到前后两天" else "查全部历史")
                }
                if (!entire && !draft.bookTime().future() && matches?.isEmpty() == true) {
                    TextButton(onClick = { vm.resolve(plan, action = "book") }) { Text("无匹配，补记本期") }
                }
                if (plan.reminded) {
                    TextButton(onClick = { vm.resolve(plan, action = "enable") }) { Text("恢复提醒") }
                }
                if(plan.seriesId==null) TextButton(onClick = { vm.resolve(plan, action = "cancel") }) { Text("取消计划") }
            }
            RecurrenceControls(vm, plan, hide)
        }
    }

    pendingFxResolve?.let { (row, companion) ->
        val fxTarget = if (draft.isFxBaseMismatchWith(row)) row else companion ?: row
        val diff = fxTarget.baseAmountCents - draft.baseAmountCents
        val diffSign = if (diff >= 0) "+" else "−"
        val absDiff = kotlin.math.abs(diff)
        AlertDialog(
            onDismissRequest = { pendingFxResolve = null },
            title = { Text("确认外币折算差额") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "原币金额一致：${maskMoney(AmountFormatter.formatCentsPlain(fxTarget.originalAmountCents, fxTarget.originalCurrency), hide)}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.maskedMoneySemantics(hide)
                    )
                    Text(
                        "计划基币金额：${maskMoney(AmountFormatter.formatCentsPlain(draft.baseAmountCents), hide)}\n" +
                            "流水基币金额：${maskMoney(AmountFormatter.formatCentsPlain(fxTarget.baseAmountCents), hide)}\n" +
                            "差额：${maskMoney("$diffSign${AmountFormatter.formatCentsPlain(absDiff)}", hide)}",
                        style = tabularNumberStyle(MaterialTheme.typography.bodySmall),
                        modifier = Modifier.maskedMoneySemantics(hide)
                    )
                    Text(
                        "确认后仅建立计划关联，不会重算汇率或改动账户余额。",
                        style = MaterialTheme.typography.bodySmall,
                        color = warningColor()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    pendingFxResolve = null
                    vm.resolve(
                        plan,
                        row,
                        companion = companion,
                        allowFxDifference = true,
                        expectedCandidateIds = if (companion != null) matches.orEmpty().map { it.id } else null
                    )
                }) { Text("核对汇率差额后关联") }
            },
            dismissButton = {
                TextButton(onClick = { pendingFxResolve = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun EmptyQueueCard(text: String) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(20.dp)
        )
    }
}
