package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.CategoryClassifier
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.ParsedEvent
import com.howmuch.app.domain.model.ReadableNoteFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

sealed class IngestionOutcome {
    data class Created(
        val transaction: TransactionEntity,
        val linkedFeeTransaction: TransactionEntity? = null
    ) : IngestionOutcome()

    data class Merged(
        val transaction: TransactionEntity,
        val linkedFeeTransaction: TransactionEntity? = null,
        val isDelayedBackfill: Boolean
    ) : IngestionOutcome()

    data object DuplicateIgnored : IngestionOutcome()
}

@Singleton
class DeduplicationFusionEngine @Inject constructor(
    private val store: AccountingStore,
    private val accountingEngine: AccountingEngine
) {
    private val ingestionMutex = Mutex()

    suspend fun ingestParsedEvent(
        parsed: ParsedEvent,
        classifier: CategoryClassifier,
        realtimeDebounceWindowMs: Long = 15_000L,
        delayedBackfillWindowMs: Long = 5 * 60_000L,
        autoTagId: String? = null
    ): IngestionOutcome = ingestionMutex.withLock {
        val now = System.currentTimeMillis()

        // 1. Exact duplicate suppression (same fingerprint within 30s)
        val duplicate = store.findRecentRawEventByFingerprint(
            parsed.fingerprint,
            parsed.occurredAt - 30_000L
        )
        if (duplicate != null) {
            store.upsertRawEvent(
                RawEventEntity(
                    source = parsed.source,
                    packageName = parsed.packageName,
                    rawTitle = parsed.rawTitle,
                    rawContent = parsed.rawContent,
                    parsedDirection = parsed.direction,
                    parsedAmountCents = parsed.baseAmountCents,
                    parsedMerchant = parsed.merchant,
                    parsedCardLast4 = parsed.cardLast4,
                    parsedBalanceCents = parsed.reportedBalanceCents,
                    confidence = parsed.confidence,
                    fingerprint = parsed.fingerprint,
                    occurredAt = parsed.occurredAt,
                    isMerged = false,
                    ignoreReason = "重复指纹跳过"
                )
            )
            return@withLock IngestionOutcome.DuplicateIgnored
        }

        // Gather candidates inside symmetric extended window
        val searchRadius = maxOf(delayedBackfillWindowMs, 10 * 60_000L)
        val candidates = store.getTransactionsInRange(
            parsed.occurredAt - searchRadius,
            parsed.occurredAt + searchRadius
        ).filter { it.status != TransactionStatus.IGNORED }

        // 2. Check WeChat Withdrawal <-> Bank Inflow fee-tolerance pairing
        findWithdrawalMatch(parsed, candidates)?.let { matchedTx ->
            return@withLock handleWithdrawalMerge(parsed, matchedTx, realtimeDebounceWindowMs, autoTagId)
        }

        // 3. Check Cross-Account Credit Card Repayment / Transfer pairing
        findTransferPairMatch(parsed, candidates, delayedBackfillWindowMs)?.let { matchedTx ->
            return@withLock handleCreditCardRepayMerge(parsed, matchedTx, realtimeDebounceWindowMs)
        }

        // 4. Standard cross-source / <=10s same-source refresh dedup & fusion within backfill window
        val standardCandidates = candidates.filter {
            abs(it.occurredAt - parsed.occurredAt) <= maxOf(realtimeDebounceWindowMs, delayedBackfillWindowMs)
        }
        findCrossSourceMatch(parsed, standardCandidates)?.let { existingTx ->
            return@withLock mergeIntoExistingTransaction(parsed, existingTx, classifier, realtimeDebounceWindowMs)
        }

        // 5. No match -> Book new transaction (or WeChat withdrawal + linked fee split)
        createNewTransaction(parsed, classifier, autoTagId)
    }

    private fun existingSourcesOf(tx: TransactionEntity): List<DataSource> =
        tx.mergedSources.split(",")
            .mapNotNull { name -> runCatching { DataSource.valueOf(name.trim()) }.getOrNull() }

    private fun findWithdrawalMatch(
        incoming: ParsedEvent,
        candidates: List<TransactionEntity>
    ): TransactionEntity? {
        val isWeChatWithdraw = incoming.transferSubType == TransferSubType.WECHAT_WITHDRAW ||
            (incoming.source.channelGroup == "WECHAT" && incoming.rawContent.contains("提现"))
        val isBankInflow = incoming.source.isBankSource() && incoming.direction == TransactionType.INCOME

        if (isWeChatWithdraw) {
            val expectedNet = (incoming.baseAmountCents - incoming.feeCents).coerceAtLeast(1L)
            return candidates.firstOrNull { tx ->
                val sources = existingSourcesOf(tx)
                incoming.source !in sources &&
                    tx.type == TransactionType.INCOME &&
                    (tx.baseAmountCents == expectedNet || isWithinFeeTolerance(incoming.baseAmountCents, tx.baseAmountCents))
            }
        }

        if (isBankInflow) {
            return candidates.firstOrNull { tx ->
                val sources = existingSourcesOf(tx)
                incoming.source !in sources &&
                    tx.type == TransactionType.TRANSFER &&
                    tx.transferSubType == TransferSubType.WECHAT_WITHDRAW &&
                    tx.baseAmountCents == incoming.baseAmountCents
            }
        }
        return null
    }

    private fun isWithinFeeTolerance(grossCents: Long, netCents: Long): Boolean {
        val diff = grossCents - netCents
        if (diff <= 0L) return false
        val maxAllowedFee = maxOf(1000L, grossCents * 2L / 100L)
        return diff <= maxAllowedFee
    }

    private suspend fun handleWithdrawalMerge(
        incoming: ParsedEvent,
        existingTx: TransactionEntity,
        realtimeDebounceWindowMs: Long,
        autoTagId: String?
    ): IngestionOutcome {
        val isDelayed = abs(incoming.occurredAt - existingTx.occurredAt) > realtimeDebounceWindowMs
        val now = System.currentTimeMillis()
        val existingSources = existingSourcesOf(existingTx)

        // Case A: Existing is already WECHAT_WITHDRAW TRANSFER; incoming is the bank inflow confirmation
        if (existingTx.type == TransactionType.TRANSFER &&
            existingTx.transferSubType == TransferSubType.WECHAT_WITHDRAW
        ) {
            val bankAccount = accountingEngine.resolveAccount(incoming)
            val updated = existingTx.copy(
                targetAccountId = bankAccount.id,
                sourceCount = existingTx.sourceCount + 1,
                mergedSources = (existingSources + incoming.source).distinct().joinToString(",") { it.name },
                confidence = maxOf(existingTx.confidence, incoming.confidence, 97),
                updatedAt = now,
                syncVersion = existingTx.syncVersion + 1
            )
            // If previously booked with a placeholder targetAccountId, reconcile balance cleanly:
            if (existingTx.targetAccountId != null && existingTx.targetAccountId != bankAccount.id) {
                accountingEngine.applyBalanceEffect(existingTx, reverse = true)
                store.upsertTransaction(updated)
                accountingEngine.applyBalanceEffect(updated, reverse = false)
            } else if (existingTx.targetAccountId == null) {
                accountingEngine.applyBalanceEffect(existingTx, reverse = true)
                store.upsertTransaction(updated)
                accountingEngine.applyBalanceEffect(updated, reverse = false)
            } else {
                store.upsertTransaction(updated)
            }

            if (incoming.reportedBalanceCents != null) {
                accountingEngine.calibrateBalance(
                    accountId = bankAccount.id,
                    reportedBalanceCents = incoming.reportedBalanceCents,
                    source = incoming.source,
                    transactionId = updated.id,
                    occurredAt = incoming.occurredAt
                )
            }
            recordRawEvent(incoming, updated.id, isMerged = true)
            return IngestionOutcome.Merged(updated, isDelayedBackfill = isDelayed)
        }

        // Case B: Existing was bank INCOME; incoming is WECHAT_WITHDRAW -> convert to TRANSFER + linked fee
        val wechatAccount = store.getAccountById(SeedData.ACC_WECHAT)
            ?: accountingEngine.resolveAccount(incoming)
        val bankAccount = store.getAccountById(existingTx.accountId)
            ?: accountingEngine.resolveAccount(incoming)
        val netArrival = existingTx.baseAmountCents
        val grossOutflow = if (incoming.feeCents > 0L) {
            netArrival + incoming.feeCents
        } else {
            incoming.baseAmountCents
        }
        val feeCents = (grossOutflow - netArrival).coerceAtLeast(0L)

        // Reverse standalone income effect on bankAccount first
        accountingEngine.applyBalanceEffect(existingTx, reverse = true)

        val (transferNote, feeNote) = ReadableNoteFormatter.buildWithdrawalWithFeeNotes(
            grossOutflowCents = grossOutflow,
            netArrivalCents = netArrival,
            feeCents = feeCents,
            sourceAccountName = wechatAccount.name,
            targetAccountName = bankAccount.name
        )

        val convertedTransfer = existingTx.copy(
            type = TransactionType.TRANSFER,
            transferSubType = TransferSubType.WECHAT_WITHDRAW,
            status = TransactionStatus.BOOKED,
            title = "微信零钱提现",
            originalAmountCents = netArrival,
            baseAmountCents = netArrival,
            accountId = wechatAccount.id,
            targetAccountId = bankAccount.id,
            categoryId = null,
            autoNote = transferNote,
            sourceCount = existingTx.sourceCount + 1,
            mergedSources = (existingSources + incoming.source).distinct().joinToString(",") { it.name },
            confidence = 97,
            updatedAt = now,
            syncVersion = existingTx.syncVersion + 1
        )
        store.upsertTransaction(convertedTransfer)
        accountingEngine.applyBalanceEffect(convertedTransfer, reverse = false)
        recordRawEvent(incoming, convertedTransfer.id, isMerged = true)

        var feeTx: TransactionEntity? = null
        if (feeCents > 0L) {
            feeTx = TransactionEntity(
                id = UUID.randomUUID().toString(),
                type = TransactionType.EXPENSE,
                status = TransactionStatus.BOOKED,
                title = "微信提现手续费",
                originalAmountCents = feeCents,
                baseAmountCents = feeCents,
                accountId = wechatAccount.id,
                categoryId = SeedData.CAT_EXPENSE_FEE,
                relatedTransactionId = convertedTransfer.id,
                merchant = "微信提现手续费",
                autoNote = feeNote,
                confidence = 98,
                occurredAt = incoming.occurredAt,
                sourceCount = 1,
                mergedSources = incoming.source.name
            )
            store.upsertTransaction(feeTx)
            accountingEngine.applyBalanceEffect(feeTx, reverse = false)
            if (!autoTagId.isNullOrBlank()) {
                store.addTagToTransaction(feeTx.id, autoTagId)
            }
            store.upsertTransaction(
                convertedTransfer.copy(
                    relatedTransactionId = feeTx.id,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

        return IngestionOutcome.Merged(convertedTransfer, feeTx, isDelayedBackfill = isDelayed)
    }

    private fun findTransferPairMatch(
        incoming: ParsedEvent,
        candidates: List<TransactionEntity>,
        windowMs: Long
    ): TransactionEntity? {
        val isCreditCardRepayEvent = incoming.transferSubType == TransferSubType.CREDIT_CARD_REPAY ||
            incoming.rawContent.contains("还款")
        if (!isCreditCardRepayEvent &&
            incoming.direction != TransactionType.EXPENSE &&
            incoming.direction != TransactionType.INCOME
        ) {
            return null
        }
        return candidates.firstOrNull { tx ->
            val sources = existingSourcesOf(tx)
            if (incoming.source in sources) return@firstOrNull false
            if (tx.baseAmountCents != incoming.baseAmountCents) return@firstOrNull false
            if (abs(tx.occurredAt - incoming.occurredAt) > windowMs) return@firstOrNull false

            val existingIsRepay = tx.transferSubType == TransferSubType.CREDIT_CARD_REPAY ||
                tx.autoNote.contains("还款") || tx.title.contains("还款")
            val oppositeExpenseIncome =
                (tx.type == TransactionType.EXPENSE && incoming.direction == TransactionType.INCOME) ||
                    (tx.type == TransactionType.INCOME && incoming.direction == TransactionType.EXPENSE)
            val bothRepayAcrossAccounts = existingIsRepay && isCreditCardRepayEvent &&
                incoming.source.channelGroup != sources.firstOrNull()?.channelGroup
            val repayPlusOutflowOrInflow =
                (existingIsRepay && (incoming.direction == TransactionType.EXPENSE || incoming.direction == TransactionType.INCOME)) ||
                    (isCreditCardRepayEvent && (tx.type == TransactionType.EXPENSE || tx.type == TransactionType.INCOME))
            oppositeExpenseIncome || bothRepayAcrossAccounts || repayPlusOutflowOrInflow
        }
    }

    private suspend fun handleCreditCardRepayMerge(
        incoming: ParsedEvent,
        existingTx: TransactionEntity,
        realtimeDebounceWindowMs: Long
    ): IngestionOutcome {
        val isDelayed = abs(incoming.occurredAt - existingTx.occurredAt) > realtimeDebounceWindowMs
        val now = System.currentTimeMillis()
        val incomingAcc = accountingEngine.resolveAccount(incoming)
        val existingAcc = store.getAccountById(existingTx.accountId) ?: incomingAcc

        // Determine outflow (fromAcc) and inflow/repaid card (toAcc)
        val (fromAcc, toAcc) = when {
            incomingAcc.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD &&
                existingAcc.type != com.howmuch.app.domain.model.AccountType.CREDIT_CARD ->
                existingAcc to incomingAcc
            existingAcc.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD &&
                incomingAcc.type != com.howmuch.app.domain.model.AccountType.CREDIT_CARD ->
                incomingAcc to existingAcc
            existingTx.type == TransactionType.EXPENSE -> existingAcc to incomingAcc
            incoming.direction == TransactionType.EXPENSE -> incomingAcc to existingAcc
            else -> existingAcc to incomingAcc
        }

        accountingEngine.applyBalanceEffect(existingTx, reverse = true)
        val sources = (existingSourcesOf(existingTx) + incoming.source).distinct()
        val subType = if (toAcc.type == com.howmuch.app.domain.model.AccountType.CREDIT_CARD) {
            TransferSubType.CREDIT_CARD_REPAY
        } else {
            TransferSubType.BANK_TRANSFER
        }
        val title = if (subType == TransferSubType.CREDIT_CARD_REPAY) {
            "信用卡还款 · ${toAcc.institution.ifBlank { toAcc.name }}"
        } else {
            "${fromAcc.name} → ${toAcc.name}"
        }
        val note = if (subType == TransferSubType.CREDIT_CARD_REPAY) {
            ReadableNoteFormatter.buildCreditCardRepayNote(sources, fromAcc.name, toAcc.name, existingTx.baseAmountCents)
        } else {
            ReadableNoteFormatter.buildMergedNote(
                sources = sources,
                paymentMerchant = title,
                bankRawMerchant = incoming.merchant,
                accountDisplay = "${fromAcc.name} → ${toAcc.name}",
                reportedBalanceCents = incoming.reportedBalanceCents
            )
        }

        val updated = existingTx.copy(
            type = TransactionType.TRANSFER,
            transferSubType = subType,
            status = TransactionStatus.BOOKED,
            title = title,
            accountId = fromAcc.id,
            targetAccountId = toAcc.id,
            categoryId = null,
            autoNote = note,
            sourceCount = existingTx.sourceCount + 1,
            mergedSources = sources.joinToString(",") { it.name },
            confidence = 97,
            updatedAt = now,
            syncVersion = existingTx.syncVersion + 1
        )
        store.upsertTransaction(updated)
        accountingEngine.applyBalanceEffect(updated, reverse = false)
        recordRawEvent(incoming, updated.id, isMerged = true)

        if (incoming.reportedBalanceCents != null) {
            accountingEngine.calibrateBalance(
                accountId = incomingAcc.id,
                reportedBalanceCents = incoming.reportedBalanceCents,
                source = incoming.source,
                transactionId = updated.id,
                occurredAt = incoming.occurredAt
            )
        }
        return IngestionOutcome.Merged(updated, isDelayedBackfill = isDelayed)
    }

    private fun findCrossSourceMatch(
        incoming: ParsedEvent,
        candidates: List<TransactionEntity>
    ): TransactionEntity? {
        return candidates.firstOrNull { tx ->
            if (tx.baseAmountCents != incoming.baseAmountCents) return@firstOrNull false
            if (tx.type != incoming.direction) return@firstOrNull false

            val existingSources = existingSourcesOf(tx)
            if (incoming.source in existingSources) {
                // Only merge same-source rapid refresh notifications within 10 seconds that describe the same transaction
                val within10s = abs(tx.occurredAt - incoming.occurredAt) <= 10_000L
                val sameSubject = tx.merchant.isNullOrBlank() ||
                    incoming.merchant.isNullOrBlank() ||
                    tx.merchant.contains(incoming.merchant, true) ||
                    incoming.merchant.contains(tx.merchant, true) ||
                    (!incoming.cardLast4.isNullOrBlank() && tx.autoNote.contains(incoming.cardLast4))
                return@firstOrNull within10s && sameSubject
            }

            // Channel linkage or cross-channel confirmation
            val hasPaymentAndBankMix =
                (incoming.source.isBankSource() && existingSources.any { it.isPaymentAppSource() }) ||
                    (incoming.source.isPaymentAppSource() && existingSources.any { it.isBankSource() }) ||
                    (incoming.source.channelGroup == existingSources.firstOrNull()?.channelGroup)
            val sameChannelHint = !incoming.channelLinkHint.isNullOrBlank() &&
                (tx.autoNote.contains(incoming.channelLinkHint) || tx.merchant?.contains(incoming.channelLinkHint) == true)

            hasPaymentAndBankMix || sameChannelHint || abs(tx.occurredAt - incoming.occurredAt) <= 15_000L
        }
    }

    private suspend fun mergeIntoExistingTransaction(
        incoming: ParsedEvent,
        existingTx: TransactionEntity,
        classifier: CategoryClassifier,
        realtimeDebounceWindowMs: Long
    ): IngestionOutcome {
        val isDelayed = abs(incoming.occurredAt - existingTx.occurredAt) > realtimeDebounceWindowMs
        val now = System.currentTimeMillis()
        val existingSources = existingSourcesOf(existingTx)
        val mergedSources = (existingSources + incoming.source).distinct()

        // Field priority fusion:
        // Merchant/Title: PaymentApp > BankApp > BankSMS
        val incomingIsPayment = incoming.source.isPaymentAppSource()
        val existingHasPayment = existingSources.any { it.isPaymentAppSource() }
        val resolvedMerchant = when {
            incomingIsPayment && !incoming.merchant.isNullOrBlank() -> incoming.merchant
            !existingTx.merchant.isNullOrBlank() && existingHasPayment -> existingTx.merchant
            !incoming.merchant.isNullOrBlank() && existingTx.merchant.isNullOrBlank() -> incoming.merchant
            else -> existingTx.merchant ?: incoming.merchant
        }
        val resolvedTitle = resolvedMerchant ?: existingTx.title

        // Account priority: BankSource > UnionPay > PaymentApp
        val incomingAccount = accountingEngine.resolveAccount(incoming)
        val existingHasBank = existingSources.any { it.isBankSource() }
        val resolvedAccountId = when {
            incoming.source.isBankSource() -> incomingAccount.id
            !existingHasBank && !incoming.cardLast4.isNullOrBlank() -> incomingAccount.id
            else -> existingTx.accountId
        }
        val accountChanged = resolvedAccountId != existingTx.accountId
        val targetAcc = store.getAccountById(resolvedAccountId) ?: incomingAccount

        // Reclassify if better merchant name arrived and current category is uncategorized
        var resolvedCategoryId = existingTx.categoryId
        if ((resolvedCategoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED || resolvedCategoryId == SeedData.CAT_INCOME_UNCATEGORIZED) &&
            !resolvedMerchant.isNullOrBlank()
        ) {
            resolvedCategoryId = classifier.classify(
                merchant = resolvedMerchant,
                rawText = "${incoming.rawTitle} ${incoming.rawContent}",
                type = existingTx.type,
                amountCents = existingTx.baseAmountCents
            ).categoryId
        }

        val bankRawMerchant = if (incoming.source.isBankSource()) incoming.merchant else null
        val mergedNote = ReadableNoteFormatter.buildMergedNote(
            sources = mergedSources,
            paymentMerchant = resolvedMerchant,
            bankRawMerchant = bankRawMerchant,
            accountDisplay = targetAcc.name + (incoming.cardLast4?.let { "($it)" } ?: ""),
            reportedBalanceCents = incoming.reportedBalanceCents,
            originalCurrency = existingTx.originalCurrency,
            originalAmountCents = existingTx.originalAmountCents
        )

        val updated = existingTx.copy(
            title = resolvedTitle,
            merchant = resolvedMerchant,
            accountId = resolvedAccountId,
            categoryId = resolvedCategoryId,
            autoNote = mergedNote, // NEVER touches existingTx.userNote!
            confidence = maxOf(existingTx.confidence, incoming.confidence, 96),
            sourceCount = existingTx.sourceCount + 1,
            mergedSources = mergedSources.joinToString(",") { it.name },
            status = if (existingTx.status == TransactionStatus.PENDING_REVIEW && maxOf(existingTx.confidence, incoming.confidence) >= 75) {
                TransactionStatus.BOOKED
            } else existingTx.status,
            updatedAt = now,
            syncVersion = existingTx.syncVersion + 1
        )

        if (accountChanged && existingTx.status == TransactionStatus.BOOKED) {
            accountingEngine.applyBalanceEffect(existingTx, reverse = true)
            store.upsertTransaction(updated)
            accountingEngine.applyBalanceEffect(updated, reverse = false)
        } else if (existingTx.status != TransactionStatus.BOOKED && updated.status == TransactionStatus.BOOKED) {
            store.upsertTransaction(updated)
            accountingEngine.applyBalanceEffect(updated, reverse = false)
        } else {
            store.upsertTransaction(updated)
        }

        recordRawEvent(incoming, updated.id, isMerged = true)

        val calibrationAccountId = resolveReportedBalanceAccountId(incoming, resolvedAccountId, updated.targetAccountId)
        if (incoming.reportedBalanceCents != null && calibrationAccountId != null) {
            accountingEngine.calibrateBalance(
                accountId = calibrationAccountId,
                reportedBalanceCents = incoming.reportedBalanceCents,
                source = incoming.source,
                transactionId = updated.id,
                occurredAt = incoming.occurredAt
            )
        }
        return IngestionOutcome.Merged(updated, isDelayedBackfill = isDelayed)
    }

    private fun resolveReportedBalanceAccountId(
        event: ParsedEvent,
        resolvedAccountId: String,
        targetAccountId: String?
    ): String? {
        if (event.reportedBalanceCents == null) return null
        val pointsToCardBalance = (
            event.transferSubType == TransferSubType.INVESTMENT_TRANSFER &&
                event.accountHint == "投资理财"
            ) || event.transferSubType == TransferSubType.WECHAT_WITHDRAW
        val fromBankOrCard = !event.cardLast4.isNullOrBlank() || event.source.isBankSource()
        if (pointsToCardBalance && fromBankOrCard) {
            return targetAccountId
        }
        return resolvedAccountId
    }

    private suspend fun createNewTransaction(
        parsed: ParsedEvent,
        classifier: CategoryClassifier,
        autoTagId: String?
    ): IngestionOutcome {
        val now = System.currentTimeMillis()
        val account = accountingEngine.resolveAccount(parsed)

        // Special case: WeChat withdrawal with fee arriving standalone first
        if (parsed.direction == TransactionType.TRANSFER &&
            parsed.transferSubType == TransferSubType.WECHAT_WITHDRAW
        ) {
            val gross = parsed.baseAmountCents
            val fee = parsed.feeCents.coerceIn(0L, gross)
            val net = (gross - fee).coerceAtLeast(0L)
            val targetAcc = accountingEngine.resolveTargetAccount(parsed.targetAccountHint, parsed.cardLast4)
                ?: store.getAccountById(SeedData.ACC_CMB_DEBIT)
                ?: account
            val (transferNote, feeNote) = ReadableNoteFormatter.buildWithdrawalWithFeeNotes(
                grossOutflowCents = gross,
                netArrivalCents = net,
                feeCents = fee,
                sourceAccountName = account.name,
                targetAccountName = targetAcc.name
            )
            val transferTx = TransactionEntity(
                id = UUID.randomUUID().toString(),
                type = TransactionType.TRANSFER,
                transferSubType = TransferSubType.WECHAT_WITHDRAW,
                status = TransactionStatus.BOOKED,
                title = "微信零钱提现",
                originalAmountCents = net,
                baseAmountCents = net,
                accountId = account.id,
                targetAccountId = targetAcc.id,
                autoNote = transferNote,
                confidence = parsed.confidence,
                occurredAt = parsed.occurredAt,
                mergedSources = parsed.source.name,
                createdAt = now,
                updatedAt = now
            )
            var feeTx: TransactionEntity? = null
            if (fee > 0L) {
                feeTx = TransactionEntity(
                    id = UUID.randomUUID().toString(),
                    type = TransactionType.EXPENSE,
                    status = TransactionStatus.BOOKED,
                    title = "微信提现手续费",
                    originalAmountCents = fee,
                    baseAmountCents = fee,
                    accountId = account.id,
                    categoryId = SeedData.CAT_EXPENSE_FEE,
                    relatedTransactionId = transferTx.id,
                    merchant = "微信提现手续费",
                    autoNote = feeNote,
                    confidence = 98,
                    occurredAt = parsed.occurredAt,
                    mergedSources = parsed.source.name,
                    createdAt = now,
                    updatedAt = now
                )
            }
            val finalTransfer = if (feeTx != null) transferTx.copy(relatedTransactionId = feeTx.id) else transferTx
            store.upsertTransaction(finalTransfer)
            accountingEngine.applyBalanceEffect(finalTransfer)
            if (!autoTagId.isNullOrBlank()) store.addTagToTransaction(finalTransfer.id, autoTagId)
            recordRawEvent(parsed, finalTransfer.id, isMerged = false)
            if (feeTx != null) {
                store.upsertTransaction(feeTx)
                accountingEngine.applyBalanceEffect(feeTx)
                if (!autoTagId.isNullOrBlank()) store.addTagToTransaction(feeTx.id, autoTagId)
            }
            return IngestionOutcome.Created(finalTransfer, feeTx)
        }

        val status = if (parsed.confidence >= 70 && parsed.baseAmountCents > 0L) {
            TransactionStatus.BOOKED
        } else {
            TransactionStatus.PENDING_REVIEW
        }

        val categoryId = if (parsed.direction == TransactionType.TRANSFER) {
            null
        } else {
            classifier.classify(
                merchant = parsed.merchant,
                rawText = "${parsed.rawTitle} ${parsed.rawContent}",
                type = parsed.direction,
                amountCents = parsed.baseAmountCents
            ).categoryId
        }

        val targetAcc = if (parsed.direction == TransactionType.TRANSFER) {
            val targetLast4 = if (
                parsed.transferSubType == TransferSubType.WECHAT_WITHDRAW ||
                (parsed.transferSubType == TransferSubType.INVESTMENT_TRANSFER && parsed.accountHint == "投资理财")
            ) {
                parsed.cardLast4
            } else null
            accountingEngine.resolveTargetAccount(parsed.targetAccountHint, targetLast4)
                ?.takeIf { it.id != account.id }
        } else null

        val title = when {
            parsed.direction == TransactionType.REFUND && !parsed.merchant.isNullOrBlank() -> "退款 · ${parsed.merchant}"
            parsed.direction == TransactionType.TRANSFER -> parsed.transferSubType?.label ?: "内部转账"
            !parsed.merchant.isNullOrBlank() -> parsed.merchant
            else -> "${parsed.source.displayName}${parsed.direction.label}"
        }

        val autoNote = ReadableNoteFormatter.buildSingleEventNote(
            source = parsed.source,
            rawMerchant = parsed.merchant,
            channelHint = parsed.channelLinkHint,
            reportedBalanceCents = parsed.reportedBalanceCents,
            originalCurrency = parsed.originalCurrency,
            originalAmountCents = parsed.originalAmountCents,
            exchangeRate = parsed.exchangeRate
        )

        var tx = TransactionEntity(
            id = UUID.randomUUID().toString(),
            type = parsed.direction,
            transferSubType = parsed.transferSubType,
            status = status,
            title = title,
            originalAmountCents = parsed.originalAmountCents,
            originalCurrency = parsed.originalCurrency,
            exchangeRate = parsed.exchangeRate,
            baseAmountCents = parsed.baseAmountCents,
            accountId = account.id,
            targetAccountId = targetAcc?.id,
            categoryId = categoryId,
            merchant = parsed.merchant,
            autoNote = autoNote,
            confidence = parsed.confidence,
            occurredAt = parsed.occurredAt,
            externalOrderNo = parsed.externalOrderNo,
            sourceCount = 1,
            mergedSources = parsed.source.name,
            createdAt = now,
            updatedAt = now
        )

        store.upsertTransaction(tx)
        if (status == TransactionStatus.BOOKED) {
            accountingEngine.applyBalanceEffect(tx)
            if (tx.type == TransactionType.REFUND) {
                tx = accountingEngine.findAndLinkRefundTarget(tx) ?: tx
            }
            val calibrationAccountId = resolveReportedBalanceAccountId(parsed, account.id, targetAcc?.id)
            if (parsed.reportedBalanceCents != null && calibrationAccountId != null) {
                accountingEngine.calibrateBalance(
                    accountId = calibrationAccountId,
                    reportedBalanceCents = parsed.reportedBalanceCents,
                    source = parsed.source,
                    transactionId = tx.id,
                    occurredAt = parsed.occurredAt
                )
            }
        }
        if (!autoTagId.isNullOrBlank()) {
            store.addTagToTransaction(tx.id, autoTagId)
        }
        recordRawEvent(parsed, tx.id, isMerged = false)
        return IngestionOutcome.Created(tx)
    }

    private suspend fun recordRawEvent(parsed: ParsedEvent, txId: String, isMerged: Boolean) {
        store.upsertRawEvent(
            RawEventEntity(
                id = UUID.randomUUID().toString(),
                transactionId = txId,
                source = parsed.source,
                packageName = parsed.packageName,
                rawTitle = parsed.rawTitle,
                rawContent = parsed.rawContent,
                parsedDirection = parsed.direction,
                parsedAmountCents = parsed.baseAmountCents,
                parsedMerchant = parsed.merchant,
                parsedCardLast4 = parsed.cardLast4,
                parsedBalanceCents = parsed.reportedBalanceCents,
                confidence = parsed.confidence,
                fingerprint = parsed.fingerprint,
                occurredAt = parsed.occurredAt,
                isMerged = isMerged
            )
        )
    }

    suspend fun splitMergedTransaction(transactionId: String): List<TransactionEntity> {
        val tx = store.getTransactionById(transactionId) ?: return emptyList()
        val rawEvents = store.getRawEventsForTransaction(transactionId)
        if (rawEvents.size <= 1) return listOf(tx)

        accountingEngine.softDeleteTransaction(transactionId)
        val created = mutableListOf<TransactionEntity>()
        val now = System.currentTimeMillis()
        for (raw in rawEvents) {
            val dir = raw.parsedDirection ?: tx.type
            val amount = raw.parsedAmountCents ?: tx.baseAmountCents
            val newTx = TransactionEntity(
                id = UUID.randomUUID().toString(),
                type = dir,
                status = TransactionStatus.BOOKED,
                title = raw.parsedMerchant ?: "${raw.source.displayName}${dir.label}",
                originalAmountCents = amount,
                baseAmountCents = amount,
                accountId = tx.accountId,
                categoryId = tx.categoryId,
                merchant = raw.parsedMerchant,
                userNote = tx.userNote,
                autoNote = "拆分自合并流水 | 来源: ${raw.source.displayName}",
                confidence = raw.confidence,
                occurredAt = raw.occurredAt,
                sourceCount = 1,
                mergedSources = raw.source.name,
                createdAt = now,
                updatedAt = now
            )
            store.upsertTransaction(newTx)
            accountingEngine.applyBalanceEffect(newTx)
            store.upsertRawEvent(raw.copy(transactionId = newTx.id, isMerged = false, updatedAt = now))
            created += newTx
        }
        return created
    }

    suspend fun mergeTransactionsManually(primaryId: String, secondaryId: String): TransactionEntity? {
        if (primaryId == secondaryId) return null
        val primary = store.getTransactionById(primaryId) ?: return null
        val secondary = store.getTransactionById(secondaryId) ?: return null

        val secondaryEvents = store.getRawEventsForTransaction(secondaryId)
        val now = System.currentTimeMillis()
        for (ev in secondaryEvents) {
            store.upsertRawEvent(ev.copy(transactionId = primaryId, isMerged = true, updatedAt = now))
        }
        accountingEngine.softDeleteTransaction(secondaryId)

        val primaryDateOnly = DuplicateDetector.isLikelyDateOnly(primary)
        val secondaryDateOnly = DuplicateDetector.isLikelyDateOnly(secondary)
        val preferSecondaryMeta = primaryDateOnly && !secondaryDateOnly

        val resolvedOccurredAt = if (preferSecondaryMeta) secondary.occurredAt else primary.occurredAt
        val primaryGenericTitle = primary.merchant.isNullOrBlank() ||
            primary.title.contains("银行") || primary.title.endsWith("支出") || primary.title.endsWith("收入")
        val resolvedTitle = when {
            preferSecondaryMeta && primaryGenericTitle -> secondary.merchant ?: secondary.title
            preferSecondaryMeta && !secondary.merchant.isNullOrBlank() -> secondary.merchant
            else -> primary.title
        }
        val resolvedMerchant = when {
            preferSecondaryMeta && !secondary.merchant.isNullOrBlank() -> secondary.merchant
            primary.merchant.isNullOrBlank() -> secondary.merchant
            else -> primary.merchant
        }

        val mergedSources = (existingSourcesOf(primary) + existingSourcesOf(secondary)).distinct()
        val combinedUserNote = listOf(primary.userNote, secondary.userNote)
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString("; ")
        val cleanedPrimaryAuto = primary.autoNote.replace(" | 纯日期流水(无时分秒)", "")
        val mergedAuto = "$cleanedPrimaryAuto | 手动合并(${secondary.title} ${AmountFormatter.formatCentsPlain(secondary.baseAmountCents)})"

        val updatedPrimary = primary.copy(
            title = resolvedTitle,
            merchant = resolvedMerchant,
            occurredAt = resolvedOccurredAt,
            externalOrderNo = primary.externalOrderNo ?: secondary.externalOrderNo,
            userNote = combinedUserNote,
            autoNote = mergedAuto,
            reconciled = primary.reconciled || secondary.reconciled,
            sourceCount = primary.sourceCount + secondary.sourceCount,
            mergedSources = mergedSources.joinToString(",") { it.name },
            updatedAt = now,
            syncVersion = primary.syncVersion + 1
        )
        store.upsertTransaction(updatedPrimary)
        return updatedPrimary
    }
}
