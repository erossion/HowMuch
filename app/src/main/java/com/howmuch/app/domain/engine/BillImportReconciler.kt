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

        val matched = mutableListOf<ReconciledMatchedItem>()
        val missing = mutableListOf<ImportedBillRow>()
        val usedTxIds = mutableSetOf<String>()
        val twoHoursMs = 2 * 60 * 60_000L

        for (row in rows) {
            val foundByOrder = if (!row.externalOrderNo.isNullOrBlank()) {
                existingAll.firstOrNull { tx ->
                    tx.id !in usedTxIds && tx.externalOrderNo == row.externalOrderNo
                }
            } else {
                null
            }
            val found = foundByOrder ?: run {
                val candidates = existingAll.filter { tx ->
                    if (tx.id in usedTxIds) return@filter false
                    val sameAmount = tx.baseAmountCents == row.amountCents
                    val nearTime = abs(tx.occurredAt - row.occurredAt) <= twoHoursMs
                    val compatibleType = tx.type == row.type ||
                        (tx.type == TransactionType.TRANSFER && row.type == TransactionType.TRANSFER)
                    sameAmount && nearTime && compatibleType
                }
                candidates.firstOrNull { tx ->
                    tx.title.contains(row.merchant, true) ||
                        row.merchant.contains(tx.title, true) ||
                        tx.merchant?.contains(row.merchant, true) == true
                } ?: candidates.firstOrNull { tx -> tx.sourceCount >= 1 } ?: candidates.firstOrNull()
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
            if (!tx.reconciled || (tx.externalOrderNo.isNullOrBlank() && !m.row.externalOrderNo.isNullOrBlank())) {
                store.upsertTransaction(
                    tx.copy(
                        reconciled = true,
                        externalOrderNo = tx.externalOrderNo ?: m.row.externalOrderNo,
                        autoNote = if (tx.autoNote.contains("已对账")) tx.autoNote else "${tx.autoNote} | ${m.row.sourceLabel}已核对",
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
