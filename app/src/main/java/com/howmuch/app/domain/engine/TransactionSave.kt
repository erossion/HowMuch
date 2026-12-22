package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.ReviewReasonCodec
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import kotlinx.coroutines.CancellationException

sealed interface TransactionSaveResult {
    data class Success(val updated: TransactionEntity, val wasPending: Boolean) : TransactionSaveResult
    data class Conflict(val message: String, val latest: TransactionEntity?) : TransactionSaveResult
    data class ValidationError(val message: String) : TransactionSaveResult
    data class Failure(val message: String) : TransactionSaveResult
}

data class ActionFeedback(val succeeded: Boolean, val message: String)

internal suspend fun executeSafeTransactionSave(
    store: AccountingStore,
    accountingEngine: AccountingEngine,
    txId: String,
    newType: TransactionType,
    newTitle: String,
    newCategoryId: String?,
    newAccountId: String,
    newTargetAccountId: String?,
    newUserNote: String,
    newTagIds: List<String>,
    learnMerchant: Boolean,
    expectedVersion: Long,
    newAmountCents: Long? = null,
    time: BookTime? = null,
    allowRebookIgnored: Boolean = true,
    checkLinks: suspend (TransactionEntity) -> Unit = {},
    onLearnMerchant: suspend (merchant: String, type: TransactionType, categoryId: String) -> Unit = { _, _, _ -> }
): TransactionSaveResult = try {
    store.atomic {
        val old = store.getTransactionById(txId)
            ?: return@atomic TransactionSaveResult.Conflict("流水已不存在，请返回刷新", null)
        if (old.deletedAt != null) {
            return@atomic TransactionSaveResult.Conflict("流水已被删除，请返回刷新", null)
        }
        if (old.syncVersion != expectedVersion) {
            return@atomic TransactionSaveResult.Conflict("流水已更新，请重新核对最新版本", old)
        }
        if (!allowRebookIgnored && old.status == TransactionStatus.IGNORED) {
            return@atomic TransactionSaveResult.Conflict("该流水已忽略，请在应用内流水页核对", old)
        }
        if (newAccountId.isBlank()) {
            return@atomic TransactionSaveResult.ValidationError("请选择账户")
        }
        val sourceAccount = store.getAccountById(newAccountId)
            ?: return@atomic TransactionSaveResult.ValidationError("所选账户不存在")
        if (newType == TransactionType.TRANSFER) {
            if (newTargetAccountId.isNullOrBlank() || newTargetAccountId == newAccountId) {
                return@atomic TransactionSaveResult.ValidationError("请选择不同的转出和转入账户")
            }
            val targetAccount = store.getAccountById(newTargetAccountId)
                ?: return@atomic TransactionSaveResult.ValidationError("所选转入账户不存在")
            if (old.transferSubType == TransferSubType.CREDIT_CARD_REPAY && targetAccount.type != AccountType.CREDIT_CARD) {
                return@atomic TransactionSaveResult.ValidationError("还款转入账户必须是信用卡")
            }
        }
        if (newAmountCents != null && newAmountCents <= 0L) {
            return@atomic TransactionSaveResult.ValidationError("金额必须大于 0")
        }
        val filledAmount = newAmountCents?.takeIf { it > 0L }
        val resolvedOriginal = filledAmount ?: old.originalAmountCents
        val resolvedBase = if (filledAmount == null) {
            old.baseAmountCents
        } else if (old.originalCurrency.equals("CNY", ignoreCase = true)) {
            filledAmount
        } else {
            kotlin.math.round(filledAmount * old.exchangeRate).toLong().coerceAtLeast(1L)
        }
        if (resolvedBase <= 0L || resolvedOriginal <= 0L) {
            return@atomic TransactionSaveResult.ValidationError("金额必须大于 0")
        }

        val resolvedTargetId = if (newType == TransactionType.TRANSFER) newTargetAccountId else null
        val linkedPlan = store.attachedPlan(old.id)
        if (linkedPlan != null) {
            val identityUnchanged = newType == old.type &&
                sourceAccount.id == old.accountId &&
                resolvedTargetId == old.targetAccountId &&
                resolvedOriginal == old.originalAmountCents &&
                resolvedBase == old.baseAmountCents
            if (!identityUnchanged) {
                return@atomic TransactionSaveResult.ValidationError(
                    "该流水已关联计划账单，不可直接修改类型、账户或金额；分类、备注、标签和合规时间可正常编辑"
                )
            }
        }

        val timed = try {
            old.retime(time ?: old.bookTime())
        } catch (e: IllegalArgumentException) {
            return@atomic TransactionSaveResult.ValidationError(e.message ?: "时间无效")
        } catch (e: IllegalStateException) {
            return@atomic TransactionSaveResult.ValidationError(e.message ?: "时间无效")
        }

        val needsCalibrationCheck = (timed != old || old.status != TransactionStatus.BOOKED) &&
            timed.fundsAt == null && timed.dateOnly && old.coverage == null
        if (needsCalibrationCheck && hasSameDayCalibration(store, timed.occurredAt, newAccountId, resolvedTargetId)) {
            return@atomic TransactionSaveResult.ValidationError("当天有校准，请选实际时分")
        }

        val feeUpdates = if (timed != old) {
            try {
                checkLinks(timed)
            } catch (e: IllegalArgumentException) {
                return@atomic TransactionSaveResult.ValidationError(e.message ?: "关联限制，无法调整时间")
            } catch (e: IllegalStateException) {
                return@atomic TransactionSaveResult.ValidationError(e.message ?: "关联限制，无法调整时间")
            }
            if (timed.categoryId == SeedData.CAT_EXPENSE_FEE && timed.relatedTransactionId != null) {
                return@atomic TransactionSaveResult.ValidationError("请在关联转账中调整")
            }
            if (timed.type == TransactionType.TRANSFER) {
                store.getRelatedTransactions(timed.id)
                    .filter { it.categoryId == SeedData.CAT_EXPENSE_FEE }
                    .map { fee ->
                        val nextFee = try {
                            fee.retime(timed.bookTime())
                        } catch (e: IllegalArgumentException) {
                            return@atomic TransactionSaveResult.ValidationError(e.message ?: "关联手续费时间无法调整")
                        } catch (e: IllegalStateException) {
                            return@atomic TransactionSaveResult.ValidationError(e.message ?: "关联手续费时间无法调整")
                        }.copy(
                            updatedAt = System.currentTimeMillis(),
                            syncVersion = fee.syncVersion + 1
                        )
                        fee to nextFee
                    }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        // All validation passed; mutate only after this point so any write failure rolls back atomically.
        if (old.status == TransactionStatus.BOOKED) {
            accountingEngine.applyBalanceEffect(old, reverse = true)
        }
        for ((fee, nextFee) in feeUpdates) {
            if (nextFee.postings() != fee.postings()) {
                accountingEngine.applyBalanceEffect(fee, reverse = true)
                accountingEngine.applyBalanceEffect(nextFee, reverse = false)
            }
            store.upsertTransaction(nextFee)
        }

        val rawTitle = newTitle.trim().ifBlank { old.title }
        val strippedTitle = if (filledAmount != null) {
            ReviewReasonCodec.stripPendingAmountPrefix(rawTitle, "微信交易")
        } else {
            rawTitle
        }
        val updated = timed.copy(
            userConfirmed = true,
            type = newType,
            transferSubType = if (newType == TransactionType.TRANSFER) {
                old.transferSubType ?: TransferSubType.GENERAL_TRANSFER
            } else null,
            status = TransactionStatus.BOOKED,
            reviewReason = null,
            candidateId = null,
            relatedTransactionId = old.relatedTransactionId.takeIf { newType == old.type && newAccountId == old.accountId },
            title = strippedTitle,
            originalAmountCents = resolvedOriginal,
            baseAmountCents = resolvedBase,
            confidence = if (filledAmount != null) 100 else old.confidence,
            accountId = sourceAccount.id,
            targetAccountId = resolvedTargetId,
            categoryId = if (newType == TransactionType.TRANSFER) null else newCategoryId,
            userNote = newUserNote.trim(),
            updatedAt = System.currentTimeMillis(),
            syncVersion = old.syncVersion + 1
        )
        val other = old.candidateId?.let { store.getTransactionById(it) }
        val decided = if (other == null) updated else DuplicateDetector.keepBoth(updated, other)
        store.upsertTransaction(decided)
        accountingEngine.applyBalanceEffect(decided, reverse = false)
        if (decided.type == TransactionType.REFUND && decided.relatedTransactionId == null) {
            accountingEngine.findAndLinkRefundTarget(decided)
        }
        store.setTransactionTags(updated.id, newTagIds)
        if (learnMerchant && !updated.merchant.isNullOrBlank() && newCategoryId != null && newType != TransactionType.TRANSFER) {
            onLearnMerchant(updated.merchant, newType, newCategoryId)
        }
        TransactionSaveResult.Success(decided, wasPending = old.status == TransactionStatus.PENDING_REVIEW)
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (e: Exception) {
    TransactionSaveResult.Failure(e.message ?: "保存失败，已回滚，未修改账本")
}
