package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.*

data class RepairChange(val before: TransactionEntity, val after: TransactionEntity, val why: String)
data class RepairPlan(
    val changes: List<RepairChange>,
    val impacts: List<String>,
    val skipped: Map<String, Int>,
    val protected: List<String>,
    val original: ReconciliationPreview?
)

/** Only repairs existing rows. A reselected file may supply missing facts, never new transactions. */
class HistoryRepair(private val store: AccountingStore) {
    suspend fun scan(original: ReconciliationPreview? = null): RepairPlan {
        val accounts = store.getAccounts().filterNot { it.isArchived }
        val logs = store.getCalibrationLogs()
        val rows = store.getAllTransactions().sortedBy { it.id }
        val byAmount = rows.groupBy { it.baseAmountCents }
        val tagged = store.getAllTagCrossRefs().map { it.transactionId }.toSet()
        val referenced = rows.mapNotNull { it.relatedTransactionId }.toSet()
        val linkedPlans = store.linkedTransactionIds(rows.map { it.id })
        val source = original?.lines.orEmpty().filter { it.replay }.associateBy { it.evidence.rowKey }
        val balance = mutableMapOf<String,Long>()
        val gaps = mutableMapOf<String,Long>()
        val skipped = sortedMapOf<String,Int>()
        fun skip(s: String) { skipped[s] = skipped.getOrDefault(s,0)+1 }
        val changes = mutableListOf<RepairChange>()
        val protected = mutableListOf<String>()
        for (tx in rows) {
            val mergedUnknown = tx.unknownAccount && tx.evidence.size > 1 && tx.evidence.all { it.rowKey == null }
            val old = if (mergedUnknown) tx.evidence.singleOrNull { it.last4 != null } ?: continue
                else tx.evidence.singleOrNull() ?: continue
            val line = old.rowKey?.let { source[it] }?.takeIf {
                it.matchedId == tx.id && it.evidence.amount == old.amount &&
                    it.evidence.time == old.time && it.evidence.order == old.order
            }
            val proof = line?.evidence ?: old
            val wrong = tx.type == TransactionType.REFUND && proof.rawDirection == "支出" && proof.platform == "WECHAT"
            if (!wrong && !tx.unknownAccount) {
                if (tx.type == TransactionType.REFUND && proof.platform == "WECHAT" && proof.rawDirection == null)
                    skip("请重选原微信文件核对方向")
                continue
            }
            if (tx.userConfirmed || tx.syncVersion > (if (old.rowKey == null && !mergedUnknown) 1L else 2L) || tx.userNote.isNotBlank() || tx.id in tagged ||
                tx.separateDecisions != null || tx.status == TransactionStatus.IGNORED || tx.id in referenced ||
                tx.id in linkedPlans ||
                tx.relatedTransactionId != null || tx.type == TransactionType.TRANSFER ||
                tx.originalCurrency != "CNY" || tx.baseAmountCents <= 0 || tx.baseAmountCents != proof.amount) {
                if (wrong) protected += AmountFormatter.formatDateTimeShort(tx.occurredAt) + " · " +
                    tx.title + " · " + AmountFormatter.formatCentsPlain(tx.baseAmountCents) + " · 原表支出，请检查关联"
                skip("人工变更、转账或关联记录受保护")
                continue
            }
            val account = when {
                tx.status == TransactionStatus.BOOKED -> accounts.singleOrNull { it.id == tx.accountId }
                line != null -> line.row.instrumentAccount(accounts)
                proof.sourceStatus == "已存入零钱" && proof.rawDirection == "收入" && proof.platform == "WECHAT" ->
                    accounts.singleOrNull { it.type == AccountType.WECHAT }
                proof.last4 != null && (institutionKey(proof.platform) != null ||
                    institutionKey(proof.instrument.orEmpty()+proof.institution.orEmpty()) != null) ->
                    accounts.cardFor(proof.last4,proof.instrument.orEmpty()+proof.institution.orEmpty(),institutionKey(proof.platform))
                else -> null
            }
            if (account == null || old.rowKey == null && tx.confidence < 70) {
                skip("证据不足，请补绑或重选原文件")
                continue
            }
            val collisions = byAmount[tx.baseAmountCents].orEmpty().any { b ->
                b.id != tx.id && b.status != TransactionStatus.IGNORED &&
                    (b.unknownAccount || account.id == b.accountId || account.id == b.targetAccountId) &&
                    (DuplicateDetector.isSameChinaDay(tx.occurredAt,b.occurredAt) ||
                        kotlin.math.abs(tx.occurredAt-b.occurredAt) <= 300000) &&
                    b.evidence.none { it.platform == proof.platform && it.order != null && proof.order != null && it.order != proof.order }
            }
            val cutoff = logs.filter { it.accountId == account.id &&
                (it.occurredAt >= tx.occurredAt || tx.coverage == "BEFORE:" + it.id) }
                .minByOrNull { it.occurredAt }?.takeUnless { tx.coverage == "AFTER:" + it.id }
            if (tx.dateOnly && tx.coverage == null && logs.any { it.accountId == account.id &&
                    DuplicateDetector.isSameChinaDay(it.occurredAt,tx.occurredAt) }) {
                skip("基准当日先后未知")
                continue
            }
            val review = collisions || tx.candidateId != null
            val after = tx.copy(type = if (wrong) TransactionType.EXPENSE else tx.type,
                evidence = if (mergedUnknown) tx.evidence else listOf(proof), accountId = account.id,
                status = if (review) TransactionStatus.PENDING_REVIEW else TransactionStatus.BOOKED,
                reviewReason = if (review) ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT) else null,
                syncVersion = tx.syncVersion+1)
            val diff = after.postings().sumOf { it.deltaCents } - tx.postings().sumOf { it.deltaCents }
            if (cutoff != null) gaps[cutoff.id] = Math.subtractExact(gaps[cutoff.id] ?: 0L,diff)
            else balance[account.id] = Math.addExact(balance[account.id] ?: 0L,diff)
            changes += RepairChange(tx,after,(if (wrong) "纠正原支出" else "补绑账户") +
                " · " + account.name + if (review) " · 暂缓入账" else "")
        }
        fun fmt(cents: Long) = AmountFormatter.formatCentsPlain(cents)
        val impacts = balance.map { (id,delta) ->
            val a = accounts.single { it.id == id }
            val credit = a.type == AccountType.CREDIT_CARD
            val before = if (credit) a.creditUsedCents else a.balanceCents
            val after = Math.addExact(before,if (credit) -delta else delta)
            a.name + (if (credit) " 已用额度 " else " 余额 ") + fmt(before)+" → "+fmt(after)
        } + gaps.map { (id,delta) ->
            val log = logs.single { it.id == id }
            val start = log.unexplainedCents ?: log.deltaCents
            accounts.single { it.id == log.accountId }.name+" 未解释差额 "+fmt(start)+" → "+fmt(Math.addExact(start,delta))
        }
        return RepairPlan(changes,impacts,skipped,protected,original)
    }

    suspend fun apply(plan: RepairPlan) = store.atomic {
        require(plan.changes.isNotEmpty() && scan(plan.original) == plan) { "账本已变化，请重新扫描" }
        val engine = AccountingEngine(store)
        for ((before,after) in plan.changes) {
            require(store.attachedPlan(before.id) == null) { "流水已关联计划，请重新扫描" }
            require(store.entries(before.id).toSet() == before.postings().toSet()) { "原分录不符，请单独核对" }
            engine.applyBalanceEffect(before,true)
            store.upsertTransaction(after.copy(updatedAt = System.currentTimeMillis()))
            engine.applyBalanceEffect(after)
        }
    }
}
