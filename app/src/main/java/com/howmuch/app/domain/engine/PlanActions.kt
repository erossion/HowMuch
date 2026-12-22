package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.*
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal class PlanActions(
    private val store:RoomAccountingStore,
    private val timeline:TimelineDao,
    private val accountingEngine:AccountingEngine,
    private val fusionEngine:DeduplicationFusionEngine,
    private val activeTag:suspend ()->String? = { null }
) {
    suspend fun changePlan(plan:Schedule,expected:ScheduleSeries?,action:String,time:BookTime?=null,
                   cents:Long?=null,preview:List<Long> = emptyList()) {
        store.atomic {
            require(!plan.closed && timeline.plan(plan.id)==plan &&
                plan.seriesId==expected?.id && (expected==null || timeline.series(expected.id)==expected)) { "计划已更新，请重新预览" }
            if(action=="date") {
                require(expected==null || requireNotNull(time).ms < expected.dateAt(requireNotNull(plan.periodIndex)+1)) {
                    "本期时间需早于下一期"
                }
                store.savePlan(plan.adjust(requireNotNull(time)))
            } else if(expected==null) {
                require(action=="WEEK" || action=="MONTH")
                val item=ScheduleSeries(UUID.randomUUID().toString(),plan.due,action,plan.draft,plan.tags)
                store.saveSeries(item)
                store.savePlan(plan.copy(seriesId=item.id,periodIndex=0))
            } else when(action) {
                "pause" -> {
                    store.saveSeries(expected.copy(paused=!expected.paused,revision=expected.revision+1))
                    if(expected.paused) store.savePlan(plan.copy(reminded=false))
                }
                "stop" -> store.finishPlan(plan,plan.copy(closed=true,closeReason="STOPPED"))
                "skip","catch" -> {
                    var current=plan
                    val count=if(action=="skip") 1 else {
                        require(preview.size>=2 && expected.dueDates(plan)==preview) { "请重新核对漏期清单" }
                        preview.size-1
                    }
                    repeat(count) {
                        current=requireNotNull(store.finishPlan(current,current.copy(closed=true,closeReason="SKIPPED")))
                    }
                }
                "amount","both" -> {
                    val value=requireNotNull(cents)
                    store.saveSeries(expected.adjustAmount(value))
                    if(action=="both") {
                        val draft=plan.template().copy(baseAmountCents=value,originalAmountCents=value)
                        store.savePlan(plan.copy(draft=Json.encodeToString(draft),rejected="",reminded=false))
                    }
                }
                else -> error("未知操作")
            }
            Unit
        }
    }

    suspend fun suggestions(plan:Schedule,entire:Boolean=false):List<TransactionEntity> {
        if(entire) {
            val draft=plan.template()
            return timeline.findPayment(draft.originalCurrency,draft.originalAmountCents,draft.accountId)
                .filter { draft.sameOriginalPayment(it) && it.id !in plan.rejected.split(",") }
        }
        val span=3*86400000L
        val candidates=plan.candidates(store.byProof(plan.due-span,plan.due+span))
        val linked=candidates.map { it.id }.chunked(400).flatMap { timeline.linkedIds(it) }.toSet()
        return candidates.filter { it.id !in linked && !it.unknownAccount }
    }
    suspend fun resolve(
        plan: Schedule,
        match: TransactionEntity? = null,
        action: String = "link",
        companion: TransactionEntity? = null,
        allowFxDifference: Boolean = false,
        expectedCandidateIds: List<String>? = null
    ) {
        store.atomic {
            require(timeline.plan(plan.id)==plan && !plan.closed) { "计划已更新" }
            val draft=plan.template()
            if(action=="link" || action=="book") {
                require(!draft.bookTime().future()) { "请先把计划调整到实际发生时间" }
                val accounts=listOfNotNull(draft.accountId,draft.targetAccountId)
                require(accounts.distinct().size==if(draft.type==TransactionType.TRANSFER) 2 else 1)
                require(accounts.all { store.getAccountById(it)?.let { a -> !a.isArchived && a.deletedAt==null }==true }) { "账户已停用，请先恢复" }
            }
            val update=when(action) {
                "cancel" -> plan.copy(closed=true)
                "enable" -> plan.copy(reminded=false)
                "reject" -> plan.copy(rejected=plan.rejected+","+requireNotNull(match).id)
                "book" -> {
                    require(!draft.bookTime().future() && suggestions(plan).isEmpty()) { "请先核对日期和候选流水" }
                    require(store.getTransactionById(draft.id)==null)
                    require(!draft.dateOnly || !hasSameDayCalibration(store, draft.occurredAt, draft.accountId, draft.targetAccountId)) { "同日有余额校准，请设置实际时分" }
                    val tx=draft.copy(status=TransactionStatus.BOOKED,reviewReason=null,candidateId=null,userConfirmed=true,createdAt=System.currentTimeMillis(),updatedAt=System.currentTimeMillis())
                    store.upsertTransaction(tx)
                    accountingEngine.applyBalanceEffect(tx)
                    if(tx.type==TransactionType.REFUND) accountingEngine.findAndLinkRefundTarget(tx)
                    val tags=Json.decodeFromString<List<String>>(plan.tags)+listOfNotNull(activeTag())
                    val active=store.getTags().filter { it.deletedAt==null }.map { it.id }.toSet()
                    store.setTransactionTags(tx.id,tags.distinct().filter { it in active })
                    plan.copy(linked=tx.id,closed=true)
                }
                "link" -> {
                    val row=requireNotNull(match)
                    val rejected=plan.rejected.split(",").toSet()
                    require(!row.unknownAccount && row.id !in rejected)
                    require(store.getTransactionById(row.id)==row && timeline.linked(row.id)==null) { "流水已变化或已关联其他计划" }
                    require(draft.sameOriginalPayment(row)) { "账本、账户、类型或原币金额与计划不符" }
                    if(draft.isFxBaseMismatchWith(row)) {
                        require(allowFxDifference) { "外币折算基币金额与计划不同，请确认差额后再关联" }
                    }
                    if(companion!=null) {
                        require(companion.id !in rejected && companion.id != row.id) { "伴随流水已排除或无效，请刷新核对" }
                        require(store.getTransactionById(companion.id)==companion && timeline.linked(companion.id)==null) { "伴随流水已变化，请刷新核对" }
                        require(companion.ledgerId==draft.ledgerId && (companion.unknownAccount || draft.sameOriginalPayment(companion))) { "伴随流水与计划不符" }
                        if(expectedCandidateIds!=null) {
                            val freshIds=suggestions(plan,entire=false).map { it.id }.toSet()
                            require(freshIds.all { it in expectedCandidateIds }) { "新增了同额候选流水，请刷新重新核对" }
                        }
                        val suspects=DuplicateDetector.detectSuspects(collectSuspectCandidates(timeline),emptySet())
                        if(suspects.any { (it.primary.id==row.id || it.duplicate.id==row.id || it.primary.id==companion.id || it.duplicate.id==companion.id) && it.alternatives.size>1 }) {
                            require(false) { "候选关系已变化，请刷新重新核对" }
                        }
                        val merged=fusionEngine.mergeTransactionsManually(row.id,companion.id)
                        require(merged!=null && merged.status==TransactionStatus.BOOKED && draft.sameOriginalPayment(merged) && (allowFxDifference || draft.samePayment(merged))) { "请先核对两份来源、资金账户与同日校准" }
                        plan.copy(linked=merged.id,closed=true)
                    } else {
                        if(row.status!=TransactionStatus.BOOKED) {
                            require(row.candidateId==null && !row.hasReviewReason) { "请先在流水页核对重复、金额和资金账户" }
                            accountingEngine.confirmIndependent(row.id,row.accountId,row.targetAccountId)
                        }
                        plan.copy(linked=row.id,closed=true)
                    }
                }
                else -> error("未知计划操作")
            }
            store.finishPlan(plan,update)
            Unit
        }
    }
}
