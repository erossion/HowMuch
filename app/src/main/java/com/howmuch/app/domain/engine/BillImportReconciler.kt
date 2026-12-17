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

data class ReconciledMatchedItem(val row: ImportedBillRow, val existingTransactionId: String)

data class BillDecision(
    val row: ImportedBillRow,
    val evidence: SourceEvidence,
    val account: AccountEntity?,
    val matchedId: String? = null,
    val candidate: String? = null,
    val problem: String? = null,
    val cutoff: BalanceCalibrationLogEntity? = null,
    val replay: Boolean = false,
    val version: Long? = null
)

data class ReconciliationPreview(val lines: List<BillDecision>, val digest: String) {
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

    private fun account(row: ImportedBillRow, accounts: List<AccountEntity>): AccountEntity? {
        val method = row.paymentMethod
        val hint = row.sourceLabel + " " + method
        val suffix = row.cardLast4 ?: Regex("[（(]([0-9]{4})[）)]").find(method)?.groupValues?.get(1)
        val bank = when {
            "招商" in hint || "招行" in hint -> "招商"
            "工商" in hint || "工行" in hint -> "工商"
            else -> null
        }
        if (suffix != null || bank != null) {
            return accounts.singleOrNull {
                (suffix == null || it.cardLast4 == suffix) && (bank == null || bank in it.institution) &&
                    when {
                        "信用" in hint -> it.type == AccountType.CREDIT_CARD
                        "储蓄" in hint || "借记" in hint -> it.type == AccountType.DEBIT_CARD
                        else -> true
                    }
            }
        }
        return when {
            "花呗" in method -> accounts.singleOrNull { it.id == SeedData.ACC_HUABEI }
            "零钱" in method -> accounts.singleOrNull { it.type == AccountType.WECHAT }
            method == "余额" || method == "支付宝余额" -> accounts.singleOrNull { it.type == AccountType.ALIPAY }
            else -> null
        }
    }

    suspend fun preview(rows: List<ImportedBillRow>, digest: String = digestOf(rows.toString().toByteArray())): ReconciliationPreview {
        val existing = store.getAllTransactions()
        val accounts = store.getAccounts().filterNot { it.isArchived }
        val logs = store.getCalibrationLogs()
        val rowIds = existing.flatMap { tx -> tx.evidence.mapNotNull { it.rowKey?.let { key -> key to tx } } }.toMap()
        val byAmount = existing.groupBy { it.type to it.baseAmountCents }
        val byOrder = existing.flatMap { tx ->
            (tx.evidence.mapNotNull { it.order } + listOfNotNull(tx.externalOrderNo)).distinct().map { it to tx }
        }.groupBy({ it.first }, { it.second })
        val used = mutableSetOf<String>()
        val numbers = mutableSetOf<List<String?>>()
        val result = arrayOfNulls<BillDecision>(rows.size)
        for (i in rows.indices.sortedBy { rows[it].externalOrderNo.isNullOrBlank() }) {
            val row = rows[i]
            val key = "$digest/$i"
            val account = account(row, accounts)
            val platform = when {
                "微信" in row.sourceLabel -> "WECHAT"
                "支付宝" in row.sourceLabel -> "ALIPAY"
                "招商" in row.sourceLabel || "招行" in row.sourceLabel -> "CMB"
                "工商" in row.sourceLabel -> "ICBC"
                else -> row.sourceLabel
            }
            val order = row.externalOrderNo?.trim()?.takeUnless { it in setOf("", "/", "-", "无") }
            val proof = SourceEvidence("BILL_IMPORT", platform, order, row.occurredAt, row.amountCents,
                row.merchant, row.cardLast4, paymentChannel(platform) ?: paymentChannel(row.description + row.merchant),
                !row.hasTimeOfDay, key)
            val current = BillDecision(row, proof, account)
            val replay = rowIds[key]
            if (replay != null) {
                result[i] = current.copy(matchedId = replay.id, replay = true)
                continue
            }
            fun orders(t: TransactionEntity) = t.evidence.filter { it.platform == platform }.mapNotNull { it.order } +
                listOfNotNull(t.externalOrderNo.takeIf { t.evidence.isEmpty() && t.mergedSources.contains(platform) })
            val sameOrder = byOrder[order].orEmpty().filter { tx ->
                order != null && order in orders(tx) && tx.type == row.type
            }
            val placeholder = if (platform == "WECHAT" && row.type == TransactionType.INCOME && order != null &&
                row.hasTimeOfDay && account?.type == AccountType.WECHAT) {
                byAmount[row.type to 0L].orEmpty().filter { tx ->
                    tx.status == TransactionStatus.PENDING_REVIEW && tx.accountId == account.id &&
                        tx.merchant == row.merchant && row.merchant.isNotBlank() &&
                        abs(tx.occurredAt - row.occurredAt) <= 15 * 60_000L &&
                        listOf("红包","转账").any { it in tx.title && it in row.description }
                }
            } else emptyList()
            val nearby = byAmount[row.type to row.amountCents].orEmpty().filter { tx ->
                (account == null || account.id == tx.accountId) &&
                    (order == null || orders(tx).isEmpty() || order in orders(tx)) &&
                    (if (tx.dateOnly || !row.hasTimeOfDay) DuplicateDetector.isSameChinaDay(tx.occurredAt, row.occurredAt)
                    else abs(tx.occurredAt - row.occurredAt) <= 5 * 60_000L)
            }
            val possible = sameOrder.ifEmpty { placeholder }.ifEmpty { nearby }
            val duplicateNumber = order != null && !numbers.add(listOf(platform, account?.id, row.type.name, order))
            val found = possible.singleOrNull()?.takeIf { tx ->
                tx.id !in used && !duplicateNumber && account?.id == tx.accountId &&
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
                (!row.hasTimeOfDay && DuplicateDetector.isSameChinaDay(it.occurredAt, row.occurredAt))) }.minByOrNull { it.occurredAt }
            val reason = when {
                row.amountCents <= 0L -> "金额无效"
                account == null -> "资金账户不明确，请选择实际账户"
                row.type == TransactionType.TRANSFER -> "请选择转出和转入账户"
                possible.isNotEmpty() || duplicateNumber -> "疑似重复或凭据冲突"
                cutoff != null && !row.hasTimeOfDay && DuplicateDetector.isSameChinaDay(cutoff.occurredAt,row.occurredAt) -> "当日先后未知"
                else -> null
            }
            result[i] = current.copy(problem = reason, candidate = possible.singleOrNull()?.id, cutoff = cutoff)
        }
        return ReconciliationPreview(result.requireNoNulls().toList(), digest)
    }

    suspend fun applyReconciliation(
        preview: ReconciliationPreview,
        classifier: CategoryClassifier,
        importMissing: Boolean = true,
        covered: Map<String, Boolean> = emptyMap()
    ): Pair<Int, Int> = mutex.withLock {
        store.atomic {
            val fresh = preview(preview.lines.map { it.row }, preview.digest)
            if (fresh.lines.all { it.replay }) return@atomic 0 to 0
            require(fresh.lines == preview.lines) { "账本已变化，请重新预览" }
            var reconciled = 0
            var imported = 0
            for (line in fresh.lines) {
                if (line.replay) continue
                val row = line.row
                val existing = line.matchedId?.let { requireNotNull(store.getTransactionById(it)) }
                if (existing == null && !importMissing) continue
                if (existing != null && existing.baseAmountCents > 0) {
                    store.upsertTransaction(existing.copy(reconciled = true,
                        externalOrderNo = existing.externalOrderNo ?: line.evidence.order,
                        evidence = existing.evidence + line.evidence, sourceCount = existing.sourceCount + 1,
                        channel = existing.channel ?: line.evidence.channel,
                        mergedSources = (existing.mergedSources.split(",") + "BILL_IMPORT").distinct().joinToString(","),
                        syncVersion = existing.syncVersion + 1, updatedAt = System.currentTimeMillis()))
                    reconciled++
                    continue
                }
                val accountId = line.account?.id ?: store.getAccounts().first().id
                val choice = line.cutoff?.let { covered[it.id] }
                val problem = line.problem?.takeUnless { it == "当日先后未知" && choice != null }
                val repay = row.type == TransactionType.TRANSFER && line.account?.type == AccountType.CREDIT_CARD
                val category = if (row.type == TransactionType.TRANSFER) null else existing?.categoryId ?:
                    classifier.classify(row.merchant, row.description, row.type, row.amountCents).categoryId
                val base = existing ?: TransactionEntity(type = row.type, title = row.merchant,
                    accountId = accountId, occurredAt = row.occurredAt, originalAmountCents = row.amountCents,
                    baseAmountCents = row.amountCents, mergedSources = "BILL_IMPORT", sourceCount = 0)
                val tx = base.copy(
                    type = row.type, title = row.merchant, merchant = row.merchant,
                    transferSubType = if (repay) TransferSubType.CREDIT_CARD_REPAY else null,
                    status = if (problem == null) TransactionStatus.BOOKED else TransactionStatus.PENDING_REVIEW,
                    reviewReason = problem, candidateId = line.candidate, categoryId = category,
                    coverage = line.cutoff?.let { if (choice == false) "AFTER:" + it.id else if (choice == true) "BEFORE:" + it.id else null },
                    originalAmountCents = row.amountCents, baseAmountCents = row.amountCents,
                    occurredAt = row.occurredAt, dateOnly = !row.hasTimeOfDay, externalOrderNo = line.evidence.order,
                    autoNote = listOfNotNull(row.sourceLabel, row.paymentMethod, row.description,
                        if (row.hasTimeOfDay) null else "纯日期流水(无时分秒)").joinToString(" · "),
                    reconciled = true, evidence = base.evidence + line.evidence, sourceCount = base.sourceCount + 1,
                    channel = line.evidence.channel, mergedSources = (base.mergedSources.split(",") + "BILL_IMPORT").distinct().joinToString(","),
                    syncVersion = base.syncVersion + 1, updatedAt = System.currentTimeMillis())
                store.upsertTransaction(tx)
                accountingEngine.applyBalanceEffect(tx)
                if (tx.type == TransactionType.REFUND && tx.status == TransactionStatus.BOOKED) accountingEngine.findAndLinkRefundTarget(tx)
                if (existing == null) imported++ else reconciled++
            }
            reconciled to imported
        }
    }
}
