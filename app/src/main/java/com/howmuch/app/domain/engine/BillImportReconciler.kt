package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.interfaces.CategoryClassifier
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

data class ReconciledMatchedItem(
    val row: ImportedBillRow,
    val existingTransactionId: String
)

data class ReconciliationPreview(
    val matched: List<ReconciledMatchedItem>,
    val missing: List<ImportedBillRow>
)

@Singleton
class BillImportReconciler @Inject constructor(
    private val store: AccountingStore,
    private val accountingEngine: AccountingEngine
) {

    suspend fun preview(rows: List<ImportedBillRow>): ReconciliationPreview {
        if (rows.isEmpty()) return ReconciliationPreview(emptyList(), emptyList())
        val existingAll = store.getAllTransactions()
            .filter { it.status != TransactionStatus.IGNORED }
        val accountsById = store.getAccounts().associateBy { it.id }

        val matched = mutableListOf<ReconciledMatchedItem>()
        val missing = mutableListOf<ImportedBillRow>()
        val usedTxIds = mutableSetOf<String>()
        val twoHoursMs = 2 * 60 * 60_000L
        val fifteenMinutesMs = 15 * 60_000L

        for (row in rows) {
            // 1. Exact external order number match
            val foundByOrder = if (!row.externalOrderNo.isNullOrBlank()) {
                existingAll.firstOrNull { tx ->
                    tx.id !in usedTxIds && tx.externalOrderNo == row.externalOrderNo
                }
            } else {
                null
            }

            // 2. Backfill WeChat 0-amount pending placeholder created from red-packet/transfer notice
            val foundPlaceholder = foundByOrder ?: existingAll.firstOrNull { tx ->
                tx.id !in usedTxIds &&
                    tx.status == TransactionStatus.PENDING_REVIEW &&
                    tx.baseAmountCents == 0L &&
                    tx.mergedSources.contains("WECHAT_NOTIFY") &&
                    row.sourceLabel.contains("微信") &&
                    abs(tx.occurredAt - row.occurredAt) <= fifteenMinutesMs &&
                    (
                        (!tx.merchant.isNullOrBlank() && (row.merchant.contains(tx.merchant, true) || tx.merchant.contains(row.merchant, true))) ||
                            row.description.contains("红包") || row.description.contains("转账") ||
                            tx.title.contains("红包") || tx.title.contains("转账")
                        )
            }

            // 3. Normal amount + date/time window match (same natural China day when either side is date-only)
            val found = foundPlaceholder ?: run {
                val rowIsDateOnly = !row.hasTimeOfDay
                val candidates = existingAll.filter { tx ->
                    if (tx.id in usedTxIds) return@filter false
                    if (tx.baseAmountCents != row.amountCents) return@filter false
                    val compatibleType = tx.type == row.type ||
                        (tx.type == TransactionType.TRANSFER && row.type == TransactionType.TRANSFER)
                    if (!compatibleType) return@filter false

                    val txIsDateOnly = DuplicateDetector.isLikelyDateOnly(tx)
                    if (rowIsDateOnly || txIsDateOnly) {
                        DuplicateDetector.isSameChinaDay(tx.occurredAt, row.occurredAt)
                    } else {
                        abs(tx.occurredAt - row.occurredAt) <= twoHoursMs
                    }
                }
                candidates.maxWithOrNull(
                    compareBy<TransactionEntity> { tx ->
                        var score = 0
                        if (tx.title.contains(row.merchant, true) ||
                            row.merchant.contains(tx.title, true) ||
                            tx.merchant?.contains(row.merchant, true) == true
                        ) {
                            score += 50
                        }
                        val txAcc = accountsById[tx.accountId]
                        if (!row.cardLast4.isNullOrBlank() && txAcc?.cardLast4 == row.cardLast4) {
                            score += 40
                        }
                        val instHint = listOf("招商", "工商", "微信", "支付宝", "云闪付")
                            .firstOrNull { k ->
                                (row.paymentMethod.contains(k) || row.sourceLabel.contains(k) || row.description.contains(k)) &&
                                    (txAcc?.institution?.contains(k) == true || tx.autoNote.contains(k) || tx.mergedSources.contains(k))
                            }
                        if (instHint != null) score += 30
                        if (tx.sourceCount >= 1) score += 5
                        score
                    }.thenBy { tx -> -abs(tx.occurredAt - row.occurredAt) }
                )
            }

            if (found != null) {
                usedTxIds += found.id
                matched += ReconciledMatchedItem(row, found.id)
            } else {
                missing += row
            }
        }
        return ReconciliationPreview(matched, missing)
    }

    suspend fun applyReconciliation(
        preview: ReconciliationPreview,
        classifier: CategoryClassifier,
        importMissing: Boolean = true
    ): Pair<Int, Int> {
        var reconciledCount = 0
        var importedCount = 0
        val now = System.currentTimeMillis()

        for (m in preview.matched) {
            val tx = store.getTransactionById(m.existingTransactionId) ?: continue
            val row = m.row

            // Backfill 0-amount WeChat pending placeholder
            if (tx.baseAmountCents == 0L && tx.status == TransactionStatus.PENDING_REVIEW) {
                val catId = if (row.type == TransactionType.TRANSFER) {
                    null
                } else {
                    classifier.classify(
                        merchant = row.merchant,
                        rawText = "${row.merchant} ${row.description}",
                        type = row.type,
                        amountCents = row.amountCents
                    ).categoryId
                }
                val updated = tx.copy(
                    type = row.type,
                    status = TransactionStatus.BOOKED,
                    title = if (row.type == TransactionType.REFUND) "退款 · ${row.merchant}" else row.merchant,
                    originalAmountCents = row.amountCents,
                    baseAmountCents = row.amountCents,
                    categoryId = catId,
                    merchant = row.merchant,
                    occurredAt = row.occurredAt,
                    externalOrderNo = tx.externalOrderNo ?: row.externalOrderNo,
                    reconciled = true,
                    autoNote = "${tx.autoNote} | 已由${row.sourceLabel}自动补齐金额",
                    updatedAt = now,
                    syncVersion = tx.syncVersion + 1
                )
                store.upsertTransaction(updated)
                accountingEngine.applyBalanceEffect(updated, reverse = false)
                if (updated.type == TransactionType.REFUND) {
                    accountingEngine.findAndLinkRefundTarget(updated)
                }
                reconciledCount++
                continue
            }

            val upgradeTimestamp = DuplicateDetector.isLikelyDateOnly(tx) && row.hasTimeOfDay
            val needsNoteOrOrderUpdate = !tx.reconciled ||
                (tx.externalOrderNo.isNullOrBlank() && !row.externalOrderNo.isNullOrBlank())

            if (upgradeTimestamp || needsNoteOrOrderUpdate) {
                val genericExistingTitle = tx.merchant.isNullOrBlank() ||
                    tx.title.contains("银行") || tx.title.endsWith("支出") || tx.title.endsWith("收入")
                val cleanedAutoNote = tx.autoNote.replace(" | 纯日期流水(无时分秒)", "")
                val noteWithReconcile = if (cleanedAutoNote.contains("已对账") || cleanedAutoNote.contains("已核对")) {
                    cleanedAutoNote
                } else {
                    "$cleanedAutoNote | ${row.sourceLabel}已核对"
                }
                store.upsertTransaction(
                    tx.copy(
                        title = if (upgradeTimestamp && genericExistingTitle) row.merchant else tx.title,
                        merchant = if (upgradeTimestamp && genericExistingTitle) row.merchant else tx.merchant,
                        occurredAt = if (upgradeTimestamp) row.occurredAt else tx.occurredAt,
                        reconciled = true,
                        externalOrderNo = tx.externalOrderNo ?: row.externalOrderNo,
                        autoNote = noteWithReconcile,
                        updatedAt = now,
                        syncVersion = tx.syncVersion + 1
                    )
                )
                reconciledCount++
            }
        }

        if (importMissing) {
            val accounts = store.getAccounts()
            for (row in preview.missing) {
                val accountId = resolveAccountFromBillRow(row, accounts)
                val catId = if (row.type == TransactionType.TRANSFER) {
                    null
                } else {
                    classifier.classify(
                        merchant = row.merchant,
                        rawText = "${row.merchant} ${row.description}",
                        type = row.type,
                        amountCents = row.amountCents
                    ).categoryId
                }
                val note = buildString {
                    append("来源: ${row.sourceLabel}补录")
                    if (!row.hasTimeOfDay) {
                        append(" | 纯日期流水(无时分秒)")
                    }
                    if (row.description.isNotBlank() && row.description != "/") {
                        append(" | 商品/说明: ${row.description}")
                    }
                    if (row.paymentMethod.isNotBlank() && row.paymentMethod != "/") {
                        append(" | 方式: ${row.paymentMethod}")
                    }
                }
                val tx = TransactionEntity(
                    id = UUID.randomUUID().toString(),
                    type = row.type,
                    status = TransactionStatus.BOOKED,
                    title = if (row.type == TransactionType.REFUND) "退款 · ${row.merchant}" else row.merchant,
                    originalAmountCents = row.amountCents,
                    baseAmountCents = row.amountCents,
                    accountId = accountId,
                    categoryId = catId,
                    merchant = row.merchant,
                    autoNote = note,
                    confidence = 95,
                    occurredAt = row.occurredAt,
                    externalOrderNo = row.externalOrderNo,
                    reconciled = true,
                    sourceCount = 1,
                    mergedSources = DataSource.BILL_IMPORT.name,
                    createdAt = now,
                    updatedAt = now
                )
                store.upsertTransaction(tx)
                accountingEngine.applyBalanceEffect(tx)
                if (tx.type == TransactionType.REFUND) {
                    accountingEngine.findAndLinkRefundTarget(tx)
                }
                importedCount++
            }
        }
        return reconciledCount to importedCount
    }

    private fun resolveAccountFromBillRow(
        row: ImportedBillRow,
        accounts: List<com.howmuch.app.data.local.entity.AccountEntity>
    ): String {
        val pm = row.paymentMethod
        val last4Match = row.cardLast4
            ?: Regex("[（(](\\d{4})[）)]").find(pm)?.groupValues?.getOrNull(1)
        if (last4Match != null) {
            accounts.firstOrNull { it.cardLast4 == last4Match }?.let { return it.id }
        }
        return when {
            pm.contains("花呗") -> SeedData.ACC_HUABEI
            (pm.contains("招商") || row.sourceLabel.contains("招商")) &&
                (pm.contains("信用") || row.sourceLabel.contains("信用")) -> SeedData.ACC_CMB_CREDIT
            pm.contains("招商") || row.sourceLabel.contains("招商") -> SeedData.ACC_CMB_DEBIT
            pm.contains("工商") || row.sourceLabel.contains("工商") -> SeedData.ACC_ICBC_DEBIT
            pm.contains("零钱") || row.sourceLabel.contains("微信") -> SeedData.ACC_WECHAT
            else -> SeedData.ACC_ALIPAY
        }
    }
}
