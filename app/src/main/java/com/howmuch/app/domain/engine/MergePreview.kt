package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType

enum class MergeCaseKind {
    BLOCKED,
    NEEDS_CHOICE,
    A_NEEDS_ACCOUNT,
    B_BOOK_ONCE,
    C_SUPPLEMENT_ONLY,
    D_REVERSAL_DUPLICATE,
    TRANSFER_PAIR
}

data class MergeImpactPreview(
    val caseKind: MergeCaseKind,
    val blockedReason: String? = null,
    val bookedBefore: Int = 0,
    val bookedAfter: Int = 0,
    val affectedAccountId: String? = null,
    val affectedAccountName: String? = null,
    val balanceBeforeCents: Long? = null,
    val balanceAfterCents: Long? = null,
    val isCreditCardBalance: Boolean = false,
    val uncertaintyNote: String? = null,
    val primaryButtonLabel: String,
    val requiresSecondConfirm: Boolean = false,
    val explanation: String
) {
    fun actionLabel(hideAmounts: Boolean): String =
        if (hideAmounts && caseKind == MergeCaseKind.B_BOOK_ONCE) "合并并入账" else primaryButtonLabel
}

data class MergeExecutionResult(
    val succeeded: Boolean,
    val merged: TransactionEntity? = null,
    val message: String,
    val preview: MergeImpactPreview? = null
)

data class BatchMergeReport(
    val mergedCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val summary: String
)

/**
 * Pure read-only preview of merging two transactions, sharing [mergeBlock] and
 * [DeduplicationFusionEngine.mergeTransactionsManually]'s swap semantics so UI and
 * engine never disagree. Balance deltas are shown ONLY when reliably known.
 */
fun computeMergePreview(
    primary: TransactionEntity,
    duplicate: TransactionEntity,
    chosen: Boolean,
    accounts: List<AccountEntity>,
    calibrationLogs: List<BalanceCalibrationLogEntity> = emptyList(),
    primaryHasRelated: Boolean = false,
    duplicateHasRelated: Boolean = false
): MergeImpactPreview {
    val accountMap = accounts.associateBy { it.id }
    val bookedBefore = listOf(primary, duplicate).count { it.status == TransactionStatus.BOOKED }

    val block = mergeBlock(primary, duplicate)
    if (block != null) {
        return MergeImpactPreview(
            caseKind = MergeCaseKind.BLOCKED,
            blockedReason = block,
            bookedBefore = bookedBefore,
            bookedAfter = bookedBefore,
            primaryButtonLabel = "无法合并",
            requiresSecondConfirm = false,
            explanation = "已阻止合并：$block。两笔记录将保持独立，账面余额不变。"
        )
    }

    if (!chosen) {
        return MergeImpactPreview(
            caseKind = MergeCaseKind.NEEDS_CHOICE,
            bookedBefore = bookedBefore,
            bookedAfter = bookedBefore,
            primaryButtonLabel = "请先选择对应流水",
            requiresSecondConfirm = false,
            explanation = "存在多条同额候选流水，请先核实时间与银行信息并指定对应的一笔；未选择前不执行合并。"
        )
    }

    val swap = (primary.status != TransactionStatus.BOOKED && duplicate.status == TransactionStatus.BOOKED) ||
        (primary.unknownAccount && !duplicate.unknownAccount)
    val keep = if (swap) duplicate else primary
    val drop = if (swap) primary else duplicate

    if (statementPair(keep, drop) || statementPair(drop, keep)) {
        val transfer = if (statementPair(keep, drop)) drop else keep
        val bank = if (statementPair(keep, drop)) keep else drop
        val hasRelated = primaryHasRelated || duplicateHasRelated
        val uncertainty = when {
            hasRelated -> "涉及关联记录，请核对双方流水后再确认。"
            bank.coverage != null || transfer.coverage != null -> "涉及历史余额覆盖标记，合并后请复核账户余额。"
            bank.userNote.isNotBlank() -> "原银行记录含个人备注，合并时将被保护并阻止自动替换。"
            else -> null
        }
        val acctName = accountMap[bank.accountId]?.let { formatAccountLabel(it) } ?: "对应账户"
        return MergeImpactPreview(
            caseKind = MergeCaseKind.TRANSFER_PAIR,
            bookedBefore = bookedBefore,
            bookedAfter = 1,
            affectedAccountId = bank.accountId,
            affectedAccountName = acctName,
            uncertaintyNote = uncertainty ?: "银行侧只记一次，并补齐另一侧账户变动，请核对转账双方。",
            primaryButtonLabel = "合并并补齐双方",
            requiresSecondConfirm = true,
            explanation = "将保留银行侧资金变动，同时补记钱包侧对应流水。仅更新账本，不会向银行发起交易。"
        )
    }

    val bothUnknown = keep.unknownAccount && drop.unknownAccount
    val keepAccount = if (!keep.unknownAccount) accountMap[keep.accountId] else null
    val acctLabel = keepAccount?.let { formatAccountLabel(it) }

    if (bothUnknown || keepAccount == null) {
        return MergeImpactPreview(
            caseKind = MergeCaseKind.A_NEEDS_ACCOUNT,
            bookedBefore = bookedBefore,
            bookedAfter = 0,
            affectedAccountId = null,
            affectedAccountName = "账户待定",
            primaryButtonLabel = "仅合并凭据",
            requiresSecondConfirm = false,
            explanation = "两份凭据合并为 1 笔待确认记录，仍需选择实际扣款/收款账户；当前不写入分录，所有账户余额不变。"
        )
    }

    val isForeign = !keep.originalCurrency.equals("CNY", ignoreCase = true)
    val hasCalibrationOverlap = calibrationLogs.any { log ->
        log.accountId == keepAccount.id && (log.occurredAt >= keep.occurredAt || log.occurredAt >= drop.occurredAt)
    }
    val hasFee = (keep.evidence + drop.evidence).any { (it.feeCents ?: 0L) > 0L }
    val hasCoverage = keep.coverage != null || drop.coverage != null
    val uncertaintyReason: String? = when {
        primaryHasRelated || duplicateHasRelated -> "存在关联退款/原单，请核对实际净额后再确认。"
        isForeign -> "包含外币（${keep.originalCurrency}）折算金额，暂不预估精确人民币余额。"
        hasCalibrationOverlap -> "该账户在此时间后存在余额校准记录，合并将重算未解释差额。"
        hasCoverage -> "记录含历史覆盖标记（coverage），请结合校准日志核对余额。"
        hasFee -> "包含提现或交易手续费线索，请以账单明细为准。"
        else -> null
    }

    val effectDelta = if (keep.type == TransactionType.EXPENSE) -keep.baseAmountCents else keep.baseAmountCents
    val currentDisplayBalance = if (keepAccount.type == AccountType.CREDIT_CARD) keepAccount.creditUsedCents else keepAccount.balanceCents
    val canShowExactBalance = uncertaintyReason == null

    fun afterBalance(deltaToApply: Long): Long {
        return if (keepAccount.type == AccountType.CREDIT_CARD) {
            currentDisplayBalance - deltaToApply
        } else {
            currentDisplayBalance + deltaToApply
        }
    }

    return when (bookedBefore) {
        0 -> MergeImpactPreview(
            caseKind = MergeCaseKind.B_BOOK_ONCE,
            bookedBefore = 0,
            bookedAfter = 1,
            affectedAccountId = keepAccount.id,
            affectedAccountName = acctLabel,
            balanceBeforeCents = if (canShowExactBalance) currentDisplayBalance else null,
            balanceAfterCents = if (canShowExactBalance) afterBalance(effectDelta) else null,
            isCreditCardBalance = keepAccount.type == AccountType.CREDIT_CARD,
            uncertaintyNote = uncertaintyReason,
            primaryButtonLabel = "合并并入账 ${AmountFormatter.formatCentsPlain(keep.baseAmountCents, keep.originalCurrency)}",
            requiresSecondConfirm = false,
            explanation = "当前两份凭据均未入账。合并后仅记 1 笔${keep.type.label}（保留两份凭据），仅更新账本，不会向银行发起交易。"
        )
        1 -> MergeImpactPreview(
            caseKind = MergeCaseKind.C_SUPPLEMENT_ONLY,
            bookedBefore = 1,
            bookedAfter = 1,
            affectedAccountId = keepAccount.id,
            affectedAccountName = acctLabel,
            balanceBeforeCents = if (canShowExactBalance) currentDisplayBalance else null,
            balanceAfterCents = if (canShowExactBalance) currentDisplayBalance else null,
            isCreditCardBalance = keepAccount.type == AccountType.CREDIT_CARD,
            uncertaintyNote = uncertaintyReason,
            primaryButtonLabel = "仅补充凭据，余额不变",
            requiresSecondConfirm = false,
            explanation = "保留已入账的 1 笔记录，将另一份凭据合并进来，不会重复扣账或改变余额。"
        )
        else -> {
            // Reversing the dropped duplicate removes one effectDelta from the ledger.
            val reversalDelta = -effectDelta
            MergeImpactPreview(
                caseKind = MergeCaseKind.D_REVERSAL_DUPLICATE,
                bookedBefore = 2,
                bookedAfter = 1,
                affectedAccountId = keepAccount.id,
                affectedAccountName = acctLabel,
                balanceBeforeCents = if (canShowExactBalance) currentDisplayBalance else null,
                balanceAfterCents = if (canShowExactBalance) afterBalance(reversalDelta) else null,
                isCreditCardBalance = keepAccount.type == AccountType.CREDIT_CARD,
                uncertaintyNote = uncertaintyReason,
                primaryButtonLabel = "核对冲回金额",
                requiresSecondConfirm = true,
                explanation = "两条均已入账。确认同笔后将冲回 1 笔重复分录并保留两份凭据；仅更新账本，不会向银行发起退款。"
            )
        }
    }
}

fun formatAccountLabel(account: AccountEntity): String {
    val tail = account.cardLast4?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
    return "${account.name}$tail"
}
