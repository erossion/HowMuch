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
import com.howmuch.app.domain.model.ReviewReasonCodec
import com.howmuch.app.domain.model.ReviewReasonKind
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import com.howmuch.app.domain.model.isMergeableDuplicateReview
import com.howmuch.app.domain.model.isRepayPartiesReview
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
        store.atomic {
            val proof = parsed.proof()
            val account = accountingEngine.verifiedAccount(parsed)
            val radius = maxOf(delayedBackfillWindowMs, 10 * 60_000L)
            val candidates = store.byProof(parsed.occurredAt - radius, parsed.occurredAt + radius)
                .filter { it.status != TransactionStatus.IGNORED && it.deletedAt == null }
            if (proof.order != null && candidates.any { it.type == parsed.direction && proof in it.evidence }) {
                return@atomic IngestionOutcome.DuplicateIgnored
            }
            findWithdrawalMatch(parsed, candidates)?.let {
                return@atomic handleWithdrawalMerge(parsed, it, classifier, realtimeDebounceWindowMs, autoTagId)
            }
            if (account != null && parsed.transferSubType == TransferSubType.CREDIT_CARD_REPAY) {
                val other = candidates.filter { tx ->
                    val side = store.getAccountById(tx.accountId)
                    tx.transferSubType == TransferSubType.CREDIT_CARD_REPAY &&
                        tx.status == TransactionStatus.PENDING_REVIEW && tx.isRepayPartiesReview &&
                        tx.accountId != account.id && side != null &&
                        setOf(side.type, account.type) == setOf(com.howmuch.app.domain.model.AccountType.DEBIT_CARD,
                            com.howmuch.app.domain.model.AccountType.CREDIT_CARD) &&
                        tx.originalCurrency == parsed.originalCurrency && tx.baseAmountCents == parsed.baseAmountCents &&
                        abs((tx.sourceAt ?: tx.occurredAt) - parsed.occurredAt) <= delayedBackfillWindowMs
                }
                if (other.size == 1) return@atomic handleCreditCardRepayMerge(parsed, other.single(), realtimeDebounceWindowMs)
            }
            val match = matchSource(parsed, account?.id, candidates.filter {
                abs((it.sourceAt ?: it.occurredAt) - parsed.occurredAt) <= maxOf(realtimeDebounceWindowMs, delayedBackfillWindowMs)
            })
            match.confirmed?.let {
                return@atomic mergeIntoExistingTransaction(parsed, it, classifier, realtimeDebounceWindowMs, autoTagId)
            }
            val paid=store.bookedPlans().filter {
                it.accountId==account?.id && it.type==parsed.direction && it.originalCurrency==parsed.originalCurrency &&
                it.originalAmountCents==parsed.originalAmountCents &&
                java.time.temporal.ChronoUnit.DAYS.between(it.occurredAt.ledgerDate(),parsed.occurredAt.ledgerDate()) in -2L..2L
            }
            createNewTransaction(parsed, classifier, autoTagId, (match.possible+paid).distinctBy { it.id })
        }
    }

    private fun existingSourcesOf(tx: TransactionEntity): List<DataSource> =
        tx.mergedSources.split(",")
            .mapNotNull { name -> runCatching { DataSource.valueOf(name.trim()) }.getOrNull() }

    private suspend fun withdrawalCard(event: ParsedEvent): com.howmuch.app.data.local.entity.AccountEntity? {
        val tail = event.cardLast4 ?: return null
        val hint = event.targetAccountHint.orEmpty()
        if ("信用" in hint) return null
        return store.getAccounts().cardFor(tail, hint, kind = com.howmuch.app.domain.model.AccountType.DEBIT_CARD)
    }

    private suspend fun findWithdrawalMatch(incoming: ParsedEvent, candidates: List<TransactionEntity>): TransactionEntity? {
        if (incoming.cardLast4 == null || incoming.confidence < 70 || incoming.originalCurrency != "CNY") return null
        val account = if (incoming.transferSubType == TransferSubType.WECHAT_WITHDRAW) {
            if (accountingEngine.verifiedAccount(incoming) == null || incoming.feeCents !in 0 until incoming.baseAmountCents) return null
            withdrawalCard(incoming) ?: return null
        } else accountingEngine.verifiedAccount(incoming) ?: return null
        if (incoming.transferSubType == TransferSubType.WECHAT_WITHDRAW) {
            return candidates.singleOrNull { tx ->
                tx.status == TransactionStatus.BOOKED && tx.type == TransactionType.INCOME && tx.accountId == account.id && tx.channel == "微信" &&
                    tx.evidence.any { it.merchant.orEmpty().contains("提现") } &&
                    tx.baseAmountCents == incoming.baseAmountCents - incoming.feeCents
            }
        }
        if (incoming.source.isBankSource() && incoming.direction == TransactionType.INCOME &&
            incoming.rawContent.contains("提现") && paymentChannel(incoming.rawContent) == "微信") {
            return candidates.singleOrNull { tx ->
                tx.transferSubType == TransferSubType.WECHAT_WITHDRAW && tx.targetAccountId == account.id &&
                    tx.baseAmountCents == incoming.baseAmountCents && tx.status == TransactionStatus.BOOKED
            }
        }
        return null
    }

    private suspend fun handleWithdrawalMerge(
        incoming: ParsedEvent,
        existingTx: TransactionEntity,
        classifier: CategoryClassifier,
        realtimeDebounceWindowMs: Long,
        autoTagId: String?
    ): IngestionOutcome {
        val isDelayed = abs(incoming.occurredAt - existingTx.occurredAt) > realtimeDebounceWindowMs
        val now = System.currentTimeMillis()
        val existingSources = existingSourcesOf(existingTx)
        val linkedPlan = store.attachedPlan(existingTx.id)

        // Case A: Existing is already WECHAT_WITHDRAW TRANSFER; incoming is the bank inflow confirmation
        if (existingTx.type == TransactionType.TRANSFER &&
            existingTx.transferSubType == TransferSubType.WECHAT_WITHDRAW
        ) {
            val bankAccount = accountingEngine.resolveAccount(incoming)
            if (linkedPlan != null && existingTx.targetAccountId != bankAccount.id) {
                return createNewTransaction(incoming, classifier, autoTagId, possible = listOf(existingTx))
            }
            val updated = existingTx.copy(
            evidence = existingTx.evidence + incoming.proof(),
            channel = existingTx.channel ?: incoming.proof().channel,
            reviewReason = null,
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

            if (incoming.trustedBalanceTime && incoming.reportedBalanceCents != null) {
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
        if (linkedPlan != null) {
            return createNewTransaction(incoming, classifier, autoTagId, possible = listOf(existingTx))
        }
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
            evidence = existingTx.evidence + incoming.proof(),
            channel = existingTx.channel ?: incoming.proof().channel,
            reviewReason = null,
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
            evidence = existingTx.evidence + incoming.proof(),
            channel = existingTx.channel ?: incoming.proof().channel,
            reviewReason = null,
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

        if (incoming.trustedBalanceTime && incoming.reportedBalanceCents != null) {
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

    private suspend fun mergeIntoExistingTransaction(
        incoming: ParsedEvent,
        existingTx: TransactionEntity,
        classifier: CategoryClassifier,
        realtimeDebounceWindowMs: Long,
        autoTagId: String? = null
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
        if (store.attachedPlan(existingTx.id) != null &&
            (accountChanged ||
                existingTx.type != incoming.direction ||
                !existingTx.originalCurrency.equals(incoming.originalCurrency, ignoreCase = true) ||
                existingTx.baseAmountCents != incoming.baseAmountCents)
        ) {
            return createNewTransaction(incoming, classifier, autoTagId, possible = listOf(existingTx))
        }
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

        val incomingProof = incoming.proof()
        val sameSourceRefreshIndex = if (incoming.source in existingSources) {
            existingTx.evidence.indexOfLast {
                it.source == incomingProof.source &&
                    (incomingProof.order == null || it.order == null || it.order == incomingProof.order)
            }
        } else -1
        val isSameSourceRefresh = sameSourceRefreshIndex >= 0
        val nextEvidence = if (isSameSourceRefresh) {
            val prev = existingTx.evidence[sameSourceRefreshIndex]
            val coalesced = prev.copy(
                order = prev.order ?: incomingProof.order,
                merchant = if (incomingProof.merchant.isNullOrBlank()) prev.merchant else incomingProof.merchant,
                last4 = prev.last4 ?: incomingProof.last4,
                channel = prev.channel ?: incomingProof.channel,
                rowKey = prev.rowKey ?: incomingProof.rowKey,
                reportedBalance = incomingProof.reportedBalance ?: prev.reportedBalance,
                institution = prev.institution ?: incomingProof.institution,
                instrument = prev.instrument ?: incomingProof.instrument,
                rawDirection = prev.rawDirection ?: incomingProof.rawDirection,
                business = prev.business ?: incomingProof.business,
                sourceStatus = incomingProof.sourceStatus ?: prev.sourceStatus,
                merchantOrder = prev.merchantOrder ?: incomingProof.merchantOrder,
                feeCents = incomingProof.feeCents ?: prev.feeCents,
                eventKey = prev.eventKey ?: incomingProof.eventKey
            )
            existingTx.evidence.toMutableList().apply { set(sameSourceRefreshIndex, coalesced) }
        } else {
            existingTx.evidence + incomingProof
        }
        val nextSourceCount = if (isSameSourceRefresh) {
            existingTx.sourceCount.coerceAtLeast(1)
        } else {
            existingTx.sourceCount + 1
        }

        val updated = existingTx.copy(
            evidence = nextEvidence,
            channel = existingTx.channel ?: incomingProof.channel,
            reviewReason = null,
            title = resolvedTitle,
            merchant = resolvedMerchant,
            accountId = resolvedAccountId,
            categoryId = resolvedCategoryId,
            autoNote = mergedNote, // NEVER touches existingTx.userNote!
            confidence = maxOf(existingTx.confidence, incoming.confidence, 96),
            sourceCount = nextSourceCount,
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
        if (incoming.trustedBalanceTime && incoming.reportedBalanceCents != null && calibrationAccountId != null) {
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
        autoTagId: String?,
        possible: List<TransactionEntity>
    ): IngestionOutcome {
        val now = System.currentTimeMillis()
        val account = accountingEngine.resolveAccount(parsed)

        val verified = accountingEngine.verifiedAccount(parsed)
        val withdrawalTarget = if (parsed.transferSubType == TransferSubType.WECHAT_WITHDRAW) withdrawalCard(parsed) else null
        // Special case: WeChat withdrawal with fee arriving standalone first
        if (parsed.direction == TransactionType.TRANSFER &&
            parsed.transferSubType == TransferSubType.WECHAT_WITHDRAW &&
            verified != null && parsed.originalCurrency == "CNY" && parsed.confidence >= 70 && withdrawalTarget != null && possible.isEmpty() && parsed.feeCents in 0 until parsed.baseAmountCents
        ) {
            val gross = parsed.baseAmountCents
            val fee = parsed.feeCents.coerceIn(0L, gross)
            val net = (gross - fee).coerceAtLeast(0L)
            val targetAcc = withdrawalTarget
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
                evidence = listOf(parsed.proof()), channel = "微信",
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

        val targetAcc = if (parsed.transferSubType == TransferSubType.WECHAT_WITHDRAW) null else if (parsed.direction == TransactionType.TRANSFER) {
            val targetLast4 = if (
                parsed.transferSubType == TransferSubType.WECHAT_WITHDRAW ||
                (parsed.transferSubType == TransferSubType.INVESTMENT_TRANSFER && parsed.accountHint == "投资理财")
            ) {
                parsed.cardLast4
            } else null
            accountingEngine.resolveTargetAccount(parsed.targetAccountHint, targetLast4)
                ?.takeIf { it.id != account.id }
        } else null

        val reason = when {
            verified == null -> ReviewReasonCodec.encode(ReviewReasonKind.NEEDS_ACCOUNT)
            parsed.transferSubType == TransferSubType.CREDIT_CARD_REPAY -> ReviewReasonCodec.encode(ReviewReasonKind.REPAY_PARTIES)
            parsed.direction == TransactionType.TRANSFER && targetAcc == null -> ReviewReasonCodec.encode(ReviewReasonKind.TRANSFER_ACCOUNTS_MISSING)
            parsed.confidence < 70 || parsed.baseAmountCents <= 0 -> ReviewReasonCodec.encode(ReviewReasonKind.AMOUNT_OR_DIRECTION)
            parsed.originalCurrency != "CNY" -> ReviewReasonCodec.encode(ReviewReasonKind.SETTLEMENT_AMOUNT)
            possible.isNotEmpty() -> ReviewReasonCodec.encode(ReviewReasonKind.POSSIBLE_DUPLICATE_OR_MISMATCH)
            else -> null
        }
        val status = if (reason == null) TransactionStatus.BOOKED else TransactionStatus.PENDING_REVIEW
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
            evidence = listOf(parsed.proof()),
            channel = parsed.proof().channel,
            reviewReason = reason,
            candidateId = possible.singleOrNull()?.id,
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
            if (parsed.trustedBalanceTime && parsed.reportedBalanceCents != null && calibrationAccountId != null) {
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
                rawTitle = parsed.source.displayName,
                rawContent = "仅保留结构化凭据",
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

    suspend fun splitMergedTransaction(transactionId: String, expectedVersion: Long? = null): List<TransactionEntity> = store.atomic {
        val tx = store.getTransactionById(transactionId) ?: return@atomic emptyList()
        if (expectedVersion != null) {
            require(tx.syncVersion == expectedVersion) { "流水已更新，请刷新核对" }
        }
        if (tx.evidence.size < 2 || tx.type == TransactionType.TRANSFER) return@atomic emptyList()
        val plan = store.attachedPlan(tx.id)
        if (plan != null && plan.seriesId != null) {
            throw IllegalArgumentException("周期已推进，请先核对后续期次，无法直接拆分关联流水")
        }
        if (plan != null && plan.id == tx.id) {
            throw IllegalArgumentException("该流水由单次计划直接补记，无法直接拆分")
        }
        // Extra messages are evidence, never new debits until reviewed independently.
        store.relink(tx.id,null)
        val first = tx.evidence.first()
        store.upsertTransaction(tx.copy(evidence = listOf(first), sourceCount = 1, mergedSources = first.source,
            externalOrderNo = first.order, channel = first.channel, syncVersion = tx.syncVersion + 1))
        tx.evidence.drop(1).map { proof ->
            val pending = tx.copy(id = UUID.randomUUID().toString(), syncId = UUID.randomUUID().toString(),
                status = TransactionStatus.PENDING_REVIEW, reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SPLIT_SOURCE),
                occurredAt = proof.time, fundsAt=null,sourceAt=null,sourceDateOnly=null,dateOnly=proof.dateOnly, sourceCount = 1, mergedSources = proof.source, channel = proof.channel,
                merchant = proof.merchant, externalOrderNo = proof.order, evidence = listOf(proof),
                baseAmountCents = proof.amount, originalAmountCents = proof.amount, userNote = "",
                relatedTransactionId = null, candidateId = tx.id, reconciled = false, autoNote = "拆分待核对")
            store.upsertTransaction(pending)
            pending
        }
    }

    suspend fun mergeTransactionsManually(primaryId: String, secondaryId: String): TransactionEntity? = store.atomic {
        if (primaryId == secondaryId) return@atomic null
        val a = store.getTransactionById(primaryId) ?: return@atomic null
        val b = store.getTransactionById(secondaryId) ?: return@atomic null
        if (mergeBlock(a,b) != null) return@atomic null
        val swap = (a.status != TransactionStatus.BOOKED && b.status == TransactionStatus.BOOKED) ||
            (a.unknownAccount && !b.unknownAccount)
        val primary = if (swap) b else a
        val secondary = if (swap) a else b
        val primaryPlan = store.attachedPlan(primary.id)
        val secondaryPlan = store.attachedPlan(secondary.id)
        if (primaryPlan != null && secondaryPlan != null) return@atomic null
        val activePlan = primaryPlan ?: secondaryPlan
        if (store.getRelatedTransactions(secondary.id).isNotEmpty()) return@atomic null
        if (statementPair(primary,secondary)) {
            if (store.getRelatedTransactions(primary.id).isNotEmpty() || primary.coverage != null ||
                secondary.coverage != null || primary.userNote.isNotBlank() || primary.relatedTransactionId != null &&
                primary.type != secondary.type) return@atomic null
            val updated = secondary.copy(id = primary.id, syncId = primary.syncId, userConfirmed = true,
                status = TransactionStatus.BOOKED, candidateId = null, reviewReason = null,
                relatedTransactionId = primary.relatedTransactionId,
                evidence = primary.evidence + secondary.evidence, sourceCount = 2,
                syncVersion = primary.syncVersion+1, updatedAt = System.currentTimeMillis())
            if (activePlan != null && !activePlan.acceptsLinkedTransaction(updated)) return@atomic null
            if (updated.postings().any { p -> store.getAccounts().none { it.id == p.accountId && !it.isArchived } })
                return@atomic null
            if (updated.dateOnly && updated.fundsAt == null && updated.coverage == null &&
                hasSameDayCalibration(store, updated.occurredAt, updated.accountId, updated.targetAccountId))
                return@atomic null
            store.setTransactionTags(primary.id,(store.getTagIdsForTransaction(primary.id)+store.getTagIdsForTransaction(secondary.id)).distinct())
            accountingEngine.applyBalanceEffect(primary,true)
            store.relink(secondary.id,primary.id)
            accountingEngine.softDeleteTransaction(secondary.id)
            store.upsertTransaction(updated)
            accountingEngine.applyBalanceEffect(updated)
            return@atomic updated
        }
        if (primary.userConfirmed && primary.evidence.size > 1 && secondary.evidence.any { p ->
                p.rowKey != null && primary.evidence.any { it.rowKey != null && it.platform == p.platform }
            }) return@atomic null
        val funded = !primary.unknownAccount && store.getAccounts().any { it.id == primary.accountId }
        val ready = funded && listOf(primary,secondary).all {
            it.status == TransactionStatus.BOOKED || it.unknownAccount ||
                it.isMergeableDuplicateReview
        }
        if (primary.status == TransactionStatus.BOOKED && !ready) return@atomic null
        val now = System.currentTimeMillis()
        val primaryDateOnly = DuplicateDetector.isLikelyDateOnly(primary)
        val secondaryDateOnly = DuplicateDetector.isLikelyDateOnly(secondary)
        val preferSecondaryMeta = primaryDateOnly && !secondaryDateOnly

        val resolvedOccurredAt = if(primary.sourceAt!=null) primary.occurredAt else if (preferSecondaryMeta) secondary.occurredAt else primary.occurredAt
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
            userConfirmed = ready,
            status = if (ready) TransactionStatus.BOOKED else TransactionStatus.PENDING_REVIEW,
            reviewReason = if (ready) null else if (!funded) ReviewReasonCodec.encode(ReviewReasonKind.NEEDS_ACCOUNT) else ReviewReasonCodec.encode(ReviewReasonKind.MERGE_EVIDENCE),
            candidateId = null, relatedTransactionId = primary.relatedTransactionId ?: secondary.relatedTransactionId,
            dateOnly = primaryDateOnly && secondaryDateOnly,
            evidence = (primary.evidence + secondary.evidence).distinct(),
            channel = primary.channel ?: secondary.channel,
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
        if (activePlan != null && (!ready || !activePlan.acceptsLinkedTransaction(updatedPrimary))) {
            return@atomic null
        }
        val effectChanged = primary.status != updatedPrimary.status || primary.occurredAt != updatedPrimary.occurredAt
        if (effectChanged && updatedPrimary.status == TransactionStatus.BOOKED &&
            updatedPrimary.dateOnly && updatedPrimary.fundsAt == null && updatedPrimary.coverage == null &&
            hasSameDayCalibration(store, updatedPrimary.occurredAt, updatedPrimary.accountId, updatedPrimary.targetAccountId)
        ) {
            return@atomic null
        }
        store.setTransactionTags(primary.id, (store.getTagIdsForTransaction(primary.id) + store.getTagIdsForTransaction(secondary.id)).distinct())
        val secondaryEvents = store.getRawEventsForTransaction(secondary.id)
        for (ev in secondaryEvents) {
            store.upsertRawEvent(ev.copy(transactionId = primary.id, isMerged = true, updatedAt = now))
        }
        store.relink(secondary.id,primary.id)
        accountingEngine.softDeleteTransaction(secondary.id)
        if (effectChanged) {
            accountingEngine.applyBalanceEffect(primary, true)
            accountingEngine.applyBalanceEffect(updatedPrimary)
        }
        store.upsertTransaction(updatedPrimary)
        updatedPrimary
    }
}
