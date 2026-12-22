package com.howmuch.app

import com.howmuch.app.data.local.SeedData as D
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.*
import com.howmuch.app.domain.model.TransactionType.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** Synthetic data only. No customer statements or identifiers. */
class FundingRegressionTest {
    private val t = 1700000000000L
    private val card = D.ACC_CMB_DEBIT
    private val wallet = D.ACC_WECHAT
    private val s = InMemoryAccountingStore()
    private val accounting = AccountingEngine(s)
    private val r = BillImportReconciler(s,accounting)
    private val cl = LocalRuleCategoryClassifier(s)
    private val row = ImportedBillRow("微信账单",t,EXPENSE,1000,"M","","招商银行储蓄卡(8421)","A","8421",rawDirection="支出")
    private suspend fun bind(db: InMemoryAccountingStore = s) {
        db.upsertAccount(db.accounts.getValue(card).copy(cardLast4="8421"))
    }

    @Test fun preserveDebitAndRecognizeWalletOnlyWithStatus() = runTest {
        val csv = """交易时间,交易类型,交易对方,商品,收/支,金额(元),支付方式,当前状态,交易单号
2026-01-01 08:00:00,商户消费,M,M,支出,10.00,零钱,已全额退款,A
2026-01-02 08:00:00,商户退款,M,M,收入,10.00,零钱,退款成功,B
2026-01-03 08:00:00,微信红包,N,M,收入,5.00,/,已存入零钱,C
2026-01-04 08:00:00,其他,N,M,收入,5.00,/,已到账,D"""
        val rows = CsvBillParser.parseRows(csv.toByteArray(),false)
        assertEquals(listOf(EXPENSE,REFUND,INCOME,INCOME),rows.map { it.type })
        val p = r.preview(rows.reversed())
        assertNull(p.lines.first().account)
        assertEquals(wallet,p.lines[1].account?.id)
        r.applyReconciliation(p,cl)
        assertEquals(500L,s.accounts.getValue(wallet).balanceCents)
        assertNotNull(s.getAllTransactions().single { it.type==REFUND }.relatedTransactionId)
    }

    @Test fun bothArrivalOrdersAndUnboundMerge() = runTest {
        for (bound in listOf(true,false)) for (bankFirst in listOf(true,false)) {
            val db = InMemoryAccountingStore()
            if (bound) bind(db)
            val engine = DeduplicationFusionEngine(db,AccountingEngine(db))
            val a = ParsedEvent(DataSource.ALIPAY_NOTIFY,"test",EXPENSE,originalAmountCents=700,
                occurredAt=t,confidence=90,rawTitle="",rawContent="",fingerprint="A")
            val b = a.copy(source=DataSource.CMB_APP,cardLast4="8421",accountHint="招商银行储蓄卡",
                channelLinkHint="支付宝",fingerprint="B")
            val list = if (bankFirst) listOf(b,a) else listOf(a,b)
            list.forEachIndexed { i,e -> engine.ingestParsedEvent(e.copy(occurredAt=t+i*1000),LocalRuleCategoryClassifier(db)) }
            val g = DuplicateDetector.detectSuspects(db.getAllTransactions()).single()
            val tx = engine.mergeTransactionsManually(g.primary.id,g.duplicate.id)!!
            assertEquals(2,tx.evidence.size)
            assertEquals(if (bound) -700L else 0L,db.accounts.getValue(card).balanceCents)
            assertEquals(!bound,tx.unknownAccount)
            assertNull(engine.mergeTransactionsManually(g.primary.id,g.duplicate.id))
        }
    }

    @Test fun conflictingCardsAndOrdersCannotBeForced() {
        val a=TransactionEntity(type=EXPENSE,title="M",accountId=card,occurredAt=t,
            originalAmountCents=1000,baseAmountCents=1000,evidence=listOf(
                SourceEvidence("BILL_IMPORT","WECHAT","A",t,1000,"M",null,"微信")))
        val bank=a.copy(status=TransactionStatus.PENDING_REVIEW,reviewReason=NEEDS_ACCOUNT,
            evidence=listOf(a.evidence.single().copy(platform="CMB",last4="8421")))
        assertNotNull(mergeBlock(bank,bank.copy(id="b",evidence=listOf(bank.evidence.single().copy(platform="ICBC")))))
        assertNotNull(mergeBlock(a,a.copy(id="b",accountId=wallet)))
        assertNotNull(mergeBlock(a,a.copy(id="b",evidence=listOf(a.evidence.single().copy(order="B")))))
    }

    @Test fun withdrawalRequiresUniqueCorrectBankAndSplitsFee() = runTest {
        bind()
        s.upsertAccount(s.accounts.getValue(D.ACC_ICBC_DEBIT).copy(cardLast4="8421"))
        val e = ParsedEvent(DataSource.WECHAT_NOTIFY,"test",TRANSFER,TransferSubType.WECHAT_WITHDRAW,1000,
            feeCents=10,cardLast4="8421",targetAccountHint="招商银行储蓄卡",occurredAt=t,
            confidence=92,rawContent="",rawTitle="",fingerprint="W")
        val engine = DeduplicationFusionEngine(s,accounting)
        engine.ingestParsedEvent(e,cl)
        assertEquals(-1000L,s.accounts.getValue(wallet).balanceCents)
        assertEquals(990L,s.accounts.getValue(card).balanceCents)
        assertEquals(0L,s.accounts.getValue(D.ACC_ICBC_DEBIT).balanceCents)
        s.upsertAccount(s.accounts.getValue(card).copy(id="twin"))
        engine.ingestParsedEvent(e.copy(fingerprint="V",occurredAt=t+86400000),cl)
        assertEquals(990L,s.accounts.getValue(card).balanceCents)
        assertEquals(TransactionStatus.PENDING_REVIEW,s.getAllTransactions().first().status)
    }

    @Test fun feeConventionIsExplicitAndAtomic() = runTest {
        for (choice in listOf(null,true,false)) {
            val db=InMemoryAccountingStore()
            bind(db)
            val bills=BillImportReconciler(db,AccountingEngine(db))
            val w=row.copy(type=TRANSFER,business="零钱提现",rawDirection="/",feeCents=10)
            bills.applyReconciliation(bills.preview(listOf(w)),LocalRuleCategoryClassifier(db),feeIncluded=choice)
            assertEquals(when(choice){ null->0L;true->990L;false->1000L },db.accounts.getValue(card).balanceCents)
            assertEquals(when(choice){ null->0L;true->-1000L;false->-1010L },db.accounts.getValue(wallet).balanceCents)
        }
    }

    @Test fun postponedFeeCanBeConfirmedOnceEvenAfterBinding() = runTest {
        for (late in listOf(false,true)) for (gross in listOf(false,true)) {
            val db=InMemoryAccountingStore()
            if (!late) bind(db)
            val bills=BillImportReconciler(db,AccountingEngine(db))
            val w=row.copy(type=TRANSFER,business="零钱提现",rawDirection="/",feeCents=10)
            suspend fun apply(choice:Boolean?=null) = bills.applyReconciliation(
                bills.preview(listOf(w)), LocalRuleCategoryClassifier(db),feeIncluded=choice)
            assertEquals(0 to 1,apply())
            if (late) bind(db)
            assertEquals(0 to 0,apply())
            assertEquals(1 to 0,apply(gross))
            assertEquals(0 to 0,apply(!gross))
            assertEquals(2,db.getAllTransactions().size)
            assertEquals(1,db.getAllTransactions().single { it.type==TRANSFER }.evidence.size)
            assertEquals(if(gross)990L else 1000L,db.accounts.getValue(card).balanceCents)
            assertEquals(if(gross)-1000L else -1010L,db.accounts.getValue(wallet).balanceCents)
        }
    }

    @Test fun bindReplayRepairAndStalePlan() = runTest {
        val p=r.preview(listOf(row),"one")
        r.applyReconciliation(p,cl)
        val next=r.bind(p.offers.single(),card,p)
        assertTrue(next.lines.single().replay)
        assertEquals(0 to 0,r.applyReconciliation(r.preview(listOf(row),"reexport"),cl))
        val repair=HistoryRepair(s)
        val plan=repair.scan(next)
        assertEquals(1,plan.changes.size)
        repair.apply(plan)
        assertEquals(-1000L,s.accounts.getValue(card).balanceCents)
        assertTrue(runCatching { repair.apply(plan) }.isFailure)
        assertTrue(repair.scan(next).changes.isEmpty())
    }

    @Test fun bankAndPlatformBothOrders() = runTest {
        for (bankFirst in listOf(false,true)) for (kind in listOf(EXPENSE,REFUND,TRANSFER)) {
            val db=InMemoryAccountingStore()
            bind(db)
            val a=AccountingEngine(db)
            val bills=BillImportReconciler(db,a)
            val bank=row.copy(sourceLabel="招商银行流水",type=if(kind==REFUND) INCOME else EXPENSE,
                hasTimeOfDay=false,externalOrderNo=null,statementBalance=5000)
            val platform=row.copy(type=kind,business=if(kind==TRANSFER)"零钱充值" else "消费")
            val ordered=if(bankFirst)listOf(bank,platform) else listOf(platform,bank)
            ordered.forEach { bills.applyReconciliation(bills.preview(listOf(it)),LocalRuleCategoryClassifier(db)) }
            val g=DuplicateDetector.detectSuspects(db.getAllTransactions()).single()
            val merged=DeduplicationFusionEngine(db,a).mergeTransactionsManually(g.primary.id,g.duplicate.id)!!
            assertEquals(kind,merged.type)
            assertEquals(if(kind==REFUND)1000L else -1000L,db.accounts.getValue(card).balanceCents)
            assertEquals(if(kind==TRANSFER)1000L else 0L,db.accounts.getValue(wallet).balanceCents)
            assertEquals(1,db.getAllTransactions().size)
        }
    }

    @Test fun latePurchaseRechecksEarlierRefundAndRespectsUnlink() = runTest {
        bind()
        val refund=row.copy(type=REFUND,occurredAt=t+86400000,rawDirection="收入",externalOrderNo="R")
        val original=row.copy(sourceStatus="已全额退款")
        r.applyReconciliation(r.preview(listOf(refund)),cl)
        assertNull(s.getAllTransactions().single().relatedTransactionId)
        r.applyReconciliation(r.preview(listOf(original)),cl)
        val linked=s.getAllTransactions().single{it.type==REFUND}
        val debit=s.getAllTransactions().single{it.type==EXPENSE}
        assertEquals(debit.id,linked.relatedTransactionId)
        accounting.assignRefund(linked.id,linked.syncVersion,null)
        accounting.revisitRefunds(listOf(debit))
        assertNull(s.getTransactionById(linked.id)!!.relatedTransactionId)
        assertEquals(0L,s.accounts.getValue(card).balanceCents)
    }

    @Test fun failedFlushRollsBackBatch() = runTest {
        bind()
        val db=object:AccountingStore by s {
            override suspend fun upsertAccount(account:AccountEntity) = error("synthetic failure")
        }
        val bills=BillImportReconciler(db,AccountingEngine(db))
        val p=bills.preview(listOf(row,row.copy(externalOrderNo="B")))
        assertTrue(runCatching{bills.applyReconciliation(p,cl)}.isFailure)
        assertTrue(s.transactions.isEmpty()&&s.postings.isEmpty())
    }

    @Test fun midnightImportAcrossSmallAndIndexedBuckets() = runTest {
        bind()
        val day=java.time.LocalDate.parse("2025-01-01").atStartOfDay(ledgerZone).toInstant().toEpochMilli()
        val old=TransactionEntity(id="midnight",title="Coffee",merchant="Coffee",channel="微信",
            accountId=card,type=EXPENSE,originalAmountCents=1000,baseAmountCents=1000,
            occurredAt=day-60000L,mergedSources="CMB_APP")
        s.upsertTransaction(old)
        val incoming=row.copy(occurredAt=day+60000L,merchant="Coffee")
        for(size in 1..17) {
            if(size>1) s.upsertTransaction(old.copy(id="old-"+size,occurredAt=day-86400000L*size))
            if(size==1 || size>=16) {
                assertEquals("midnight",r.preview(listOf(incoming)).lines.single().matchedId)
                assertNull(r.preview(listOf(incoming.copy(occurredAt=day+240001L))).lines.single().matchedId)
            }
        }
    }
}
