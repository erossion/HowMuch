package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.model.*

internal fun institutionKey(text: String): String? = when {
    "招商" in text || "招行" in text || text == "CMB" -> "招商"
    "工商" in text || "工行" in text || text == "ICBC" -> "工商"
    else -> null
}

internal fun cardKind(hint: String): AccountType? = when {
    "信用" in hint -> AccountType.CREDIT_CARD
    "储蓄" in hint || "借记" in hint -> AccountType.DEBIT_CARD
    else -> null
}

internal fun List<AccountEntity>.cardFor(last4: String?, hint: String, bank: String? = null,
                                         kind: AccountType? = cardKind(hint)): AccountEntity? {
    val institution = institutionKey(hint)
    if (bank != null && institution != null && bank != institution) return null
    val required = bank ?: institution
    if (required == null && last4.isNullOrBlank()) return null
    return singleOrNull { a ->
        !a.isArchived && a.deletedAt == null &&
            (a.type == AccountType.DEBIT_CARD || a.type == AccountType.CREDIT_CARD) &&
            (last4.isNullOrBlank() || a.cardLast4 == last4) &&
            (required == null || institutionKey(a.institution) == required) &&
            (kind == null || a.type == kind)
    }
}

const val NEEDS_ACCOUNT = "资金账户不明确，请选择实际账户"
val TransactionEntity.unknownAccount get() = status == TransactionStatus.PENDING_REVIEW &&
    reviewParsed?.kind == ReviewReasonKind.NEEDS_ACCOUNT

fun mergeBlock(a: TransactionEntity, b: TransactionEntity): String? = when {
    a.id == b.id || listOf(a,b).any { it.deletedAt != null || it.status == TransactionStatus.IGNORED } -> "流水已变动"
    a.baseAmountCents <= 0 || a.baseAmountCents != b.baseAmountCents || a.originalCurrency != b.originalCurrency ||
        a.originalAmountCents != b.originalAmountCents -> "金额或原币不同"
    a.ledgerId != b.ledgerId -> "账本不同"
    a.evidence.any { it.rowKey != null && it.platform in setOf("CMB","ICBC") } &&
        b.evidence.any { it.rowKey != null && it.platform in setOf("CMB","ICBC") } -> "不同银行流水不能相互核销"
    (a.evidence+b.evidence).mapNotNull { institutionKey(it.platform) ?: institutionKey(it.institution.orEmpty()) }
        .distinct().size > 1 -> "所属银行不同"
    (a.evidence+b.evidence).mapNotNull { it.last4 }.distinct().size > 1 -> "银行卡尾号不同"
    (a.evidence+b.evidence).groupBy { it.platform }.values.any { list ->
        list.mapNotNull { it.order }.distinct().size > 1
    } -> "同平台订单号不同"
    statementPair(a,b) || statementPair(b,a) -> null
    a.type != b.type || a.type == TransactionType.TRANSFER -> "请先核对收支方向和转账双方"
    !a.unknownAccount && !b.unknownAccount && a.accountId != b.accountId -> "资金账户不同，请先核实"
    a.relatedTransactionId != null && b.relatedTransactionId != null && a.relatedTransactionId != b.relatedTransactionId -> "关联的原单不同"
    else -> null
}
data class BindingOffer(val institution: String, val last4: String, val kind: AccountType,
                        val rows: Int, val choices: List<AccountEntity>)

internal fun bindingOffers(rows: List<ImportedBillRow>, accounts: List<AccountEntity>): List<BindingOffer> {
    return rows.mapNotNull { row ->
        val hint = row.sourceLabel + " " + row.paymentMethod
        val bank = institutionKey(hint) ?: return@mapNotNull null
        val tail = row.cardLast4 ?: return@mapNotNull null
        val kind = cardKind(hint) ?: return@mapNotNull null
        Triple(bank, tail, kind)
    }.groupingBy { it }.eachCount().mapNotNull { (key,count) ->
        val (bank,tail,kind) = key
        val eligible = accounts.filter { !it.isArchived && it.type == kind && institutionKey(it.institution) == bank }
        if (eligible.any { it.cardLast4 == tail }) null
        else BindingOffer(bank,tail,kind,count,eligible.filter { it.cardLast4.isNullOrBlank() })
    }
}

internal fun ImportedBillRow.instrumentAccount(accounts: List<AccountEntity>): AccountEntity? {
    val hint = "$sourceLabel $paymentMethod"
    val tail = cardLast4 ?: Regex("[（(]([0-9]{4})[）)]").find(paymentMethod)?.groupValues?.get(1)
    if (tail != null || institutionKey(hint) != null) return accounts.cardFor(tail,hint)
    return when {
        "花呗" in paymentMethod -> accounts.singleOrNull { it.id == com.howmuch.app.data.local.SeedData.ACC_HUABEI }
        paymentMethod == "零钱" || paymentMethod == "微信零钱" ||
            ("微信" in sourceLabel && rawDirection == "收入" &&
                sourceStatus in setOf("已存入零钱", "已收钱") &&
                paymentMethod in setOf("", "/")) -> accounts.singleOrNull { it.type == AccountType.WECHAT }
        paymentMethod in listOf("余额","支付宝余额") -> accounts.singleOrNull { it.type == AccountType.ALIPAY }
        else -> null
    }
}

internal fun ImportedBillRow.wechatTransfer() = type == TransactionType.TRANSFER &&
    "微信" in sourceLabel && business in setOf("零钱充值","零钱提现")


// Compare the bank leg, even when the wallet labels a bank credit as a refund.
internal fun statementPair(bank: TransactionEntity, platform: TransactionEntity): Boolean {
    if (!bank.dateOnly || bank.userConfirmed || bank.status != TransactionStatus.BOOKED ||
        platform.status != TransactionStatus.PENDING_REVIEW || !platform.isDuplicateConflictReview ||
        bank.evidence.singleOrNull()?.platform !in listOf("CMB","ICBC") ||
        platform.evidence.singleOrNull()?.platform !in listOf("WECHAT","ALIPAY") ||
        !DuplicateDetector.isSameChinaDay(bank.occurredAt,platform.occurredAt)) return false
    if (platform.type == TransactionType.TRANSFER && (platform.targetAccountId == null ||
        platform.targetAccountId == platform.accountId || (platform.evidence.first().feeCents ?: 0L) > 0)) return false
    val leg = platform.copy(status = TransactionStatus.BOOKED).postings().singleOrNull { it.accountId == bank.accountId }
    return leg != null && bank.postings().singleOrNull()?.deltaCents == leg.deltaCents
}
