package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.model.*
import kotlin.math.abs

enum class BatchMatch { ORDER, CARD }

// A batch can only supplement a posted transaction. Never infer permission to post from a preview.
fun DuplicateSuspectGroup.batchMatch(account:AccountEntity?,logs:List<BalanceCalibrationLogEntity>):BatchMatch? {
    if (!isolated || alternatives.isNotEmpty() || account==null || account.isArchived || account.deletedAt!=null) return null
    val (keep,drop)=if(primary.status==TransactionStatus.BOOKED) primary to duplicate else duplicate to primary
    if (keep.status!=TransactionStatus.BOOKED || drop.status!=TransactionStatus.PENDING_REVIEW ||
        !drop.isMergeableDuplicateReview || drop.userConfirmed || drop.userNote.isNotBlank() ||
        drop.candidateId?.let { it!=keep.id } == true || mergeBlock(keep,drop)!=null) return null
    if (listOf(keep,drop).any { tx ->
        tx.type !in listOf(TransactionType.EXPENSE,TransactionType.INCOME) ||
            tx.accountId!=account.id || tx.unknownAccount || tx.originalCurrency!="CNY" ||
            tx.relatedTransactionId!=null || tx.coverage!=null || tx.fundsAt!=null || tx.sourceAt!=null ||
            DuplicateDetector.isLikelyDateOnly(tx) || tx.evidence.isEmpty() ||
            tx.evidence.any { it.dateOnly || (it.feeCents?:0L)!=0L || it.amount!=tx.baseAmountCents ||
                (it.last4!=null && account.cardLast4!=null && it.last4!=account.cardLast4) }
    }) return null
    if (logs.any { it.accountId==account.id && it.occurredAt>=minOf(keep.occurredAt,drop.occurredAt) }) return null
    val m=keep.merchant.merchantKey()
    val n=drop.merchant.merchantKey()
    if (m!=null && n!=null && !m.equals(n,true)) return null
    if (keep.evidence.any { a -> drop.evidence.any { b ->
        a.platform.isNotBlank() && a.platform==b.platform && a.order==b.order &&
            a.order?.matches(Regex("[A-Za-z0-9_-]{6,}"))==true && a.order.any(Char::isDigit) &&
            a.order.any { it!='0' }
    } }) return BatchMatch.ORDER
    if (m==null || n==null || abs(keep.occurredAt-drop.occurredAt)>120000 ||
        account.type !in listOf(AccountType.CREDIT_CARD,AccountType.DEBIT_CARD)) return null
    val pair=listOf(keep.evidence.singleOrNull()?:return null,drop.evidence.singleOrNull()?:return null)
    val bank=pair.singleOrNull { it.platform in listOf("CMB","ICBC") } ?: return null
    val wallet=pair.singleOrNull { it.platform in listOf("ALIPAY","WECHAT","UNIONPAY") } ?: return null
    if(paymentChannel(bank.channel)!=paymentChannel(wallet.platform) ||
        institutionKey(bank.platform)!=institutionKey(account.institution)) return null
    return BatchMatch.CARD
}
