package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.*
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.model.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

data class BookTime(val ms:Long,val dayOnly:Boolean=false) {
    val local get() = Instant.ofEpochMilli(ms).atZone(ledgerZone)
    fun date(day:LocalDate)=copy(ms=local.with(day).toInstant().toEpochMilli())
    fun shift(days:Long,minutes:Long):BookTime {
        require(!dayOnly || minutes==0L) { "只记录日期的流水不能按分钟平移" }
        return copy(ms=local.plusDays(days).plusMinutes(minutes).toInstant().toEpochMilli())
    }
    fun future(now:Long=System.currentTimeMillis()) = if(dayOnly) ms.ledgerDate()>now.ledgerDate() else ms>now
    fun display()=local.format(DateTimeFormatter.ofPattern(if(dayOnly) "yyyy-MM-dd" else "yyyy-MM-dd HH:mm"))
}
fun TransactionEntity.displayDate(cash:Boolean):TransactionEntity =
    if(cash && fundsAt!=null) copy(occurredAt=fundsAt,dateOnly=sourceDateOnly?:dateOnly) else this

fun TransactionEntity.bookTime()=BookTime(occurredAt,dateOnly)
fun TransactionEntity.retime(time:BookTime):TransactionEntity {
    if(bookTime()==time) return this
    require(!time.future()) { "已发生的流水不能移动到未来，请新建计划" }
    val fixed = evidence.isNotEmpty() || reconciled || mergedSources!="MANUAL"
    return copy(sourceAt=sourceAt?:occurredAt,sourceDateOnly=sourceDateOnly?:dateOnly,
        fundsAt=if(fixed) fundsAt?:occurredAt else null,coverage=if(fixed) coverage else null,
        occurredAt=time.ms,dateOnly=time.dayOnly)
}

internal class TimeEditor(private val store:RoomAccountingStore,private val dao:TimelineDao,private val engine:AccountingEngine) {
    suspend fun checkLinks(tx:TransactionEntity,changes:Map<String,TransactionEntity>) {
        val parent=tx.relatedTransactionId?.let { changes[it]?:store.getTransactionById(it) }
        if(tx.type==TransactionType.REFUND && parent!=null) require(parent.occurredAt<=tx.occurredAt) { "退款时间早于原消费，请核对关联" }
        for(child in store.getRelatedTransactions(tx.id)) {
            val next=changes[child.id]?:child
            if(child.type==TransactionType.REFUND) require(next.occurredAt>=tx.occurredAt) { "原消费时间晚于退款，请核对关联" }
        }
    }

    suspend fun apply(items:Map<TransactionEntity,BookTime>,undo:List<TimeChange> = emptyList()) = store.atomic {
        require(items.isNotEmpty()) { "没有可以安全修改的流水" }
        val batch=UUID.randomUUID().toString()
        val now=System.currentTimeMillis()
        val updates=linkedMapOf<String,TransactionEntity>()
        val entries=items.toMutableMap()
        for((old,time) in items) {
            require(old.status==TransactionStatus.BOOKED) { "待确认流水请单独编辑" }
            if(old.type==TransactionType.TRANSFER) store.getRelatedTransactions(old.id).filter { it.categoryId==SeedData.CAT_EXPENSE_FEE }.forEach {
                if(undo.isNotEmpty()) require(entries.containsKey(it)) { "关联手续费已变更，请先核对" }
                else {
                    require(entries[it]==null || entries[it]==time)
                    entries[it]=time
                }
            }
        }
        for((old,time) in entries) {
            if(old.categoryId==SeedData.CAT_EXPENSE_FEE && old.relatedTransactionId!=null)
                require(entries.keys.any { it.id==old.relatedTransactionId }) { "请与关联转账一起调整手续费" }
            check(store.getTransactionById(old.id)==old) { "流水已变化，请刷新" }
            val restore=undo.firstOrNull { Json.decodeFromString<TransactionEntity>(it.afterJson).id==old.id }
            val edited=if(restore!=null) Json.decodeFromString<TransactionEntity>(restore.beforeJson) else old.retime(time)
            if(edited.fundsAt==null && time.dayOnly && edited!=old) require(store.getCalibrationLogs().none {
                it.accountId in listOf(old.accountId,old.targetAccountId) && it.occurredAt.ledgerDate()==time.ms.ledgerDate()
            }) { "当日存在余额校准，请先核对实际时分" }
            updates[old.id]=edited.copy(syncVersion=old.syncVersion+1,updatedAt=now,userConfirmed=true)
        }
        updates.values.forEach { checkLinks(it,updates) }
        val history=entries.keys.map { old ->
            val changed=updates.getValue(old.id)
            if(old.postings()!=changed.postings()) {
                engine.applyBalanceEffect(old,true)
                engine.applyBalanceEffect(changed)
            }
            store.upsertTransaction(changed)
            TimeChange(UUID.randomUUID().toString(),batch,now,Json.encodeToString(old),Json.encodeToString(changed))
        }
        if(undo.isEmpty()) dao.record(history) else undo.forEach { dao.drop(it.id) }
        history.size
    }
}
