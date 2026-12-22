package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.CategoryClassifier
import com.howmuch.app.domain.model.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

const val FEE_REVIEW = "请核实提现手续费口径"

data class ReconciledMatchedItem(val row: ImportedBillRow, val existingTransactionId: String)

data class BillDecision(
    val row: ImportedBillRow,
    val evidence: SourceEvidence,
    val account: AccountEntity?,
    val matchedId: String? = null,
    val candidate: String? = null,
    val problem: String? = null,
    val problemKind: ImportProblemKind? = null,
    val cutoff: BalanceCalibrationLogEntity? = null,
    val replay: Boolean = false,
    val version: Long? = null,
    val walletId: String? = null,
    val superseded: Map<String,Long> = emptyMap(),
    val alternatives: List<String> = emptyList()
)

data class ReconciliationPreview(val lines: List<BillDecision>, val digest: String, val offers: List<BindingOffer> = emptyList()) {
    val matched = lines.mapNotNull { l -> l.matchedId?.let { ReconciledMatchedItem(l.row, it) } }
    val missing = lines.filter { it.matchedId == null && !it.replay }.map { it.row }
}

internal fun digestOf(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }

@Singleton
class BillImportReconciler @Inject constructor(
    private val store: AccountingStore,
    private val accountingEngine: AccountingEngine
) {
    private val mutex = Mutex()

    suspend fun bind(offer: BindingOffer, id: String, preview: ReconciliationPreview): ReconciliationPreview = store.atomic {
        val selected = offer.choices.single { it.id == id }
        val current = store.getAccounts()
        require(selected in current && current.none { it.type == offer.kind &&
            institutionKey(it.institution) == offer.institution && it.cardLast4 == offer.last4 }) { "账户已变更，请刷新" }
        store.upsertAccount(selected.copy(cardLast4 = offer.last4, updatedAt = System.currentTimeMillis(),
            syncVersion = selected.syncVersion + 1))
        preview(preview.lines.map { it.row }, preview.digest)
    }

    // A small amount group is faster to check directly than to convert every date.
    // Final eligibility always uses the same exact predicates, even at the threshold.
    private class Candidates(private val planned:Boolean=false) {
        private val groups=hashMapOf<Long,MutableList<TransactionEntity>>()
        private val days=hashMapOf<Long,Map<java.time.LocalDate,List<TransactionEntity>>>()
        fun add(tx:TransactionEntity) {
            groups.getOrPut(tx.baseAmountCents) { mutableListOf() }.add(tx)
        }
        fun around(amount:Long,stamp:Long):List<TransactionEntity> {
            val group=groups[amount] ?: return emptyList()
            if(group.size<=16) return group
            val index=days.getOrPut(amount) {
                group.groupBy { (if(planned) it.occurredAt else it.sourceAt ?: it.occurredAt).ledgerDate() }
            }
            val day=stamp.ledgerDate()
            val radius=if(planned) 2L else 1L
            return (-radius..radius).flatMap { index[day.plusDays(it)].orEmpty() }
        }
    }

    suspend fun preview(rows: List<ImportedBillRow>, digest: String = digestOf(rows.toString().toByteArray())): ReconciliationPreview {
        // Keep the original predicates below: day buckets only bound the search.
        val paidPlans=Candidates(planned=true)
        store.bookedPlans().forEach(paidPlans::add)
        val existing = store.importCandidates(rows)
        val protectedIds = store.protectedTransactionIds(existing.map { it.id })
        val accounts = store.getAccounts().filterNot { it.isArchived || it.deletedAt != null }
        val logs = store.getCalibrationLogs()
        val wallet = accounts.singleOrNull { it.type == AccountType.WECHAT }
        // Only allocate lookup buckets for keys this file can actually request.
        val amounts=rows.mapTo(hashSetOf(0L)) { it.amountCents }
        val orderNumbers=rows.mapNotNullTo(hashSetOf()) { it.externalOrderNo?.trim() }
        val rowIds=hashMapOf<String,TransactionEntity>()
        val identities=hashMapOf<String,TransactionEntity>()
        val byAmount=Candidates()
        val byOrder=hashMapOf<String,MutableList<TransactionEntity>>()
        val prefix="$digest/"
        for(tx in existing) {
            if(tx.baseAmountCents in amounts && tx.deletedAt==null && tx.status!=TransactionStatus.IGNORED) {
                byAmount.add(tx)
            }
            fun indexOrder(number:String?) {
                if(number==null || number !in orderNumbers) return
                val hits=byOrder.getOrPut(number) { mutableListOf() }
                if(hits.lastOrNull()!==tx) hits.add(tx)
            }
            for(e in tx.evidence) {
                e.rowKey?.takeIf { it.startsWith(prefix) }?.let { rowIds[it]=tx }
                e.eventKey?.let { identities.putIfAbsent(it,tx) }
                indexOrder(e.order)
            }
            indexOrder(tx.externalOrderNo)
        }
        val occurrences = mutableMapOf<String,Int>()
        val used = mutableSetOf<String>()
        val numbers = mutableSetOf<List<String?>>()
        val result = arrayOfNulls<BillDecision>(rows.size)
        for (i in rows.indices.sortedBy { rows[it].externalOrderNo.isNullOrBlank() }) {
            val row = rows[i]
            val key = "$digest/$i"
            val account = row.instrumentAccount(accounts)
            val platform = when {
                "微信" in row.sourceLabel -> "WECHAT"
                "支付宝" in row.sourceLabel -> "ALIPAY"
                "招商" in row.sourceLabel || "招行" in row.sourceLabel -> "CMB"
                "工商" in row.sourceLabel -> "ICBC"
                else -> row.sourceLabel
            }
            val order = row.externalOrderNo?.trim()?.takeUnless { it in setOf("", "/", "-", "无") }
            val bank = platform in setOf("CMB","ICBC")
            val identity = if (bank && order == null && row.statementBalance != null && row.cardLast4 != null) {
                val hash = digestOf(listOf(platform,row.cardLast4,row.paymentMethod,row.occurredAt,row.type,row.amountCents,
                    row.statementBalance,row.merchant,row.description).toString().toByteArray())
                val ordinal = occurrences.getOrDefault(hash,0)
                occurrences[hash] = ordinal+1
                "$hash/$ordinal"
            } else null
            val proof = SourceEvidence("BILL_IMPORT", platform, order, row.occurredAt, row.amountCents,
                row.merchant, row.cardLast4, paymentChannel(platform) ?: paymentChannel(row.description + row.merchant),
                !row.hasTimeOfDay, key, row.statementBalance, institutionKey(row.sourceLabel+" "+row.paymentMethod),
                row.paymentMethod, row.rawDirection, row.business, row.sourceStatus, row.merchantOrder, row.feeCents, identity)
            val current = BillDecision(row, proof, account)
            fun orders(t: TransactionEntity) = t.evidence.filter { it.platform == platform }.mapNotNull { it.order } +
                listOfNotNull(t.externalOrderNo.takeIf { t.evidence.isEmpty() && t.mergedSources.contains(platform) })
            val sameOrder = byOrder[order].orEmpty().filter { tx -> order != null && order in orders(tx) }
            val replay = rowIds[key] ?: identities[identity] ?: sameOrder.firstOrNull { tx ->
                tx.evidence.any { e -> e.rowKey != null && e.platform == platform && e.order == order &&
                    e.amount == row.amountCents && e.time == row.occurredAt && e.last4 == row.cardLast4 &&
                    (e.rawDirection == null || e.rawDirection == row.rawDirection) }
            }
            if (replay != null) {
                // A postponed fee can only be resolved by explicitly reopening the original
                // statement. No other replay may change the ledger or duplicate evidence.
                val resumeFee = row.wechatTransfer() && row.business == "零钱提现" &&
                    (row.feeCents ?: 0) > 0 && account?.type == AccountType.DEBIT_CARD && wallet != null &&
                    replay.deletedAt == null && replay.status == TransactionStatus.PENDING_REVIEW &&
                    (replay.isWithdrawalFeeReview || replay.unknownAccount) &&
                    replay.evidence.singleOrNull() == proof && !replay.userConfirmed && replay.syncVersion <= 2 &&
                    replay.userNote.isBlank() && replay.candidateId == null &&
                    (replay.unknownAccount || replay.accountId == wallet.id && replay.targetAccountId == account.id)
                result[i] = if (resumeFee) current.copy(matchedId = replay.id, replay = true,
                    problem = ReviewReasonCodec.encode(ReviewReasonKind.WITHDRAWAL_FEE),
                    problemKind = ImportProblemKind.WITHDRAWAL_FEE,
                    walletId = wallet?.id, version = replay.syncVersion)
                else current.copy(matchedId = replay.id, replay = true)
                continue
            }
            val placeholder = if (platform == "WECHAT" && row.type == TransactionType.INCOME && order != null &&
                row.hasTimeOfDay && account?.type == AccountType.WECHAT) {
                byAmount.around(0L,row.occurredAt).filter { tx -> tx.type == row.type &&
                    tx.status == TransactionStatus.PENDING_REVIEW && tx.accountId == account.id &&
                        tx.merchant == row.merchant && row.merchant.isNotBlank() &&
                        abs((tx.sourceAt ?: tx.occurredAt) - row.occurredAt) <= 15 * 60_000L &&
                        listOf("红包","转账").any { it in tx.title && it in row.description }
                }
            } else emptyList()
            val isWithdrawal = row.wechatTransfer() && row.business == "零钱提现"
            val outgoing = row.type == TransactionType.EXPENSE || row.wechatTransfer() && !isWithdrawal
            val nearby = byAmount.around(row.amountCents,row.occurredAt).filter { tx ->
                val cashSide = account != null && tx.targetAccountId == account.id
                val cardMatches = account == null || tx.accountId == account.id || cashSide ||
                    (tx.unknownAccount && tx.evidence.any { it.last4 == row.cardLast4 })
                val opposite = if (tx.type == TransactionType.TRANSFER) cashSide else
                    tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND
                cardMatches && (tx.type == row.type || (tx.dateOnly || !row.hasTimeOfDay) && opposite != outgoing) &&
                    (order == null || orders(tx).isEmpty() || order in orders(tx)) &&
                    (if (tx.dateOnly || !row.hasTimeOfDay) DuplicateDetector.isSameChinaDay(tx.sourceAt ?: tx.occurredAt, row.occurredAt)
                    else abs((tx.sourceAt ?: tx.occurredAt) - row.occurredAt) <= 5 * 60_000L)
            }
            val planned=paidPlans.around(row.amountCents,row.occurredAt).filter {
                it.type==row.type && it.accountId==account?.id && it.originalCurrency=="CNY" &&
                    java.time.temporal.ChronoUnit.DAYS.between(it.occurredAt.ledgerDate(),row.occurredAt.ledgerDate()) in -2L..2L
            }
            val possible = sameOrder.ifEmpty { placeholder }.ifEmpty { nearby }.ifEmpty { planned }
            val duplicateNumber = order != null && !numbers.add(listOf(platform, account?.id, order))
            val found = possible.singleOrNull()?.takeIf { tx ->
                tx !in planned && tx.deletedAt == null && tx.type == row.type && tx.id !in used && !duplicateNumber &&
                    account?.id == tx.accountId &&
                    (tx in placeholder || (tx.status == TransactionStatus.BOOKED &&
                        tx.originalCurrency == "CNY" && tx.baseAmountCents == row.amountCents &&
                        (tx in sameOrder || (row.hasTimeOfDay && !tx.dateOnly &&
                            proof.channel != null && (proof.channel == tx.channel ||
                                (tx.channel == null && ((platform == "ALIPAY" && account.type == AccountType.ALIPAY) ||
                                    (platform == "WECHAT" && account.type == AccountType.WECHAT)))) &&
                            proof.merchant.merchantKey() != null && proof.merchant.merchantKey() == tx.merchant.merchantKey() &&
                            tx.evidence.none { it.platform == platform && it.rowKey != null }))))
            }
            if (found != null) {
                used += found.id
                result[i] = current.copy(matchedId = found.id, version = found.syncVersion)
                continue
            }
            val cutoff = logs.filter { it.accountId == account?.id && (it.occurredAt >= row.occurredAt ||
                (!row.hasTimeOfDay && DuplicateDetector.isSameChinaDay(it.occurredAt,row.occurredAt))) }.minByOrNull { it.occurredAt }
            // A bank statement anchors cash. Move only untouched automatic platform imports
            // to review. The preview lists every affected row, including many-to-many groups.
            val anchor = bank && !row.hasTimeOfDay && account != null && cutoff == null &&
                row.type != TransactionType.TRANSFER && sameOrder.isEmpty() && possible.isNotEmpty() &&
                possible.all { tx ->
                    tx.id !in protectedIds &&
                    !tx.userConfirmed && tx.userNote.isBlank() && tx.separateDecisions == null &&
                        tx.coverage == null && tx.originalCurrency == "CNY" && !tx.unknownAccount &&
                        tx.evidence.singleOrNull()?.let { it.source == "BILL_IMPORT" &&
                            it.platform in setOf("WECHAT","ALIPAY") && it.rawDirection != null } == true
                }
            val linked = if (anchor) possible.filter { it.status == TransactionStatus.BOOKED } else emptyList()
            val transfer = row.wechatTransfer() && account?.type == AccountType.DEBIT_CARD && wallet != null
            val reasonPair: Pair<ImportProblemKind, ReviewReasonKind>? = when {
                row.amountCents <= 0L -> ImportProblemKind.INVALID_AMOUNT to ReviewReasonKind.INVALID_AMOUNT
                account == null -> ImportProblemKind.NEEDS_ACCOUNT to ReviewReasonKind.NEEDS_ACCOUNT
                duplicateNumber || possible.isNotEmpty() && !anchor -> ImportProblemKind.DUPLICATE_OR_CONFLICT to ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT
                row.type == TransactionType.TRANSFER && !transfer -> ImportProblemKind.TRANSFER_ACCOUNTS_MISSING to ReviewReasonKind.TRANSFER_ACCOUNTS_MISSING
                isWithdrawal && (row.feeCents ?: 0) > 0 -> ImportProblemKind.WITHDRAWAL_FEE to ReviewReasonKind.WITHDRAWAL_FEE
                cutoff != null && !row.hasTimeOfDay && DuplicateDetector.isSameChinaDay(cutoff.occurredAt,row.occurredAt) -> ImportProblemKind.SAME_DAY_ORDER_UNKNOWN to ReviewReasonKind.SAME_DAY_ORDER_UNKNOWN
                else -> null
            }
            result[i] = current.copy(
                problem = reasonPair?.let { ReviewReasonCodec.encode(it.second) },
                problemKind = reasonPair?.first,
                candidate = if (anchor) null else possible.singleOrNull()?.id,
                cutoff = cutoff, walletId = wallet?.id.takeIf { transfer }, superseded = linked.associate { it.id to it.syncVersion },
                alternatives = if (anchor) emptyList() else possible.map { it.id }.sorted()
            )
        }
        return ReconciliationPreview(result.requireNoNulls().toList(), digest, bindingOffers(rows,accounts))
    }

    suspend fun applyReconciliation(
        preview: ReconciliationPreview,
        classifier: CategoryClassifier,
        importMissing: Boolean = true,
        covered: Map<String, Boolean> = emptyMap(),
        feeIncluded: Boolean? = null,
        progress: (Int) -> Unit = {}
    ): Pair<Int, Int> = mutex.withLock {
        store.atomic {
            val fresh = preview(preview.lines.map { it.row }, preview.digest)
            fun skip(line: BillDecision) = line.replay && (line.problemKind != ImportProblemKind.WITHDRAWAL_FEE || feeIncluded == null)
            if (fresh.lines.all(::skip)) return@atomic 0 to 0
            require(fresh.lines == preview.lines) { "账本已变化，请重新预览" }
            var reconciled = 0
            var imported = 0
            val accounts = store.getAccounts()
            val fallback = accounts.first().id
            val buffered = ImportBalances(store,accounts,store.getCalibrationLogs())
            val postingEngine = AccountingEngine(buffered)
            val moved = mutableSetOf<String>()
            val refunds = mutableListOf<TransactionEntity>()
            val returned = mutableListOf<TransactionEntity>()
            val batch = (classifier as? LocalRuleCategoryClassifier)?.forImport() ?: classifier
            for ((index,line) in fresh.lines.withIndex()) {
                if (index % 25 == 0) progress(index)
                if (skip(line)) continue
                val row = line.row
                val existing = line.matchedId?.let { requireNotNull(store.getTransactionById(it)) }
                if (existing == null && !importMissing) continue
                if (!line.replay && existing != null && existing.baseAmountCents > 0) {
                    store.upsertTransaction(existing.copy(reconciled = true,
                        externalOrderNo = existing.externalOrderNo ?: line.evidence.order,
                        evidence = existing.evidence + line.evidence, sourceCount = existing.sourceCount + 1,
                        channel = existing.channel ?: line.evidence.channel,
                        mergedSources = (existing.mergedSources.split(",") + "BILL_IMPORT").distinct().joinToString(","),
                        syncVersion = existing.syncVersion + 1, updatedAt = System.currentTimeMillis()))
                    reconciled++
                    continue
                }
                for (id in line.superseded.keys) {
                    if (!moved.add(id)) continue
                    require(store.attachedPlan(id) == null && store.getRelatedTransactions(id).isEmpty()) {
                        "流水已关联计划或退款，请重新预览"
                    }
                    val old = requireNotNull(store.getTransactionById(id))
                    require(old.syncVersion == line.superseded[id])
                    postingEngine.applyBalanceEffect(old,true)
                    store.upsertTransaction(old.copy(status = TransactionStatus.PENDING_REVIEW,
                        reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT), relatedTransactionId = null,
                        updatedAt = System.currentTimeMillis(), syncVersion = old.syncVersion+1))
                }
                val withdrawal = row.wechatTransfer() && row.business == "零钱提现" && line.walletId != null
                val accountId = if (withdrawal) requireNotNull(line.walletId) else line.account?.id ?: fallback
                val targetId = if (withdrawal) line.account?.id else line.walletId
                val choice = line.cutoff?.let { covered[it.id] }
                val problem = line.problem?.takeUnless {
                    line.problemKind == ImportProblemKind.SAME_DAY_ORDER_UNKNOWN && choice != null ||
                        line.problemKind == ImportProblemKind.WITHDRAWAL_FEE && feeIncluded != null
                }
                val fee = if (withdrawal && problem == null) row.feeCents ?: 0L else 0L
                val net = if (feeIncluded == true) row.amountCents - fee else row.amountCents
                require(net > 0 && fee >= 0) { "提现净额无效，请核对手续费" }
                val repay = row.type == TransactionType.TRANSFER && line.account?.type == AccountType.CREDIT_CARD
                val category = if (row.type == TransactionType.TRANSFER) null else existing?.categoryId ?:
                    batch.classify(row.merchant, row.description, row.type, row.amountCents).categoryId
                val base = existing ?: TransactionEntity(type = row.type, title = row.merchant,
                    accountId = accountId, occurredAt = row.occurredAt, originalAmountCents = row.amountCents,
                    baseAmountCents = row.amountCents, mergedSources = "BILL_IMPORT", sourceCount = 0)
                val tx = base.copy(
                    type = row.type, title = row.merchant, merchant = row.merchant,
                    accountId = accountId, targetAccountId = targetId,
                    transferSubType = when {
                        repay -> TransferSubType.CREDIT_CARD_REPAY
                        withdrawal -> TransferSubType.WECHAT_WITHDRAW
                        row.type == TransactionType.TRANSFER -> TransferSubType.GENERAL_TRANSFER
                        else -> null
                    },
                    status = if (problem == null) TransactionStatus.BOOKED else TransactionStatus.PENDING_REVIEW,
                    reviewReason = problem, candidateId = line.candidate, categoryId = category,
                    coverage = line.cutoff?.let { if (choice == false) "AFTER:" + it.id else if (choice == true) "BEFORE:" + it.id else null },
                    originalAmountCents = net, baseAmountCents = net,
                    occurredAt = if(base.sourceAt!=null) base.occurredAt else row.occurredAt, dateOnly = if(base.sourceAt!=null) base.dateOnly else !row.hasTimeOfDay, externalOrderNo = line.evidence.order,
                    autoNote = listOfNotNull(row.sourceLabel, row.paymentMethod, row.description,
                        if (row.hasTimeOfDay) null else "纯日期流水(无时分秒)").joinToString(" · "),
                    reconciled = true, evidence = if (line.replay) base.evidence else base.evidence + line.evidence,
                    sourceCount = if (line.replay) base.sourceCount else base.sourceCount + 1,
                    channel = line.evidence.channel, mergedSources = (base.mergedSources.split(",") + "BILL_IMPORT").distinct().joinToString(","),
                    syncVersion = base.syncVersion + 1, updatedAt = System.currentTimeMillis())
                store.upsertTransaction(tx)
                postingEngine.applyBalanceEffect(tx)
                if (fee > 0) {
                    val charge = TransactionEntity(type = TransactionType.EXPENSE, title = "微信提现手续费",
                        originalAmountCents = fee, baseAmountCents = fee, occurredAt = tx.occurredAt,
                        accountId = accountId, relatedTransactionId = tx.id, categoryId = SeedData.CAT_EXPENSE_FEE,
                        mergedSources = "BILL_IMPORT")
                    store.upsertTransaction(charge)
                    postingEngine.applyBalanceEffect(charge)
                }
                if (tx.type == TransactionType.EXPENSE && tx.status == TransactionStatus.BOOKED &&
                    row.sourceStatus.orEmpty().contains("退")) returned += tx
                if (tx.type == TransactionType.REFUND && tx.status == TransactionStatus.BOOKED) refunds += tx
                if (existing == null) imported++ else reconciled++
            }
            buffered.flush()
            refunds.sortedBy { it.occurredAt }.forEach { accountingEngine.findAndLinkRefundTarget(it) }
            accountingEngine.revisitRefunds(returned)
            progress(fresh.lines.size)
            reconciled to imported
        }
    }
}
