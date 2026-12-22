package com.howmuch.app.data.local

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.howmuch.app.data.local.entity.TransactionEntity
import kotlinx.coroutines.flow.Flow

@kotlinx.serialization.Serializable
@Entity(tableName="schedules", indices=[Index("linked",unique=true),Index(value=["seriesId","periodIndex"],unique=true)])
data class Schedule(@PrimaryKey val id:String, val due:Long, val draft:String, val tags:String,
    val linked:String?=null, val closed:Boolean=false, val rejected:String="", val reminded:Boolean=false,
    val seriesId:String?=null,val periodIndex:Int?=null,val closeReason:String?=null)

@kotlinx.serialization.Serializable
@Entity(tableName="schedule_series")
data class ScheduleSeries(@PrimaryKey val id:String,val anchor:Long,val frequency:String,
    val draft:String,val tags:String,val paused:Boolean=false,val stopped:Boolean=false,val revision:Long=1)

@Entity(tableName="time_changes")
data class TimeChange(@PrimaryKey val id:String, val batch:String, val stamp:Long, val beforeJson:String, val afterJson:String)

@Entity(tableName="proof_index",primaryKeys=["owner","stamp"],indices=[Index("stamp")])
data class ProofIndex(val owner:String,val stamp:Long)

data class WindowRow(@Embedded val tx:TransactionEntity,val effectiveAt:Long,val cursorRowId:Long)

data class MerchantRow(val id:String, val type:com.howmuch.app.domain.model.TransactionType,
    val merchant:String?,val title:String,val baseAmountCents:Long,val syncVersion:Long)

data class LedgerSummaryRow(val id:String,val type:com.howmuch.app.domain.model.TransactionType,
    val status:com.howmuch.app.domain.model.TransactionStatus,val baseAmountCents:Long,val categoryId:String?)

@Dao
interface TimelineDao {
    @Query("""SELECT * FROM transactions WHERE deletedAt IS NULL AND status!='IGNORED'
        AND occurredAt BETWEEN :start AND :end AND baseAmountCents>=0 ORDER BY occurredAt DESC,id LIMIT 100""")
    suspend fun firstVisible(start:Long,end:Long):List<TransactionEntity>

    @Query("""SELECT id,status,type,baseAmountCents,categoryId FROM transactions
        WHERE deletedAt IS NULL AND status!='IGNORED' AND baseAmountCents>=0 AND occurredAt BETWEEN :start AND :end
        ORDER BY occurredAt DESC,id""")
    suspend fun visibleSummary(start:Long,end:Long):List<LedgerSummaryRow>

    @Query("""SELECT id,type,merchant,title,baseAmountCents,syncVersion FROM transactions
        WHERE +deletedAt IS NULL AND +status='BOOKED' AND ((categoryId=:expense AND type='EXPENSE')
        OR (categoryId=:income AND type='INCOME')) ORDER BY id""")
    suspend fun merchantRows(expense:String,income:String):List<MerchantRow>

    @Query("SELECT COUNT(*) FROM transactions WHERE deletedAt IS NULL AND status='PENDING_REVIEW'") suspend fun pendingCount():Int
    @Query("SELECT COUNT(*) FROM transactions WHERE deletedAt IS NULL AND status='PENDING_REVIEW'") fun pending():Flow<Int>
    @Query("SELECT COUNT(*) FROM transactions WHERE +deletedAt IS NULL AND +status='BOOKED' AND categoryId IN (:categories)") suspend fun unclassified(categories:List<String>):Int
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND status='PENDING_REVIEW' ORDER BY occurredAt DESC, id DESC LIMIT :limit") suspend fun pendingReviewList(limit:Int):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE +deletedAt IS NULL AND +status='BOOKED' AND categoryId IN (:categories) ORDER BY occurredAt DESC, id DESC LIMIT :limit") suspend fun unclassifiedList(categories:List<String>, limit:Int):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND status='PENDING_REVIEW' AND (occurredAt<:stamp OR (occurredAt=:stamp AND id<:last)) ORDER BY occurredAt DESC,id DESC LIMIT 100")
    suspend fun nextPending(stamp:Long,last:String):List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE +deletedAt IS NULL AND +status='BOOKED' AND categoryId IN (:categories) AND (occurredAt<:stamp OR (occurredAt=:stamp AND id<:last)) ORDER BY occurredAt DESC,id DESC LIMIT 100")
    suspend fun nextUnclassified(categories:List<String>,stamp:Long,last:String):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL ORDER BY occurredAt DESC,id LIMIT 8") suspend fun latest():List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND (type='REFUND' OR id IN (SELECT relatedTransactionId FROM transactions WHERE type='REFUND' AND relatedTransactionId IS NOT NULL))")
    suspend fun refundRows():List<TransactionEntity>
    @Query("SELECT * FROM transactions t WHERE t.deletedAt IS NULL AND t.status<>'IGNORED' AND t.baseAmountCents>0 AND EXISTS(SELECT 1 FROM transactions b WHERE b.id<>t.id AND b.deletedAt IS NULL AND b.status<>'IGNORED' AND b.baseAmountCents=t.baseAmountCents AND b.occurredAt BETWEEN t.occurredAt-129600000 AND t.occurredAt+129600000)")
    suspend fun suspects():List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND status<>'IGNORED' AND baseAmountCents>0 AND (sourceAt IS NOT NULL OR fundsAt IS NOT NULL)")
    suspend fun retimedSuspectSeeds():List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND status<>'IGNORED' AND baseAmountCents=:amount AND occurredAt BETWEEN :start AND :end")
    suspend fun sameAmountInWindow(amount:Long,start:Long,end:Long):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND status<>'IGNORED' AND baseAmountCents=:amount AND id IN (SELECT owner FROM proof_index WHERE stamp BETWEEN :start AND :end)")
    suspend fun sameAmountByProof(amount:Long,start:Long,end:Long):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE id IN (:ids) AND deletedAt IS NULL") suspend fun load(ids:List<String>):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND occurredAt BETWEEN :start AND :end AND (occurredAt>:start OR rowid>:after) ORDER BY occurredAt,rowid LIMIT 400")
    suspend fun page(start:Long,end:Long,after:Long):List<TransactionEntity>
    // Both arms are disjoint. Return the actual ordering key even across a 400-row tie.
    @Query("""SELECT t.*,occurredAt AS effectiveAt,t.rowid AS cursorRowId FROM transactions t
        WHERE deletedAt IS NULL AND +fundsAt IS NULL AND occurredAt BETWEEN :start AND :end
          AND (occurredAt>:start OR t.rowid>:after)
        UNION ALL SELECT t.*,fundsAt AS effectiveAt,t.rowid AS cursorRowId FROM transactions t
        WHERE deletedAt IS NULL AND fundsAt IS NOT NULL AND fundsAt BETWEEN :start AND :end
          AND (fundsAt>:start OR t.rowid>:after)
        ORDER BY effectiveAt,cursorRowId LIMIT 400""")
    suspend fun cashPage(start:Long,end:Long,after:Long):List<WindowRow>

    @Query("""SELECT t.*,occurredAt AS effectiveAt,t.rowid AS cursorRowId FROM transactions t
        WHERE deletedAt IS NULL AND occurredAt BETWEEN :start AND :end
          AND (occurredAt>:start OR t.rowid>:after) ORDER BY occurredAt,t.rowid LIMIT 400""")
    suspend fun windowPage(start:Long,end:Long,after:Long):List<WindowRow>
    @Query("SELECT rowid FROM transactions WHERE id=:id") suspend fun position(id:String):Long?
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND originalCurrency=:currency AND originalAmountCents=:amount AND accountId=:account AND status='BOOKED' AND id NOT IN (SELECT linked FROM schedules WHERE linked IS NOT NULL) ORDER BY occurredAt DESC")
    suspend fun findPayment(currency:String,amount:Long,account:String):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND type='EXPENSE' AND status='BOOKED' AND occurredAt<=:time AND originalCurrency=:currency AND baseAmountCents>=:amount ORDER BY occurredAt DESC")
    suspend fun refundCandidates(time:Long,currency:String,amount:Long):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND type='EXPENSE' AND status='BOOKED' AND accountId=:account AND originalCurrency=:currency AND occurredAt BETWEEN :start AND :end AND baseAmountCents>=:amount")
    suspend fun expenseWindow(account:String,currency:String,start:Long,end:Long,amount:Long):List<TransactionEntity>
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND relatedTransactionId IN (:ids)")
    suspend fun relatedRows(ids:List<String>):List<TransactionEntity>
    @Query("SELECT * FROM schedule_series WHERE id=:id") suspend fun series(id:String):ScheduleSeries?
    @Query("SELECT * FROM schedule_series") fun watchSeries():Flow<List<ScheduleSeries>>
    @Query("DELETE FROM schedule_series WHERE id=:id") suspend fun removeSeries(id:String)
    @Upsert suspend fun saveSeries(series:ScheduleSeries)
    @Query("SELECT * FROM schedules WHERE id>:after ORDER BY id LIMIT 200")
    suspend fun planPage(after:String):List<Schedule>
    @Query("SELECT * FROM schedules") suspend fun allPlans():List<Schedule>
    @Query("SELECT * FROM schedules WHERE closed=0 ORDER BY due") fun watch(): Flow<List<Schedule>>
    @Query("SELECT * FROM schedules WHERE id=:id") suspend fun plan(id:String): Schedule?
    @Query("SELECT * FROM transactions WHERE id IN (SELECT linked FROM schedules WHERE linked IS NOT NULL) AND deletedAt IS NULL AND mergedSources='MANUAL'") suspend fun manualPlans():List<TransactionEntity>
    @Query("SELECT * FROM schedules WHERE linked=:id") suspend fun linked(id:String): Schedule?
    @Query("SELECT * FROM schedules WHERE closed=0 AND reminded=0 AND due<=:now AND (seriesId IS NULL OR seriesId IN (SELECT id FROM schedule_series WHERE paused=0 AND stopped=0))") suspend fun due(now:Long):List<Schedule>
    @Query("DELETE FROM schedules WHERE id=:id") suspend fun removePlan(id:String)
    @Query("""SELECT linked FROM schedules WHERE linked IN (:ids)
        UNION SELECT relatedTransactionId FROM transactions WHERE deletedAt IS NULL AND relatedTransactionId IN (:ids)""")
    suspend fun protectedIds(ids:List<String>):List<String>
    @Query("SELECT linked FROM schedules WHERE linked IN (:ids)")
    suspend fun linkedIds(ids:List<String>):List<String>
    @Upsert suspend fun save(plan:Schedule)
    @Insert suspend fun record(changes: List<TimeChange>)
    @Query("SELECT * FROM time_changes WHERE batch=(SELECT batch FROM time_changes ORDER BY stamp DESC LIMIT 1)") suspend fun last():List<TimeChange>
    @Query("DELETE FROM time_changes WHERE id=:id") suspend fun drop(id:String)
    @Query("DELETE FROM proof_index WHERE owner=:id") suspend fun clearProof(id:String)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun index(proofs:List<ProofIndex>)
    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL AND (occurredAt BETWEEN :start AND :end OR fundsAt BETWEEN :start AND :end) ORDER BY occurredAt DESC,id DESC")
    suspend fun range(start:Long,end:Long):List<TransactionEntity>
}

internal val portableTables = listOf("accounts","categories","tags","transactions","transaction_tags",
    "budgets","parse_rules","merchant_category_rules","balance_calibration_logs","ledger_entries","schedule_series","schedules","time_changes")

internal suspend fun collectSuspectCandidates(dao: TimelineDao): List<TransactionEntity> {
    val windowMs = 36 * 60 * 60_000L
    val result = LinkedHashMap<String, TransactionEntity>()
    dao.suspects().forEach { result[it.id] = it }
    val times = mutableMapOf<Long, MutableSet<Long>>()
    for (seed in dao.retimedSuspectSeeds()) {
        result[seed.id] = seed
        val group = times.getOrPut(seed.baseAmountCents) { sortedSetOf() }
        seed.sourceAt?.let(group::add)
        seed.fundsAt?.let(group::add)
        seed.evidence.forEach { group.add(it.time) }
    }
    // Batch overlapping windows only. The detector still checks individual evidence times.
    for ((amount, stamps) in times) {
        val sorted = stamps.iterator()
        if (!sorted.hasNext()) continue
        val first = sorted.next()
        var start = first - windowMs
        var end = first + windowMs
        suspend fun collect() {
            dao.sameAmountInWindow(amount,start,end).forEach { result[it.id] = it }
            dao.sameAmountByProof(amount,start,end).forEach { result[it.id] = it }
        }
        for (stamp in sorted) {
            if (stamp - windowMs > end) {
                collect()
                start = stamp - windowMs
            }
            end = stamp + windowMs
        }
        collect()
    }
    return result.values.sortedBy { it.id }
}

internal fun rebuildProofs(sql:SupportSQLiteDatabase) {
    sql.execSQL("DELETE FROM proof_index")
    val converter = RoomConverters()
    sql.query("SELECT id,evidence FROM transactions WHERE evidence <> '[]'").use { c ->
        val insert = sql.compileStatement("INSERT OR IGNORE INTO proof_index VALUES (?,?)")
        insert.use {
            while(c.moveToNext()) {
                it.bindString(1,c.getString(0))
                converter.decodeEvidence(c.getString(1)).forEach { proof ->
                    insert.bindLong(2,proof.time)
                    insert.executeInsert()
                }
            }
        }
    }
}

val timeMigration = object:Migration(5,6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        for (name in listOf("sourceAt","fundsAt","sourceDateOnly")) db.execSQL("ALTER TABLE transactions ADD COLUMN $name INTEGER")
        for (name in listOf("sourceAt","fundsAt")) db.execSQL("CREATE INDEX index_transactions_$name ON transactions($name)")
        db.execSQL("CREATE INDEX hm_amount_time ON transactions(baseAmountCents,occurredAt)")
        db.execSQL("CREATE TABLE schedules (id TEXT NOT NULL PRIMARY KEY,due INTEGER NOT NULL,draft TEXT NOT NULL,tags TEXT NOT NULL,linked TEXT,closed INTEGER NOT NULL,rejected TEXT NOT NULL,reminded INTEGER NOT NULL)")
        db.execSQL("CREATE UNIQUE INDEX index_schedules_linked ON schedules(linked)")
        db.execSQL("CREATE TABLE time_changes (id TEXT NOT NULL PRIMARY KEY,batch TEXT NOT NULL,stamp INTEGER NOT NULL,beforeJson TEXT NOT NULL,afterJson TEXT NOT NULL)")
        db.execSQL("CREATE TABLE proof_index (owner TEXT NOT NULL,stamp INTEGER NOT NULL,PRIMARY KEY(owner,stamp))")
        db.execSQL("CREATE INDEX index_proof_index_stamp ON proof_index(stamp)")
        rebuildProofs(db)
    }
}

private val statsTables = listOf("transactions", "budgets", "accounts", "categories")

private fun ensureBookStamp(db:SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS book_stamp (id INTEGER PRIMARY KEY, rev INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO book_stamp VALUES (1,0)")
}

private fun ensureStatsStamp(db:SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS stats_stamp (id INTEGER PRIMARY KEY, rev INTEGER NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO stats_stamp VALUES (1,0)")
}

val timelineCallback = object: RoomDatabase.Callback() {
    override fun onOpen(db:SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS received_event (id TEXT PRIMARY KEY, processed INTEGER NOT NULL)")
        installRollups(db)
        db.execSQL("CREATE INDEX IF NOT EXISTS hm_amount_time ON transactions(baseAmountCents,occurredAt)")
        ensureBookStamp(db)
        ensureStatsStamp(db)
        db.execSQL("CREATE TABLE IF NOT EXISTS year_stamp (year TEXT PRIMARY KEY, rev INTEGER NOT NULL)")
        if(db.number("SELECT COUNT(*) FROM year_stamp")==0L) db.execSQL("INSERT OR IGNORE INTO year_stamp SELECT DISTINCT strftime('%Y',occurredAt/1000,'unixepoch','+8 hours'),0 FROM transactions")
        for (t in portableTables) for (op in listOf("INSERT","UPDATE","DELETE")) {
            db.execSQL("CREATE TRIGGER IF NOT EXISTS stamp_${t}_$op AFTER $op ON $t BEGIN UPDATE book_stamp SET rev=rev+1; END")
        }
        for (t in statsTables) for (op in listOf("INSERT","UPDATE","DELETE")) {
            db.execSQL("CREATE TRIGGER IF NOT EXISTS stats_stamp_${t}_$op AFTER $op ON $t BEGIN UPDATE stats_stamp SET rev=rev+1 WHERE id=1; END")
        }
        // Room REPLACE may omit the old-row delete trigger. Mark both dates before replacement.
        for ((op,expr) in listOf("BEFORE INSERT" to "(SELECT occurredAt FROM transactions WHERE id=NEW.id)",
            "AFTER INSERT" to "NEW.occurredAt","BEFORE DELETE" to "OLD.occurredAt",
            "BEFORE UPDATE" to "OLD.occurredAt","AFTER UPDATE" to "NEW.occurredAt")) {
            db.execSQL("""CREATE TRIGGER IF NOT EXISTS year_${op.replace(' ','_')} $op ON transactions
                WHEN $expr IS NOT NULL BEGIN
                INSERT OR REPLACE INTO year_stamp SELECT strftime('%Y',$expr/1000,'unixepoch','+8 hours'), rev+1 FROM book_stamp;
                END""")
        }
    }
}

// Export the source schema before making changes. A chained upgrade has no intermediate onOpen.
private fun protect(context:android.content.Context,db:SupportSQLiteDatabase,version:Int) {
    if (PortableLedger.schemaFor(version).keys.none { db.number("SELECT EXISTS(SELECT 1 FROM $it)")!=0L }) return
    val file = java.io.File(context.noBackupFilesDir,"upgrade-$version.hmenc")
    val settings = context.getSharedPreferences("upgrade-guard",0)
    val secret = com.howmuch.app.data.preferences.MigrationSecret
    val key = settings.getString("protected",null)?.let { secret.open(it) }
        ?: java.util.UUID.randomUUID().toString().also {
            val sealed = secret.seal(it)
            check(secret.open(sealed)==it && settings.edit().putString("protected",sealed).commit())
        }
    val next = java.io.File(file.parentFile,"migration-${java.util.UUID.randomUUID()}.partial")
    try {
        PortableLedger.export(db,next,key,version)
        check(next.renameTo(file)) { "无法保存升级保护副本" }
    } finally { next.delete() }
}

internal fun protectedMigration(context:android.content.Context) = object:Migration(5,6) {
    override fun migrate(db:SupportSQLiteDatabase) {
        protect(context,db,5)
        timeMigration.migrate(db)
    }
}

internal fun seriesMigration(context:android.content.Context) = object:Migration(6,7) {
    override fun migrate(db:SupportSQLiteDatabase) {
        ensureBookStamp(db)
        protect(context,db,6)
        db.execSQL("""CREATE TABLE schedule_series (id TEXT NOT NULL PRIMARY KEY,anchor INTEGER NOT NULL,
            frequency TEXT NOT NULL,draft TEXT NOT NULL,tags TEXT NOT NULL,paused INTEGER NOT NULL,
            stopped INTEGER NOT NULL,revision INTEGER NOT NULL)""")
        db.execSQL("ALTER TABLE schedules ADD COLUMN seriesId TEXT")
        db.execSQL("ALTER TABLE schedules ADD COLUMN periodIndex INTEGER")
        db.execSQL("ALTER TABLE schedules ADD COLUMN closeReason TEXT")
        db.execSQL("CREATE UNIQUE INDEX index_schedules_seriesId_periodIndex ON schedules(seriesId,periodIndex)")
    }
}
