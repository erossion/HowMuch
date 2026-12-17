package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.*
import java.math.BigDecimal
import java.time.Instant

private fun safeCell(value: String): String {
    val protect = value.trimStart().firstOrNull() in listOf('=', '+', '-', '@') || value.startsWith('\t')
    return "\"" + (if (protect) "'" else "") + value.replace("\"", "\"\"") + "\""
}

fun ledgerCsv(rows: List<TransactionEntity>, accounts: List<AccountEntity>, categories: List<CategoryEntity>): String {
    val names = accounts.associate { it.id to it.name }
    val cats = categories.associate { it.id to it.name }
    return buildString {
        appendLine("\uFEFF交易ID,日期时间,时区,时间精度,类型,标题,分类,账户,目标账户,金额(元),原币种,原币金额,状态,备注,详情,渠道,来源,订单号")
        for (tx in rows) {
            val whenLocal = Instant.ofEpochMilli(tx.occurredAt).atZone(ledgerZone)
            val dateOnly = DuplicateDetector.isLikelyDateOnly(tx)
            appendLine(listOf(tx.id, if (dateOnly) whenLocal.toLocalDate().toString() else whenLocal.toOffsetDateTime().toString(),
                ledgerZone.id, if (dateOnly) "日期" else "含时间",tx.type.label,tx.title,cats[tx.categoryId].orEmpty(),
                names[tx.accountId].orEmpty(),names[tx.targetAccountId].orEmpty(),BigDecimal.valueOf(tx.baseAmountCents,2).toPlainString(),
                tx.originalCurrency,BigDecimal.valueOf(tx.originalAmountCents,2).toPlainString(),tx.status.label,tx.userNote,
                tx.autoNote,tx.channel.orEmpty(),tx.mergedSources,
                (listOfNotNull(tx.externalOrderNo) + tx.evidence.mapNotNull { it.order }).distinct().joinToString(" / ")
            ).joinToString(",") { safeCell(it) })
        }
    }
}
