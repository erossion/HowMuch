package com.howmuch.app.data.repository

import com.howmuch.app.data.local.HowMuchDatabase
import com.howmuch.app.data.local.PortableLedger
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.engine.acceptsLinkedTransaction
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

// Retain only the last committed command. A nested operation shares the outer frame.
internal class UndoFrame(private val db: HowMuchDatabase) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<UndoFrame>
    private val parts = linkedMapOf<String, PreviousValues>()
    suspend fun capture(kind: String, id: String, before: suspend () -> PreviousValues) {
        val key = "$kind/$id"
        if (key !in parts) parts[key] = before()
    }

    suspend fun commit() {
        if (parts.isEmpty()) return
        val dao = db.historyDao()
        dao.clearUndo()
        val token = UUID.randomUUID().toString()
        dao.save(parts.map { (key, value) -> UndoPart(key, token, Json.encodeToString(PreviousValues.serializer(),value)) })
    }
}

internal suspend fun HowMuchDatabase.revertLatest(token: String): List<String> {
    val history = historyDao()
    val parts = history.parts(token)
    require(parts.isNotEmpty()) { "已有后续记账，未执行撤销" }
    val transactions = mutableListOf<String>()
    val schedules = mutableListOf<String>()
    for (part in parts) {
        val old = Json.decodeFromString(PreviousValues.serializer(),part.payload)
        val id = old.id
        when (part.rowKey.substringBefore('/')) {
            "tx" -> {
                transactions += id
                tagDao().clearTagsForTransaction(id)
                transactionDao().removeEntries(id)
                history.cancel(id)
                timeline().clearProof(id)
                val previous = old.transaction
                if (!old.planAware && previous == null) {
                    timeline().linked(id)?.let { timeline().save(it.copy(linked=null,closed=false,reminded=true)) }
                }
                previous?.let { tx -> timeline().index(tx.evidence.map { com.howmuch.app.data.local.ProofIndex(id,it.time) }.distinct()) }
                if (previous == null) history.removeTransaction(id)
                else {
                    transactionDao().upsert(previous)
                    transactionDao().addEntries(previous.postings())
                    tagDao().upsertAllCrossRefs(old.tags.map { TransactionTagCrossRef(id,it) })
                }
            }
            "account" -> old.account?.let { accountDao().upsert(it) } ?: history.removeAccount(id)
            "log" -> old.calibration?.let { balanceCalibrationDao().upsert(it) } ?: history.removeLog(id)
            "rule" -> old.rule?.let { merchantCategoryRuleDao().upsert(it) } ?: history.removeRule(id)
            "series" -> old.series?.let { timeline().saveSeries(it) } ?: timeline().removeSeries(id)
            "schedule" -> {
                schedules += id
                old.plan?.let { timeline().save(it) } ?: timeline().removePlan(id)
            }
            "raw" -> when {
                !old.rawExisted -> rawEventDao().deleteById(id)
                old.rawMerged!=null && old.rawUpdated!=null -> history.restoreEvent(id,old.rawOwner,old.rawMerged,old.rawUpdated)
                else -> history.assign(id,old.rawOwner)
            }
        }
    }
    val checkedPlans = linkedMapOf<String, com.howmuch.app.data.local.Schedule>()
    for (txId in transactions.distinct()) {
        timeline().linked(txId)?.let { checkedPlans[it.id] = it }
    }
    for (planId in schedules.distinct()) {
        timeline().plan(planId)?.let { checkedPlans[it.id] = it }
    }
    for (plan in checkedPlans.values) {
        val linkedId = plan.linked ?: continue
        val tx = transactionDao().getById(linkedId)
        require(plan.closed && tx != null && plan.acceptsLinkedTransaction(tx)) {
            "撤销将破坏计划关联，已取消撤销"
        }
    }
    com.howmuch.app.data.local.PortableLedger.validateScheduleAndEntryIntegrity(openHelper.writableDatabase)
    if (history.repairToken() == token) history.clearRepair()
    history.clearUndo()
    return transactions
}
