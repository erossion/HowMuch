package com.howmuch.app.data.repository

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import com.howmuch.app.data.local.*
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.interfaces.SyncResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RestoreGuard @Inject constructor(
    @ApplicationContext private val context: Context,
    private val provider: LocalEncryptedBackupProvider,
    private val db: HowMuchDatabase
) {
    private val mutex = Mutex()

    suspend fun restore(input: InputStream, password: String, previous: File,
                        migration:Int?=null, approve:suspend (String)->Boolean): SyncResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = context.noBackupFilesDir
            val file = File(root,"trial-${UUID.randomUUID()}.db")
            val stage = Room.databaseBuilder(context.applicationContext,HowMuchDatabase::class.java,file.absolutePath).build()
            try {
                val live = db.openHelper.writableDatabase
                val revision = live.revision()
                val stream = input.buffered()
                stream.mark(4)
                val magic = DataInputStream(stream).readInt()
                stream.reset()
                val readKey=if(migration!=null) {
                    require(magic==StreamEnvelope.MAGIC && migration in 5..6)
                    val secret=context.getSharedPreferences("upgrade-guard",0).getString("protected",null).orEmpty()
                    com.howmuch.app.data.preferences.MigrationSecret.open(secret)
                } else password
                val stamp = if(magic == StreamEnvelope.MAGIC) {
                    stage.withTransaction {
                        PortableLedger.read(stage.openHelper.writableDatabase,stream,readKey,root.usableSpace/2,true,migration)
                    }
                } else {
                    val snapshot = provider.decodeLegacy(stream.readBounded(),password)
                    snapshot.replaceLedger(RoomAccountingStore(stage,DatabaseSeeder(stage)))
                    Stamp(snapshot.exportedAt,0,snapshot.transactions.count { it.deletedAt==null }.toLong())
                }
                val trial = stage.openHelper.writableDatabase
                if(migration!=null) {
                    require(magic==StreamEnvelope.MAGIC)
                    DatabaseSeeder(stage).ensureSeeded()
                }
                PortableLedger.validate(trial)
                val accountIds=stage.accountDao().getAllRaw().map { it.id }.toSet()
                stage.categoryDao().getAllRaw()
                stage.parseRuleDao().getAllRaw()
                stage.merchantCategoryRuleDao().getAllRaw()
                stage.balanceCalibrationDao().getAllRaw()
                stage.budgetDao().getAllRaw()
                stage.tagDao().getAllRaw()
                var cursor=0L
                var time=Long.MIN_VALUE
                while(true) {
                    val page=stage.timeline().page(time,Long.MAX_VALUE,cursor)
                    if(page.isEmpty()) break
                    time=page.last().occurredAt
                    cursor=requireNotNull(stage.timeline().position(page.last().id))
                }
                val json=kotlinx.serialization.json.Json
                fun checkTemplate(tx:com.howmuch.app.data.local.entity.TransactionEntity,due:Long) {
                    require(tx.occurredAt==due && tx.baseAmountCents>0 && tx.originalAmountCents>0 &&
                        tx.exchangeRate.isFinite() && tx.exchangeRate>0 && tx.deletedAt==null &&
                        tx.fundsAt==null && tx.sourceAt==null && tx.evidence.isEmpty() && tx.externalOrderNo==null)
                    require(tx.accountId in accountIds)
                    if(tx.type==com.howmuch.app.domain.model.TransactionType.TRANSFER) {
                        require(tx.targetAccountId!=tx.accountId && tx.targetAccountId in accountIds)
                    } else require(tx.targetAccountId==null)
                }
                trial.query("SELECT anchor,draft,tags FROM schedule_series").use { cursor ->
                    while(cursor.moveToNext()) {
                        val template=json.decodeFromString<com.howmuch.app.data.local.entity.TransactionEntity>(cursor.getString(1))
                        checkTemplate(template,cursor.getLong(0))
                        json.decodeFromString<List<String>>(cursor.getString(2))
                    }
                }
                var afterPlan=""
                while(true) {
                    val plans=stage.timeline().planPage(afterPlan)
                    if(plans.isEmpty()) break
                    afterPlan=plans.last().id
                    for(plan in plans) {
                        val tx=plan.template()
                        require(tx.id==plan.id)
                        checkTemplate(tx,plan.due)
                        json.decodeFromString<List<String>>(plan.tags)
                    }
                }
                trial.query("SELECT beforeJson,afterJson FROM time_changes").use { rows ->
                    while(rows.moveToNext()) {
                        val before=json.decodeFromString<com.howmuch.app.data.local.entity.TransactionEntity>(rows.getString(0))
                        val after=json.decodeFromString<com.howmuch.app.data.local.entity.TransactionEntity>(rows.getString(1))
                        require(before.id==after.id && before.baseAmountCents==after.baseAmountCents && before.accountId==after.accountId)
                    }
                }
                check(trial.number("SELECT count(*) FROM transactions WHERE deletedAt IS NULL")==stamp.count)
                val seriesCount=trial.number("SELECT count(*) FROM schedule_series")
                val summary = "周期系列 $seriesCount 个。备份时间 ${java.util.Date(stamp.time)}，共 ${stamp.count} 笔。将整账替换，包括其他年份。原账将用本次密码另存。"
                if(!approve(summary)) return@withLock SyncResult(false,"已取消，账本未变")
                check(live.revision()==revision)
                val next = File(root,"before-${UUID.randomUUID()}.hmenc")
                check(PortableLedger.export(live,next,password).rev==revision)
                if(previous.exists()) check(previous.renameTo(File(root,"before-${UUID.randomUUID()}.hmenc")))
                check(next.renameTo(previous))
                currentCoroutineContext().ensureActive()
                db.withTransaction {
                    check(live.revision()==revision)
                    PortableLedger.copy(trial,live)
                    live.execSQL("UPDATE schedules SET reminded=1 WHERE closed=0")
                }
                SyncResult(true,"恢复完成，共 ${stamp.count} 笔。请在计划页核对后恢复提醒。",importedCount=stamp.count.toInt())
            } catch(e:CancellationException) { throw e }
            catch(_:Exception) { SyncResult(false,"未替换账本。请检查密码、文件、可用空间或核对期间的新流水。") }
            finally {
                stage.close()
                android.database.sqlite.SQLiteDatabase.deleteDatabase(file)
            }
        }
    }
}
