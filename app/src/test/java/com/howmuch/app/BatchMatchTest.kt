package com.howmuch.app

import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.*
import org.junit.Assert.*
import org.junit.Test

class BatchMatchTest {
    private val card=AccountEntity(id="card",name="test",institution="招商银行",type=AccountType.DEBIT_CARD)
    private fun row(id:String,platform:String,ms:Long=0L,posted:Boolean=false) = TransactionEntity(
        id=id,occurredAt=1700000000000L+ms,accountId=card.id,title="Coffee",merchant="Coffee",
        originalAmountCents=1500,baseAmountCents=1500,type=TransactionType.EXPENSE,mergedSources=platform,
        status=if(posted) TransactionStatus.BOOKED else TransactionStatus.PENDING_REVIEW,
        reviewReason=if(posted) null else ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT),
        evidence=listOf(SourceEvidence(platform,platform,"T123456",1700000000000L+ms,1500,"Coffee",null,"支付宝")))
    private fun match(vararg rows:TransactionEntity)=DuplicateDetector.detectSuspects(rows.toList())
        .singleOrNull()?.batchMatch(card,emptyList())

    @Test fun onlySupplement() {
        val a=row("a","ALIPAY",posted=true)
        val b=row("b","ALIPAY")
        assertEquals(BatchMatch.ORDER,match(a,b))
        assertNull(match(a,b.copy(status=TransactionStatus.BOOKED)))
        assertNull(match(a.copy(status=TransactionStatus.PENDING_REVIEW),b))
        assertNull(match(a,b.copy(userNote="keep")))
        assertNull(match(a,b.copy(dateOnly=true)))
        assertNull(match(a,b,row("c","ALIPAY")))
    }

    @Test fun channelBoundary() {
        val a=row("a","CMB",posted=true)
        val b=row("b","ALIPAY",120000)
        assertEquals(BatchMatch.CARD,match(a,b))
        assertNull(match(a,row("b","ALIPAY",120001)))
        assertNull(match(a,b.copy(merchant="Coffee2")))
        assertNull(match(a,b.copy(merchant=null)))
    }

    @Test fun strictMerchantBackfill() {
        val expense=TransactionType.EXPENSE
        val income=TransactionType.INCOME
        val row=com.howmuch.app.data.local.MerchantRow("1",expense,"Coffee","M",100,1)
        val rows=listOf(row,row.copy(id="2",type=income),row.copy(id="3",merchant=null,title="Coffee"))
        val rule=MerchantCategoryRuleEntity(merchantKeyword="Coffee",transactionType=expense,categoryId="food")
        val rules=listOf(rule,rule.copy(transactionType=income,categoryId="pay"))
        assertEquals(listOf("food","pay"),com.howmuch.app.ui.backfill(rows,rules).map {it.category})
        assertTrue(com.howmuch.app.ui.backfill(rows,listOf(rule.copy(deletedAt=1))).isEmpty())
        assertTrue(com.howmuch.app.ui.backfill(rows,listOf(rule,rule.copy(merchantKeyword="Cof",categoryId="other"))).isEmpty())
    }
}
