package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs

data class DuplicateSuspectGroup(
    val pairKey: String,
    val primary: TransactionEntity,
    val duplicate: TransactionEntity,
    val reason: String,
    val highConfidence: Boolean,
    val alternatives: List<TransactionEntity> = emptyList(),
    val isolated:Boolean = false
)

object DuplicateDetector {

    private val chinaTz: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    fun pairKeyFor(id1: String, id2: String): String =
        listOf(id1, id2).sorted().joinToString("|")

    private fun decisionKey(a: TransactionEntity, b: TransactionEntity): String {
        val values = listOf(a,b).sortedBy { it.id }.map {
            listOf(it.id,it.type,it.accountId,it.targetAccountId,it.originalCurrency,it.baseAmountCents,
                it.sourceAt ?: it.occurredAt,it.externalOrderNo,it.merchant,it.channel,it.evidence.map { e -> e.order })
        }
        return digestOf(values.toString().toByteArray())
    }

    fun keepBoth(a: TransactionEntity, b: TransactionEntity): TransactionEntity {
        val previous = a.separateDecisions.orEmpty().split(",").filter { it.isNotEmpty() }
        return a.copy(separateDecisions = (previous + decisionKey(a,b)).distinct().joinToString(","),
            syncVersion = a.syncVersion + 1,updatedAt = System.currentTimeMillis())
    }

    fun isSameChinaDay(ts1: Long, ts2: Long): Boolean {
        val c1 = Calendar.getInstance(chinaTz).apply { timeInMillis = ts1 }
        val c2 = Calendar.getInstance(chinaTz).apply { timeInMillis = ts2 }
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
    }

    fun isLikelyDateOnly(tx: TransactionEntity): Boolean {
        return tx.dateOnly || (tx.evidence.isEmpty() && tx.autoNote.contains("纯日期"))
    }

    fun detectSuspects(
        transactions: List<TransactionEntity>,
        dismissedPairKeys: Set<String> = emptySet()
    ): List<DuplicateSuspectGroup> {
        val active = transactions.filter {
            it.deletedAt == null && it.status != TransactionStatus.IGNORED && it.baseAmountCents > 0L
        }
        if (active.size < 2) return emptyList()

        data class CandidatePair(
            val group: DuplicateSuspectGroup,
            val diffMs: Long
        )

        val allCandidates = mutableListOf<CandidatePair>()
        val statementChoices = mutableMapOf<TransactionEntity,MutableList<TransactionEntity>>()
        val pass1Keys = mutableSetOf<String>()
        val grouped = active.groupBy { it.baseAmountCents }

        for ((_, bucket) in grouped) {
            val txs = bucket.sortedBy { it.occurredAt }
            if (txs.size < 2) continue
            for (i in 0 until txs.size - 1) {
                val a = txs[i]
                for (j in i + 1 until txs.size) {
                    val b = txs[j]
                    if (b.occurredAt - a.occurredAt > 36 * 60 * 60_000L) break
                    if (a.originalCurrency != b.originalCurrency) continue
                    if (a.evidence.any { x -> b.evidence.any { y ->
                        x.platform == y.platform && x.order != null && y.order != null && x.order != y.order
                    } }) continue
                    val key = pairKeyFor(a.id, b.id)
                    if (key in dismissedPairKeys) continue
                    if (a.separateDecisions != null || b.separateDecisions != null) {
                        val decision = decisionKey(a,b)
                        if (decision in a.separateDecisions.orEmpty().split(",") ||
                            decision in b.separateDecisions.orEmpty().split(",")) continue
                    }
                    if (a.relatedTransactionId == b.id || b.relatedTransactionId == a.id) continue

                    val bank = if (a.dateOnly) a else b
                    val pay = if (a.dateOnly) b else a
                    if (statementPair(bank,pay) && mergeBlock(bank,pay) == null) {
                        statementChoices.getOrPut(pay) { mutableListOf() }.add(bank)
                        pass1Keys += key
                        continue
                    }
                    if (a.type != b.type || a.type == TransactionType.TRANSFER) continue
                    if (a.dateOnly && b.dateOnly && a.evidence.any { it.rowKey != null } && b.evidence.any { it.rowKey != null }) continue
                    val dateOnlyA = isLikelyDateOnly(a)
                    val dateOnlyB = isLikelyDateOnly(b)
                    val sameDay = isSameChinaDay(a.occurredAt, b.occurredAt)
                    val diffMs = abs(a.occurredAt - b.occurredAt)

                    val sourcesA = a.mergedSources.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
                    val sourcesB = b.mergedSources.split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()
                    val crossSource = sourcesA.isNotEmpty() && sourcesB.isNotEmpty() && sourcesA.intersect(sourcesB).isEmpty()

                    val match: Pair<Boolean, String>? = when {
                        sameDay && (dateOnlyA || dateOnlyB) ->
                            true to "同日同金额（含无时分秒银行流水）"
                        crossSource && diffMs <= 2 * 60 * 60_000L ->
                            true to "跨渠道相近时间同金额"
                        diffMs <= 10 * 60_000L ->
                            (diffMs <= 60_000L) to if (diffMs <= 60_000L) "1分钟内同金额，需核对" else "10分钟内同金额疑似重复"
                        !sameDay && diffMs <= 36 * 60 * 60_000L && (
                            dateOnlyA || dateOnlyB ||
                                sourcesA.any { it.contains("BILL_IMPORT") || it.contains("CMB") || it.contains("ICBC") } ||
                                sourcesB.any { it.contains("BILL_IMPORT") || it.contains("CMB") || it.contains("ICBC") }
                            ) ->
                            false to "跨日入账(T+1)疑似同一笔"
                        else -> null
                    }
                    if (match == null) continue

                    val (primary, duplicate) = choosePrimaryAndDuplicate(a, b, dateOnlyA, dateOnlyB)
                    pass1Keys += key
                    allCandidates += CandidatePair(
                        group = DuplicateSuspectGroup(
                            pairKey = key,
                            primary = primary,
                            duplicate = duplicate,
                            reason = match.second,
                            highConfidence = a.accountId == b.accountId && a.status == TransactionStatus.BOOKED &&
                                b.status == TransactionStatus.BOOKED && a.evidence.any { x ->
                                    x.order != null && b.evidence.any { it.platform == x.platform && it.order == x.order }
                                }
                        ),
                        diffMs = diffMs
                    )
                }
            }
        }

        // Pass 2: origin/proof-time sliding window for retimed transactions (always manual review, never statementPair).
        val pass2Keys = mutableSetOf<String>()
        val windowMs = 36 * 60 * 60_000L
        for ((_, bucket) in grouped) {
            if (bucket.size < 2) continue
            val anchors = bucket.flatMap { tx ->
                val timestamps = if (tx.sourceAt != null || tx.fundsAt != null) {
                    buildSet {
                        tx.sourceAt?.let(::add)
                        tx.fundsAt?.let(::add)
                        tx.evidence.forEach { add(it.time) }
                    }
                } else {
                    buildSet {
                        add(tx.occurredAt)
                        tx.evidence.forEach { add(it.time) }
                    }
                }
                timestamps.map { ts -> ts to tx }
            }.sortedBy { it.first }
            for (i in 0 until anchors.size - 1) {
                val (tsA, a) = anchors[i]
                for (j in i + 1 until anchors.size) {
                    val (tsB, b) = anchors[j]
                    if (tsB - tsA > windowMs) break
                    if (a.id == b.id) continue
                    val key = pairKeyFor(a.id, b.id)
                    if (key in pass1Keys || key in pass2Keys || key in dismissedPairKeys) continue
                    if (a.sourceAt == null && a.fundsAt == null && b.sourceAt == null && b.fundsAt == null) continue
                    if (a.originalCurrency != b.originalCurrency) continue
                    if (a.evidence.any { x -> b.evidence.any { y ->
                        x.platform == y.platform && x.order != null && y.order != null && x.order != y.order
                    } }) continue
                    if (a.separateDecisions != null || b.separateDecisions != null) {
                        val decision = decisionKey(a, b)
                        if (decision in a.separateDecisions.orEmpty().split(",") ||
                            decision in b.separateDecisions.orEmpty().split(",")) continue
                    }
                    if (a.relatedTransactionId == b.id || b.relatedTransactionId == a.id) continue
                    if (a.type != b.type || a.type == TransactionType.TRANSFER) continue
                    if (a.dateOnly && b.dateOnly && a.evidence.any { it.rowKey != null } && b.evidence.any { it.rowKey != null }) continue
                    val dateOnlyA = isLikelyDateOnly(a)
                    val dateOnlyB = isLikelyDateOnly(b)
                    val (primary, duplicate) = choosePrimaryAndDuplicate(a, b, dateOnlyA, dateOnlyB)
                    pass2Keys += key
                    allCandidates += CandidatePair(
                        group = DuplicateSuspectGroup(
                            pairKey = key,
                            primary = primary,
                            duplicate = duplicate,
                            reason = "原来源时间同额，改期后请人工复查",
                            highConfidence = false
                        ),
                        diffMs = abs(tsB - tsA)
                    )
                }
            }
        }

        // Count ambiguity before the greedy display pass, including bank alternatives.
        val degree = mutableMapOf<String,Int>()
        fun edge(a:String,b:String) {
            degree[a]=(degree[a]?:0)+1
            degree[b]=(degree[b]?:0)+1
        }
        allCandidates.forEach { edge(it.group.primary.id,it.group.duplicate.id) }
        statementChoices.forEach { (pay,banks) -> banks.forEach { edge(pay.id,it.id) } }
        val sorted = allCandidates.sortedWith(
            compareByDescending<CandidatePair> { it.group.highConfidence }
                .thenBy { it.diffMs }
        )

        val usedTxIds = mutableSetOf<String>()
        val result = mutableListOf<DuplicateSuspectGroup>()
        for ((pay,choices) in statementChoices) {
            val bank = choices.first()
            result += DuplicateSuspectGroup(pairKeyFor(bank.id,pay.id),bank,pay,
                "银行资金与平台凭据 · 同日同额，核实后选择",false,choices)
            usedTxIds += pay.id
            usedTxIds.addAll(choices.map { it.id })
        }
        for (item in sorted) {
            val pId = item.group.primary.id
            val dId = item.group.duplicate.id
            if (pId !in usedTxIds && dId !in usedTxIds) {
                usedTxIds += pId
                usedTxIds += dId
                result += item.group.copy(isolated=degree[pId]==1 && degree[dId]==1)
            }
        }
        return result
    }

    fun findSuspectForTransaction(
        tx: TransactionEntity,
        recentTxs: List<TransactionEntity>,
        dismissedPairKeys: Set<String> = emptySet()
    ): DuplicateSuspectGroup? {
        if (tx.baseAmountCents <= 0L || tx.status == TransactionStatus.IGNORED) return null
        val combined = recentTxs.filter { it.id != tx.id } + tx
        return detectSuspects(combined, dismissedPairKeys).firstOrNull {
            it.primary.id == tx.id || it.duplicate.id == tx.id
        }
    }

    private fun choosePrimaryAndDuplicate(
        a: TransactionEntity,
        b: TransactionEntity,
        dateOnlyA: Boolean,
        dateOnlyB: Boolean
    ): Pair<TransactionEntity, TransactionEntity> {
        fun score(tx: TransactionEntity, dateOnly: Boolean): Int {
            var s = 0
            if (!dateOnly) s += 100
            s += tx.sourceCount * 15
            if (!tx.merchant.isNullOrBlank()) s += 20
            if (!tx.externalOrderNo.isNullOrBlank()) s += 15
            if (!tx.title.endsWith("支出") && !tx.title.endsWith("收入") && !tx.title.contains("银行")) s += 10
            return s
        }
        val sa = score(a, dateOnlyA)
        val sb = score(b, dateOnlyB)
        return when {
            sa > sb -> a to b
            sb > sa -> b to a
            a.createdAt <= b.createdAt -> a to b
            else -> b to a
        }
    }
}

/** Pairs cannot span amount buckets. Reuse unmodified buckets across Room invalidations. */
class DuplicateReviewIndex {
    private data class Bucket(val rows: List<TransactionEntity>, val pairs: List<DuplicateSuspectGroup>)
    private var cache = emptyMap<Long,Bucket>()
    private var dismissed = emptySet<String>()

    @Synchronized
    fun update(rows: List<TransactionEntity>, exclusions: Set<String>): List<DuplicateSuspectGroup> {
        val old = if (exclusions == dismissed) cache else emptyMap()
        val grouped = rows.groupBy { it.baseAmountCents }
        val next = mutableMapOf<Long,Bucket>()
        for ((amount,bucket) in grouped) {
            if (bucket.size < 2) continue
            next[amount] = old[amount]?.takeIf { it.rows == bucket } ?:
                Bucket(bucket,DuplicateDetector.detectSuspects(bucket,exclusions))
        }
        cache = next
        dismissed = exclusions.toSet()
        return next.values.flatMap { it.pairs }.sortedByDescending { it.highConfidence }
    }
}
