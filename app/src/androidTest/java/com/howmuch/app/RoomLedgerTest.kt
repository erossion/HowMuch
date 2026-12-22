package com.howmuch.app

import androidx.room.Room
import androidx.room.withTransaction
import com.howmuch.app.ui.window
import com.howmuch.app.ui.overviewText
import com.howmuch.app.ui.MainUiState
import androidx.test.platform.app.InstrumentationRegistry
import com.howmuch.app.data.local.*
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class RoomLedgerTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "room-check-" + UUID.randomUUID() + ".db"
    private fun open() = Room.databaseBuilder(context, HowMuchDatabase::class.java, name)
        .addMigrations(ledgerMigration, historyMigration, reviewMigration, fundingMigration, timeMigration,seriesMigration(context)).addCallback(timelineCallback).build()
    private suspend fun withDatabase(block: suspend (HowMuchDatabase) -> Unit) {
        val database = open()
        try { block(database) } finally { database.close() }
    }
    private fun store(db: HowMuchDatabase) = RoomAccountingStore(db,DatabaseSeeder(db))
    private val event = ParsedEvent(DataSource.ALIPAY_NOTIFY,"synthetic",TransactionType.EXPENSE,
        originalAmountCents=2000,merchant="商户甲",cardLast4="4321",occurredAt=1768874400000L,
        confidence=100,rawTitle="",rawContent="",fingerprint="A",externalOrderNo="A1")

    @Test fun repairSurvivesRestartAndProtectsLaterChanges() = runBlocking {
        val card = com.howmuch.app.data.local.SeedData.ACC_CMB_DEBIT
        val row = ImportedBillRow("微信账单",1700000000000L,TransactionType.EXPENSE,
            700L,"M","","招商银行储蓄卡(8421)","ORDER-A","8421",rawDirection="支出")
        withDatabase { db ->
            val s = store(db)
            val bills = BillImportReconciler(s,AccountingEngine(s))
            val p = bills.preview(listOf(row))
            bills.applyReconciliation(p,LocalRuleCategoryClassifier(s))
            bills.bind(p.offers.single(),card,p)
            s.commitRepair(HistoryRepair(s).scan())
            assertEquals(-700L,s.getAccountById(card)!!.balanceCents)
        }
        withDatabase { db ->
            val s = store(db)
            s.undoRepair()
            assertEquals(0L,s.getAccountById(card)!!.balanceCents)
            assertEquals(TransactionStatus.PENDING_REVIEW,s.getAllTransactions().single().status)
            s.commitRepair(HistoryRepair(s).scan())
            val tx = s.getAllTransactions().single()
            s.atomic { s.upsertTransaction(tx.copy(userNote="edited",syncVersion=tx.syncVersion+1)) }
            assertTrue(runCatching { s.undoRepair() }.isFailure)
            assertEquals("edited",s.getAllTransactions().single().userNote)
        }
    }

    @Test fun encryptedRotationAndTrialRestore() = runBlocking {
        val folder = java.io.File(context.noBackupFilesDir, name).apply { mkdirs() }
        val app = context
        val isolated = object : android.content.ContextWrapper(app) {
            override fun getNoBackupFilesDir() = folder
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
            override fun getDatabasePath(key: String) = app.getDatabasePath(name)
        }
        check(!context.getSharedPreferences("backup_schedule_v1", 0).contains("sealed"))
        try {
            withDatabase { db ->
                val live = store(db)
                val id = SeedData.ACC_CMB_DEBIT
                live.upsertAccount(live.getAccountById(id)!!.copy(balanceCents=100000,cardLast4="4321"))
                val provider = LocalEncryptedBackupProvider(live, kotlinx.serialization.json.Json { encodeDefaults = true })
                val guard = com.howmuch.app.data.repository.RestoreGuard(isolated, provider,db)
                val jobs = com.howmuch.app.service.ManagedBackups(isolated,provider,db)
                val fallback = java.io.File(folder, "pre-restore.hmenc")
                try {
                    assertFalse(jobs.info().enabled)
                    jobs.enable("synthetic-backup-7", null)
                    assertTrue(jobs.info().enabled)
                    val work = androidx.work.WorkManager.getInstance(app)
                        .getWorkInfosForUniqueWork("encrypted-ledger-backup")
                        .get(10, java.util.concurrent.TimeUnit.SECONDS)
                    assertTrue(work.any { it.state == androidx.work.WorkInfo.State.ENQUEUED })
                    val first = jobs.info().copies.single()
                    assertTrue(first.readBytes().take(4).toByteArray().decodeToString() == "HME2")
                    assertFalse(isolated.getSharedPreferences("backup_schedule_v1", 0).all.toString().contains("synthetic-backup-7"))
                    val clean = jobs.read(first.name).use { it.readBytes() }
                    DeduplicationFusionEngine(live, AccountingEngine(live)).ingestParsedEvent(event, LocalRuleCategoryClassifier(live))
                    assertEquals(98000L, live.getAccountById(id)!!.balanceCents)
                    assertFalse(guard.restore(clean.inputStream(), "wrong", fallback) { true }.success)
                    assertFalse(fallback.exists())
                    assertEquals(98000L, live.getAccountById(id)!!.balanceCents)
                    assertFalse(guard.restore(clean.inputStream(),"synthetic-backup-7",fallback) { false }.success)
                    assertFalse(fallback.exists())
                    assertTrue(guard.restore(clean.inputStream(), "synthetic-backup-7", fallback) { true }.success)
                    assertEquals(100000L, live.getAccountById(id)!!.balanceCents)
                    assertTrue(live.getAllTransactions().isEmpty())
                    assertTrue(guard.restore(fallback.inputStream(), "synthetic-backup-7", fallback) { true }.success)
                    assertEquals(98000L, live.getAccountById(id)!!.balanceCents)
                    assertEquals(-2000L, live.entries(live.getAllTransactions().single().id).single().deltaCents)
                    repeat(7) { jobs.runScheduled() }
                    assertEquals(7, jobs.info().copies.count { it.name.startsWith("snapshot-") })
                    assertFalse(first.exists())
                    assertTrue(jobs.info().databaseBytes > 0)
                } finally { jobs.disable() }
                assertFalse(jobs.info().enabled)
                assertEquals(7,jobs.info().copies.count { it.name.startsWith("snapshot-") })
                assertEquals(1,jobs.info().copies.count { it.name.startsWith("before-") })
                val sql=db.openHelper.readableDatabase
                val key="synthetic-backup-7"
                val source=java.io.File(folder,"verified.hmenc")
                val stamp=PortableLedger.export(sql,source,key)
                jobs.monthly(true)
                val startMonth = java.time.LocalDate.of(2029,1,1)
                for (i in 0L..11L) jobs.archives(source,stamp.rev,null,now=startMonth.plusMonths(i))
                // Simulate January being copied last, with all other file times tied.
                jobs.info().copies.filter { it.name.startsWith("month-") }.forEach {
                    assertTrue(it.setLastModified(if (it.name.startsWith("month-2029-01")) 1900000000000L else 1700000000000L))
                }
                for (i in listOf(12L, 11L, 12L)) jobs.archives(source,stamp.rev,null,now=startMonth.plusMonths(i))
                val firstYear=jobs.info().copies.first { it.name.startsWith("year-2026-R") }
                val months=jobs.info().copies.filter { it.name.startsWith("month-") }
                assertEquals(12,months.size)
                assertEquals((1L..12L).map { startMonth.plusMonths(it).toString().take(7) }.toSet(),
                    months.map { it.name.removePrefix("month-").take(7) }.toSet())
                val tx=live.getAllTransactions().single()
                live.upsertTransaction(tx.copy(title="changed once"))
                live.upsertTransaction(tx.copy(title="changed twice"))
                val revised=java.io.File(folder,"new.hmenc")
                val newStamp=PortableLedger.export(sql,revised,key)
                repeat(2) { jobs.archives(revised,newStamp.rev,null,now=java.time.LocalDate.of(2030,1,1)) }
                assertTrue(firstYear.isFile)
                assertEquals(2,jobs.info().copies.count { it.name.startsWith("year-2026-R") })
                assertFalse(isolated.getSharedPreferences("backup_schedule_v1", 0).contains("sealed"))
            }
        } finally {
            context.deleteDatabase(name)
            context.deleteSharedPreferences("$name-backup_schedule_v1")
            folder.deleteRecursively()
        }
        Unit
    }

    @Test fun rollbackAndConcurrentRetryAcrossReopen() = runBlocking {
        try {
            withDatabase { db ->
                val s = store(db)
                val id = SeedData.ACC_CMB_DEBIT
                s.upsertAccount(s.getAccountById(id)!!.copy(balanceCents=100000,cardLast4="4321"))
                val broken = object : AccountingStore by s {
                    override suspend fun upsertRawEvent(event: RawEventEntity) {
                        error("fault after posting")
                    }
                }
                val local = LocalRuleCategoryClassifier(s)
                val failure = runCatching {
                    DeduplicationFusionEngine(broken,AccountingEngine(broken)).ingestParsedEvent(event,local)
                }
                assertEquals("fault after posting",failure.exceptionOrNull()?.message)
                assertTrue(s.getAllTransactions().isEmpty())
                assertTrue(s.entriesAfter(id,0).isEmpty())
                assertEquals(100000L,s.getAccountById(id)!!.balanceCents)
                (1..4).map { async(Dispatchers.IO) {
                    DeduplicationFusionEngine(s,AccountingEngine(s)).ingestParsedEvent(event,local)
                } }.awaitAll()
            }
            withDatabase { db ->
                val s = store(db)
                val outcome = DeduplicationFusionEngine(s,AccountingEngine(s)).ingestParsedEvent(event,LocalRuleCategoryClassifier(s))
                assertEquals(IngestionOutcome.DuplicateIgnored,outcome)
                val tx = s.getAllTransactions().single()
                assertEquals("A1",tx.evidence.single().order)
                assertEquals(-2000L,s.entries(tx.id).single().deltaCents)
                assertEquals(98000L,s.getAccountById(tx.accountId)!!.balanceCents)
                val token = requireNotNull(s.undoToken().first())
                AccountingEngine(s).softDeleteTransaction(tx.id)
                assertTrue(runCatching { s.undo(token) }.isFailure)
                assertEquals(100000L,s.getAccountById(tx.accountId)!!.balanceCents)
                s.undo(requireNotNull(s.undoToken().first()))
                assertEquals(98000L,s.getAccountById(tx.accountId)!!.balanceCents)
                assertEquals(tx,s.getAllTransactions().single())
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun v1UpgradePreservesBalancesAndRebuildsEntries() = runBlocking {
        try {
            val input = InstrumentationRegistry.getInstrumentation().context.assets
                .open("com.howmuch.app.data.local.HowMuchDatabase/1.json").bufferedReader().use { it.readText() }
            val schema = org.json.JSONObject(input).getJSONObject("database").getJSONArray("entities")
            context.openOrCreateDatabase(name,0,null).use { db ->
                for (i in 0 until schema.length()) {
                    val entity = schema.getJSONObject(i)
                    val table = entity.getString("tableName")
                    fun sql(text: String) = db.execSQL(text.replace("\${TABLE_NAME}",table))
                    sql(entity.getString("createSql"))
                    val indexes = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indexes.length()) sql(indexes.getJSONObject(j).getString("createSql"))
                }
                db.execSQL("""INSERT INTO accounts(id,name,type,institution,balanceCents,creditLimitCents,creditUsedCents,currency,isArchived,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('D','Test','DEBIT_CARD','Test',98000,0,0,'CNY',0,'D',1,1,1)""")
                db.execSQL("""INSERT INTO transactions(id,ledgerId,type,status,title,originalAmountCents,originalCurrency,exchangeRate,baseAmountCents,accountId,userNote,autoNote,confidence,occurredAt,reconciled,sourceCount,mergedSources,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('A','default','EXPENSE','BOOKED','A',2000,'CNY',1,2000,'D','','',100,1,0,1,'MANUAL','A',1,1,1)""")
                // The old engine allowed a transfer without a destination and debited D once.
                db.execSQL("""INSERT INTO transactions(id,ledgerId,type,status,title,originalAmountCents,originalCurrency,exchangeRate,baseAmountCents,accountId,userNote,autoNote,confidence,occurredAt,reconciled,sourceCount,mergedSources,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('T','default','TRANSFER','BOOKED','T',500,'CNY',1,500,'D','keep','',100,2,0,1,'MANUAL','T',2,2,1)""")
                db.execSQL("UPDATE accounts SET balanceCents=97500 WHERE id='D'")
                db.version = 1
            }
            // Force the protected migration to fail before schema changes, then retry.
            val dir = java.io.File(context.noBackupFilesDir, name)
            val app = context
            val isolated = object : android.content.ContextWrapper(app) {
                override fun getNoBackupFilesDir() = dir
                override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
            }
            fun guarded() = Room.databaseBuilder(context, HowMuchDatabase::class.java, name)
                .addMigrations(ledgerMigration, historyMigration, reviewMigration, fundingMigration, protectedMigration(isolated),seriesMigration(isolated))
                .addCallback(timelineCallback).build()
            dir.writeText("synthetic blocker")
            val blocked = guarded()
            try {
                assertTrue(runCatching { DatabaseSeeder(blocked).ensureSeeded() }.isFailure)
            } finally { blocked.close() }
            context.openOrCreateDatabase(name,0,null).use { db ->
                assertEquals(1,db.version)
                assertEquals(2L,android.database.DatabaseUtils.queryNumEntries(db,"transactions"))
            }
            check(dir.delete() && dir.mkdir())
            val db = guarded()
            try {
                val s = store(db)
                DatabaseSeeder(db).ensureSeeded()
                assertTrue(java.io.File(dir,"upgrade-5.hmenc").length()>21L)
                val upgrade=java.io.File(dir,"upgrade-6.hmenc")
                assertTrue(upgrade.length()>21L)
                val guard=com.howmuch.app.data.repository.RestoreGuard(isolated,
                    LocalEncryptedBackupProvider(s,kotlinx.serialization.json.Json { encodeDefaults=true }),db)
                assertFalse(upgrade.inputStream().use {
                    guard.restore(it,"backup-key",java.io.File(dir,"wrong.hmenc"),5) { true }.success
                })
                assertTrue(upgrade.inputStream().use {
                    guard.restore(it,"backup-key",java.io.File(dir,"copy.hmenc"),6) { true }.success
                })
                assertEquals(97500L,s.getAccountById("D")!!.balanceCents)
                val legacy = requireNotNull(s.getTransactionById("T"))
                assertEquals(LEGACY_TRANSFER_REVIEW, legacy.reviewReason)
                assertEquals("keep", legacy.userNote)
                assertEquals(-500L,s.entries("T").single().deltaCents)
                val provider = LocalEncryptedBackupProvider(s, kotlinx.serialization.json.Json { encodeDefaults = true })
                val saved = provider.exportSnapshot("synthetic-migration")
                assertTrue(provider.importSnapshot(saved,"synthetic-migration").success)
                assertEquals(legacy,s.getTransactionById("T"))
                assertEquals(97500L,s.getAccountById("D")!!.balanceCents)
                AccountingEngine(s).softDeleteTransaction("T")
                assertEquals(98000L,s.getAccountById("D")!!.balanceCents)
                assertEquals(-2000L,s.entries("A").single().deltaCents)
                AccountingEngine(s).softDeleteTransaction("A")
                assertEquals(100000L,s.getAccountById("D")!!.balanceCents)
            } finally { db.close(); dir.deleteRecursively() }
        } finally { context.deleteDatabase(name) }
    }
    @Test fun movedEvidenceUndoAndPlan() = runBlocking {
        try {
            withDatabase { db ->
                val s=store(db)
                val engine=AccountingEngine(s)
                val dao=db.timeline()
                val edit=TimeEditor(s,dao,engine)
                val proof=SourceEvidence("BILL_IMPORT","CMB",null,event.occurredAt,2000,null,"4321",null,true,"day-row")
                val acct=SeedData.ACC_CMB_DEBIT
                val tx=TransactionEntity(type=TransactionType.EXPENSE,title="合成支出",originalAmountCents=2000,
                    baseAmountCents=2000,accountId=acct,dateOnly=true,occurredAt=proof.time,mergedSources="BILL_IMPORT",evidence=listOf(proof))
                s.atomic { s.upsertTransaction(tx); engine.applyBalanceEffect(tx) }
                val balance=s.getAccountById(acct)!!.balanceCents
                edit.apply(mapOf(tx to tx.bookTime().shift(-65,0)))
                val shifted=s.getTransactionById(tx.id)!!
                assertEquals(tx.occurredAt,shifted.fundsAt)
                val period=LedgerQuery().month(java.time.YearMonth.from(tx.occurredAt.ledgerDate()))
                val state=MainUiState()
                assertTrue(dao.window(period,state,tx.occurredAt.ledgerDate(),1).ids.isEmpty())
                val cash=dao.window(period.copy(cashDates=true),state,tx.occurredAt.ledgerDate(),1)
                assertEquals(listOf(tx.id),cash.ids)
                assertEquals(2000L,cash.totals.expense)
                assertEquals(tx.postings(),s.entries(tx.id))
                assertEquals(shifted,s.byProof(proof.time,proof.time).single())
                val plan=Schedule("plan",proof.time,kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(),tx),"[]")
                dao.save(plan)
                assertEquals(listOf(shifted),plan.candidates(listOf(shifted)))
                dao.save(plan.copy(linked=tx.id,closed=true))
                assertTrue(dao.watch().first().isEmpty())
                assertEquals(balance,s.getAccountById(acct)!!.balanceCents)
                db.trends(1,0,emptyList())
                val sql=db.openHelper.readableDatabase
                assertEquals(2000L,sql.number("SELECT sum(cents) FROM month_total WHERE cash=0"))
                assertEquals(2000L,sql.number("SELECT sum(cents) FROM day_total WHERE cash=1"))
                assertEquals(2L,sql.number("SELECT count(DISTINCT day) FROM day_total"))
            }
            withDatabase { db ->
                val s=store(db)
                val dao=db.timeline()
                val edit=TimeEditor(s,dao,AccountingEngine(s))
                val records=dao.last()
                val old=kotlinx.serialization.json.Json.decodeFromString<TransactionEntity>(records.single().beforeJson)
                val changed=s.getTransactionById(old.id)!!
                edit.apply(mapOf(changed to old.bookTime()),records)
                assertEquals(old.occurredAt,s.getTransactionById(old.id)!!.occurredAt)
                assertTrue(dao.last().isEmpty())
                assertTrue(runCatching { edit.apply(mapOf(changed to old.bookTime()),records) }.isFailure)
                AccountingEngine(s).softDeleteTransaction(old.id)
                assertEquals("plan",dao.watch().first().single().id)
            }
        } finally { context.deleteDatabase(name) }
    }

    @Test fun hugeLedgerProtectionAndOldBackup() = runBlocking {
        val dir=java.io.File(context.noBackupFilesDir,name).apply { mkdirs() }
        try {
            withDatabase { db ->
                val live=store(db)
                val provider=LocalEncryptedBackupProvider(live,kotlinx.serialization.json.Json { encodeDefaults=true })
                val legacy=provider.exportSnapshot("large-test")
                val guard=com.howmuch.app.data.repository.RestoreGuard(context,provider,db)
                val before=java.io.File(dir,"pre-restore.hmenc")
                val note="x".repeat(65536)
                val rows=(1..520).map { i -> TransactionEntity(type=TransactionType.EXPENSE,title="sample-$i",
                    originalAmountCents=100,baseAmountCents=100,accountId=SeedData.ACC_CMB_DEBIT,occurredAt=event.occurredAt+i,
                    status=TransactionStatus.PENDING_REVIEW,userNote=note) }
                db.transactionDao().upsertAll(rows)
                assertTrue(runCatching { provider.exportSnapshot("large-test") }.isFailure)
                assertTrue(guard.restore(legacy.inputStream(),"large-test",before) { true }.success)
                assertTrue(live.getAllTransactions().isEmpty())
                assertTrue(guard.restore(before.inputStream(),"large-test",before) { true }.success)
                assertEquals(520,db.timeline().pending().first())
                val window=db.timeline().window(LedgerQuery(LedgerPeriod.ALL),MainUiState(),event.occurredAt.ledgerDate(),1)
                assertEquals(520,window.totals.pending)
                assertEquals(520,window.ids.distinct().size)
                assertEquals(note,live.getTransactionById(rows.last().id)!!.userNote)
                assertFalse(guard.restore(legacy.inputStream(),"large-test",before) {
                    db.transactionDao().upsert(rows.first().copy(title="concurrent"))
                    true
                }.success)
                assertEquals("concurrent",live.getTransactionById(rows.first().id)!!.title)
            }
        } finally { context.deleteDatabase(name);dir.deleteRecursively() }
    }

    @Test fun v5AndV6BackupRestoreAndCrossMonthSuspectRecall() = runBlocking {
        val dir = java.io.File(context.noBackupFilesDir, name).apply { mkdirs() }
        val v5DbName = "v5-$name"
        val v6RestoreName = "v6-restore-$name"
        val v6LiveName = "v6-live-$name"
        val key = "synthetic-v5-v6-key"
        val v5File = java.io.File(dir, "export-v5.hmenc")
        val v6File = java.io.File(dir, "export-v6.hmenc")
        val badUtf8File = java.io.File(dir, "bad-utf8.hmenc")
        val truncatedFile = java.io.File(dir, "truncated.hmenc")
        val baseTime = 1773540000000L

        try {
            // 1. Build a real v5 SQLite DB from 5.json and export HME2 v5
            val v5SchemaText = InstrumentationRegistry.getInstrumentation().context.assets
                .open("com.howmuch.app.data.local.HowMuchDatabase/5.json").bufferedReader().use { it.readText() }
            val v5Entities = org.json.JSONObject(v5SchemaText).getJSONObject("database").getJSONArray("entities")
            val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
                androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                    .name(v5DbName)
                    .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(5) {
                        override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                            for (i in 0 until v5Entities.length()) {
                                val entity = v5Entities.getJSONObject(i)
                                val table = entity.getString("tableName")
                                fun sql(text: String) = db.execSQL(text.replace("\${TABLE_NAME}", table))
                                sql(entity.getString("createSql"))
                                val indexes = entity.optJSONArray("indices") ?: continue
                                for (j in 0 until indexes.length()) sql(indexes.getJSONObject(j).getString("createSql"))
                            }
                        }
                        override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                    })
                    .build()
            )
            try {
                val sql = helper.writableDatabase
                sql.execSQL("""INSERT INTO accounts(id,name,type,institution,balanceCents,creditLimitCents,creditUsedCents,currency,isArchived,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('D','Test','DEBIT_CARD','Test',97500,0,0,'CNY',0,'D',1,1,1)""")
                sql.execSQL("""INSERT INTO categories(id,name,type,iconKey,colorHex,sortOrder,isSystem,isUncategorized,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('C','Other','EXPENSE','other','#607D8B',1,1,0,'C',1,1,1)""")
                sql.execSQL("""INSERT INTO transactions(id,ledgerId,type,status,title,originalAmountCents,originalCurrency,exchangeRate,baseAmountCents,accountId,categoryId,userNote,autoNote,confidence,occurredAt,reconciled,sourceCount,mergedSources,dateOnly,userConfirmed,evidence,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('EXP','default','EXPENSE','BOOKED','EXP',2000,'CNY',1,2000,'D','C','','',100,$baseTime,0,1,'MANUAL',0,0,'[]','EXP',1,1,1)""")
                sql.execSQL("""INSERT INTO transactions(id,ledgerId,type,status,title,originalAmountCents,originalCurrency,exchangeRate,baseAmountCents,accountId,userNote,autoNote,confidence,occurredAt,reconciled,sourceCount,mergedSources,dateOnly,userConfirmed,evidence,reviewReason,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('TR','default','TRANSFER','BOOKED','TR',500,'CNY',1,500,'D','keep-v5','',100,${baseTime + 1000},0,1,'MANUAL',0,0,'[]','$LEGACY_TRANSFER_REVIEW','TR',2,2,1)""")
                sql.execSQL("""INSERT INTO transactions(id,ledgerId,type,status,title,originalAmountCents,originalCurrency,exchangeRate,baseAmountCents,accountId,userNote,autoNote,confidence,occurredAt,reconciled,sourceCount,mergedSources,dateOnly,userConfirmed,evidence,reviewReason,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('UNK','default','EXPENSE','PENDING_REVIEW','UNK',300,'CNY',1,300,'D','','',100,${baseTime + 2000},0,1,'MANUAL',0,0,'[]','$NEEDS_ACCOUNT','UNK',3,3,1)""")
                sql.execSQL("INSERT INTO ledger_entries(transactionId,accountId,deltaCents,occurredAt,currency) VALUES ('EXP','D',-2000,$baseTime,'CNY')")
                sql.execSQL("INSERT INTO ledger_entries(transactionId,accountId,deltaCents,occurredAt,currency) VALUES ('TR','D',-500,${baseTime + 1000},'CNY')")
                PortableLedger.export(sql, v5File, key, version = 5)
            } finally {
                helper.close()
                context.deleteDatabase(v5DbName)
            }

            // 2. Restore v5 backup into a fresh v6 database
            val restoredFromV5 = Room.databaseBuilder(context, HowMuchDatabase::class.java, v6RestoreName)
                .addMigrations(ledgerMigration, historyMigration, reviewMigration, fundingMigration, timeMigration,seriesMigration(context))
                .addCallback(timelineCallback).build()
            try {
                val s = store(restoredFromV5)
                DatabaseSeeder(restoredFromV5).ensureSeeded()
                val provider = LocalEncryptedBackupProvider(s, kotlinx.serialization.json.Json { encodeDefaults = true })
                val guard = com.howmuch.app.data.repository.RestoreGuard(context, provider, restoredFromV5)
                val beforeFile = java.io.File(dir, "before-v5.hmenc")
                assertTrue(v5File.inputStream().use { guard.restore(it, key, beforeFile) { true }.success })
                assertEquals(97500L, s.getAccountById("D")!!.balanceCents)
                assertEquals(-2000L, s.entries("EXP").single().deltaCents)
                assertEquals(-500L, s.entries("TR").single().deltaCents)
                assertTrue(s.getTransactionById("TR")!!.isLegacyTransferReview)
                assertEquals("keep-v5", s.getTransactionById("TR")!!.userNote)
                assertTrue(s.getTransactionById("UNK")!!.unknownAccount)
                assertTrue(s.entries("UNK").isEmpty())
            } finally {
                restoredFromV5.close()
                context.deleteDatabase(v6RestoreName)
            }

            // 3. v6 cross-month recall, bad backups, and schedule reminder reset on restore
            val v6Db = Room.databaseBuilder(context, HowMuchDatabase::class.java, v6LiveName)
                .addMigrations(ledgerMigration, historyMigration, reviewMigration, fundingMigration, timeMigration,seriesMigration(context))
                .addCallback(timelineCallback).build()
            try {
                val s = store(v6Db)
                DatabaseSeeder(v6Db).ensureSeeded()
                val engine = AccountingEngine(s)
                val dao = v6Db.timeline()
                val editor = TimeEditor(s, dao, engine)
                val acct = SeedData.ACC_CMB_DEBIT
                val proofA = SourceEvidence("ALIPAY_NOTIFY", "ALIPAY", null, baseTime, 8800, "模拟商超", "4321", "支付宝")
                val proofB = SourceEvidence("BILL_IMPORT", "CMB", null, baseTime + 120_000L, 8800, "模拟商超", "4321", null, dateOnly = true, rowKey = "v6-cmb")
                val txA = TransactionEntity(
                    id = "retime-a", type = TransactionType.EXPENSE, status = TransactionStatus.BOOKED,
                    title = "模拟商超", merchant = "模拟商超", originalAmountCents = 8800, baseAmountCents = 8800,
                    accountId = acct, occurredAt = baseTime, evidence = listOf(proofA)
                )
                val txB = TransactionEntity(
                    id = "retime-b", type = TransactionType.EXPENSE, status = TransactionStatus.BOOKED,
                    title = "招行消费", merchant = "模拟商超", originalAmountCents = 8800, baseAmountCents = 8800,
                    accountId = acct, occurredAt = baseTime + 120_000L, dateOnly = true, evidence = listOf(proofB)
                )
                val pendingCoded = TransactionEntity(
                    id = "coded-needs", type = TransactionType.EXPENSE, status = TransactionStatus.PENDING_REVIEW,
                    reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.NEEDS_ACCOUNT),
                    title = "待定账户", originalAmountCents = 1500, baseAmountCents = 1500,
                    accountId = acct, occurredAt = baseTime + 300_000L
                )
                val planTemplate = TransactionEntity(
                    id = "plan-1", type = TransactionType.EXPENSE, status = TransactionStatus.PENDING_REVIEW,
                    title = "模拟月付", originalAmountCents = 9900, baseAmountCents = 9900,
                    accountId = acct, occurredAt = baseTime
                )
                val plan = Schedule(
                    id = "plan-1", due = baseTime,
                    draft = kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), planTemplate),
                    tags = "[]", closed = false, reminded = false
                )
                s.atomic {
                    s.upsertTransaction(txA); engine.applyBalanceEffect(txA)
                    s.upsertTransaction(txB); engine.applyBalanceEffect(txB)
                    s.upsertTransaction(pendingCoded)
                    dao.save(plan)
                }
                editor.apply(mapOf(txA to txA.bookTime().shift(-65, 0)))

                val recalled = collectSuspectCandidates(dao)
                val suspects = DuplicateDetector.detectSuspects(recalled)
                assertTrue(suspects.any { setOf(it.primary.id, it.duplicate.id) == setOf("retime-a", "retime-b") && !it.highConfidence })

                PortableLedger.export(v6Db.openHelper.readableDatabase, v6File, key, version = 6)

                // Mutate live DB to verify failed restores leave it untouched
                val marker = TransactionEntity(
                    id = "marker-live", type = TransactionType.EXPENSE, status = TransactionStatus.PENDING_REVIEW,
                    title = "live-marker", originalAmountCents = 100, baseAmountCents = 100,
                    accountId = acct, occurredAt = baseTime + 500_000L
                )
                s.upsertTransaction(marker)

                val provider = LocalEncryptedBackupProvider(s, kotlinx.serialization.json.Json { encodeDefaults = true })
                val guard = com.howmuch.app.data.repository.RestoreGuard(context, provider, v6Db)
                val beforeFile = java.io.File(dir, "before-v6.hmenc")

                // (a) wrong password
                assertFalse(v6File.inputStream().use { guard.restore(it, "wrong-password", beforeFile) { true }.success })
                assertNotNull(s.getTransactionById("marker-live"))

                // (b) truncated file
                val allBytes = v6File.readBytes()
                truncatedFile.writeBytes(allBytes.copyOf(allBytes.size / 2))
                assertFalse(truncatedFile.inputStream().use { guard.restore(it, key, beforeFile) { true }.success })
                assertNotNull(s.getTransactionById("marker-live"))

                // (c) valid StreamEnvelope wrapping invalid UTF-8 string field
                badUtf8File.outputStream().use { fos ->
                    StreamEnvelope.write(fos, key) { out ->
                        out.writeInt(6)
                        out.writeLong(System.currentTimeMillis())
                        out.writeLong(1L)
                        out.writeLong(0L)
                        val cols = PortableLedger.SCHEMA_V6.getValue("accounts")
                        out.writeUTF("accounts")
                        out.writeUTF(cols.joinToString(","))
                        out.writeLong(1L)
                        out.writeByte(android.database.Cursor.FIELD_TYPE_STRING)
                        out.writeInt(2)
                        out.write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
                    }
                }
                assertFalse(badUtf8File.inputStream().use { guard.restore(it, key, beforeFile) { true }.success })
                assertNotNull(s.getTransactionById("marker-live"))

                // Restore valid v6 backup and assert reminded = true
                assertTrue(v6File.inputStream().use { guard.restore(it, key, beforeFile) { true }.success })
                assertNull(s.getTransactionById("marker-live"))
                assertTrue(s.getTransactionById("coded-needs")!!.unknownAccount)
                assertTrue(dao.allPlans().single().reminded)
            } finally {
                v6Db.close()
                context.deleteDatabase(v6LiveName)
            }
        } finally {
            context.deleteDatabase(v5DbName)
            context.deleteDatabase(v6RestoreName)
            context.deleteDatabase(v6LiveName)
            dir.deleteRecursively()
        }
    }

    @Test fun eachSchemaOpens() = runBlocking {
        for (version in 1..6) {
            context.deleteDatabase(name)
            val input = InstrumentationRegistry.getInstrumentation().context.assets
                .open("com.howmuch.app.data.local.HowMuchDatabase/$version.json").bufferedReader().use { it.readText() }
            val schema = org.json.JSONObject(input).getJSONObject("database").getJSONArray("entities")
            context.openOrCreateDatabase(name,0,null).use { db ->
                for (i in 0 until schema.length()) {
                    val entity = schema.getJSONObject(i)
                    val table = entity.getString("tableName")
                    fun sql(text: String) = db.execSQL(text.replace("\${TABLE_NAME}",table))
                    sql(entity.getString("createSql"))
                    val indexes = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indexes.length()) sql(indexes.getJSONObject(j).getString("createSql"))
                }
                db.execSQL("""INSERT INTO accounts(id,name,type,institution,balanceCents,creditLimitCents,creditUsedCents,currency,isArchived,syncId,createdAt,updatedAt,syncVersion)
                    VALUES ('legacy','Historical','DEBIT_CARD','Test',7300,0,0,'CNY',0,'legacy',1,1,1)""")
                if(version==6) {
                    db.execSQL("CREATE TABLE book_stamp(id INTEGER PRIMARY KEY,rev INTEGER NOT NULL)")
                    db.execSQL("INSERT INTO book_stamp VALUES(1,731)")
                    val draft=TransactionEntity(id="legacy-plan",title="one",type=TransactionType.EXPENSE,
                        originalAmountCents=1234,baseAmountCents=1234,accountId="legacy",occurredAt=1800000000000L)
                    db.execSQL("INSERT INTO schedules(id,due,draft,tags,closed,rejected,reminded) VALUES(?,?,?,'[]',0,'',0)",
                        arrayOf(draft.id,draft.occurredAt,kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(),draft)))
                }
                db.version = version
            }
            withDatabase { database ->
                assertEquals(7300L, database.accountDao().getById("legacy")!!.balanceCents)
                if(version==6) {
                    assertEquals(731L,database.openHelper.readableDatabase.revision())
                    val plan=database.timeline().watch().first().single()
                    assertNull(plan.seriesId)
                    assertNull(plan.periodIndex)
                    assertFalse(plan.reminded)
                    assertEquals(1234L,plan.template().baseAmountCents)
                    assertTrue(database.timeline().watchSeries().first().isEmpty())
                }
            }
        }
    }

    @Test fun signedOverviewAndRefundCycles() = runBlocking {
        withDatabase { db ->
            fun ms(day:String)=java.time.LocalDate.parse(day).atStartOfDay(ledgerZone).toInstant().toEpochMilli()
            val expense=TransactionEntity(id="buy",title="Shop",merchant="Shop",type=TransactionType.EXPENSE,
                accountId="A",originalAmountCents=2000,baseAmountCents=2000,occurredAt=ms("2024-12-20"))
            val refund=expense.copy(id="partial",type=TransactionType.REFUND,relatedTransactionId="buy",
                originalAmountCents=500,baseAmountCents=500,occurredAt=ms("2024-12-29"))
            val rows=listOf(expense,refund,
                expense.copy(id="before",originalAmountCents=5000,baseAmountCents=5000,occurredAt=ms("2024-11-30")),
                expense.copy(id="new",originalAmountCents=800,baseAmountCents=800,occurredAt=ms("2025-01-02")),
                refund.copy(id="extra",originalAmountCents=2500,baseAmountCents=2500,occurredAt=ms("2025-01-21")))
            db.transactionDao().upsertAll(rows)
            db.trends(15,0,rows)
            val state=MainUiState(transactions=rows,cycleOffset=-1,revision=db.openHelper.readableDatabase.revision(),
                settings=com.howmuch.app.data.preferences.AppSettings(budgetCycleStartDay=15),refunds=refundAllocations(rows))
            val today=ms("2025-02-10")
            val net=db.overviewText(state,false,false,today)
            assertTrue(net,net.contains("支出差 −¥42.00") && net.contains("支出差 +¥8.00") && net.contains("结余 −¥8.00"))
            val cash=db.overviewText(state,true,false,today)
            assertTrue(cash,cash.contains("本期收入 ¥5.00 · 支出 ¥28.00"))
            assertEquals("金额已隐藏",db.overviewText(state,true,true,today))
            val dao=db.timeline()
            val all=LedgerQuery(LedgerPeriod.ALL)
            val before=dao.window(all,state,today.ledgerDate(),15)
            assertEquals(ledgerTotals(rows,state.refunds),before.totals)
            db.transactionDao().upsert(expense.copy(occurredAt=ms("2025-01-31")))
            val changed=dao.window(all,state,today.ledgerDate(),15)
            assertEquals("buy",changed.ids.first())
            assertEquals(5,changed.ids.distinct().size)
            val matched=dao.window(all.copy(text="Shop"),state,today.ledgerDate(),15)
            assertEquals(changed.ids,matched.ids)
        }
    }

    @Test fun cashAndPendingTies() = runBlocking {
        withDatabase { db ->
            val dao=db.timeline()
            val rows=(1..1001).map { i ->
                TransactionEntity(id="row$i",title="tie",type=TransactionType.EXPENSE,
                    status=TransactionStatus.PENDING_REVIEW,accountId="A",mergedSources="MANUAL",
                    occurredAt=if(i%2==0) 900L else 1000L,fundsAt=if(i%2==0) 1000L else null,
                    originalAmountCents=100,baseAmountCents=100)
            }
            db.withTransaction { rows.forEach { db.transactionDao().upsert(it) } }
            val actual=mutableListOf<String>()
            var after=0L
            while(true) {
                val page=dao.cashPage(1000,1000,after)
                if(page.isEmpty()) break
                actual+=page.map { it.tx.id }
                after=page.last().cursorRowId
                check(actual.size<=1001)
            }
            assertEquals(rows.map { it.id },actual)
            val pending=dao.pendingReviewList(100).toMutableList()
            while (pending.size < rows.size) {
                val more=dao.nextPending(pending.last().occurredAt,pending.last().id)
                check(more.isNotEmpty())
                pending+=more
            }
            assertEquals(rows.sortedWith(compareByDescending<TransactionEntity>{it.occurredAt}.thenByDescending{it.id}).map{it.id},pending.map{it.id})
        }
    }

    @Test fun threeSupplementsUndoAsOneCommand() = runBlocking {
        withDatabase { db ->
            val s=store(db)
            val accounting=AccountingEngine(s)
            val engine=DeduplicationFusionEngine(s,accounting)
            val account=SeedData.ACC_CMB_DEBIT
            val originals=(1..3).flatMap { i ->
                val tx=TransactionEntity(id="a$i",title="Coffee",type=TransactionType.EXPENSE,
                    accountId=account,occurredAt=1700000000000L+i,originalAmountCents=1500L+i,
                    baseAmountCents=1500L+i,mergedSources="CMB_APP")
                listOf(tx,tx.copy(id="b$i",mergedSources="ALIPAY_NOTIFY",status=TransactionStatus.PENDING_REVIEW,
                    reviewReason=ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT)))
            }
            s.atomic {
                originals.forEach { s.upsertTransaction(it); accounting.applyBalanceEffect(it) }
            }
            val balance=s.getAccountById(account)!!.balanceCents
            suspend fun batch(fail:Boolean) = s.atomic {
                for (i in 1..3) {
                    requireNotNull(engine.mergeTransactionsManually("a$i","b$i"))
                    if(fail && i==2) error("synthetic conflict")
                }
            }
            assertTrue(runCatching { batch(true) }.isFailure)
            originals.forEach { assertEquals(it,s.getTransactionById(it.id)) }
            batch(false)
            assertEquals(balance,s.getAccountById(account)!!.balanceCents)
            assertEquals(3,s.getAllTransactions().size)
            s.undo(requireNotNull(s.undoToken().first()))
            originals.forEach { assertEquals(it,s.getTransactionById(it.id)) }
            assertEquals(balance,s.getAccountById(account)!!.balanceCents)
        }
    }

    @Test fun seriesAdvanceRetryUndoAndRestore() = runBlocking {
        val dir=java.io.File(context.noBackupFilesDir,name).apply { mkdirs() }
        try {
            withDatabase { db ->
                val s=store(db)
                val dao=db.timeline()
                val tx=TransactionEntity(type=TransactionType.EXPENSE,title="月付",accountId=SeedData.ACC_CMB_DEBIT,
                    baseAmountCents=1500,originalAmountCents=1500,occurredAt=1700000000000L)
                val series=ScheduleSeries("test",tx.occurredAt,"MONTH",
                    kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(),tx),"[]")
                val first=series.instance(0)
                s.atomic { s.saveSeries(series); s.savePlan(first) }
                suspend fun book()=s.atomic {
                    val row=first.template()
                    s.upsertTransaction(row)
                    AccountingEngine(s).applyBalanceEffect(row)
                    s.finishPlan(first,first.copy(closed=true,linked=row.id))
                }
                val second=requireNotNull(book())
                assertTrue(runCatching { book() }.isFailure)
                assertEquals(-1500L,s.getAccountById(tx.accountId)!!.balanceCents)
                assertEquals(second,dao.watch().first().single())
                s.undo(requireNotNull(s.undoToken().first()))
                assertEquals(0L,s.getAccountById(tx.accountId)!!.balanceCents)
                assertTrue(s.getAllTransactions().isEmpty())
                assertEquals(first,dao.allPlans().single())
                val next=requireNotNull(book())
                val token=requireNotNull(s.undoToken().first())
                s.atomic { s.saveSeries(series.copy(paused=true,revision=2)) }
                assertTrue(dao.due(Long.MAX_VALUE).isEmpty())
                assertTrue(runCatching { s.undo(token) }.isFailure)
                assertTrue(runCatching { AccountingEngine(s).softDeleteTransaction(first.id) }.isFailure)
                val third=s.atomic { requireNotNull(s.finishPlan(next,next.copy(closed=true,closeReason="SKIPPED"))) }
                assertEquals(2,third.periodIndex)
                val file=java.io.File(dir,"series.hmenc")
                PortableLedger.export(db.openHelper.readableDatabase,file,"series-key")
                s.atomic { s.finishPlan(third,third.copy(closed=true,closeReason="STOPPED")) }
                assertTrue(dao.watch().first().isEmpty())
                val provider=LocalEncryptedBackupProvider(s,kotlinx.serialization.json.Json { encodeDefaults=true })
                val guard=com.howmuch.app.data.repository.RestoreGuard(context,provider,db)
                assertTrue(file.inputStream().use { guard.restore(it,"series-key",java.io.File(dir,"prev.hmenc")) { true }.success })
                assertEquals(third.copy(reminded=true),dao.watch().first().single())
                assertEquals("LINKED",dao.plan(first.id)!!.closeReason)
                assertEquals("SKIPPED",dao.plan(next.id)!!.closeReason)
                assertEquals(-1500L,s.entries(first.id).single().deltaCents)
                assertTrue(dao.series("test")!!.paused)
            }
        } finally { dir.deleteRecursively();context.deleteDatabase(name) }
    }

    @Test fun largeEncryptedFileRoundTrip() = runBlocking {
        val dir=java.io.File(context.noBackupFilesDir,name).apply { mkdirs() }
        try {
            withDatabase { db ->
                val s=store(db)
                DatabaseSeeder(db).ensureSeeded()
                val sample=TransactionEntity(type=TransactionType.EXPENSE,title="large",status=TransactionStatus.PENDING_REVIEW,
                    accountId=SeedData.ACC_CMB_DEBIT,originalAmountCents=100,baseAmountCents=100,occurredAt=1700000000000L)
                val generator=java.util.Random(731)
                fun note()=android.util.Base64.encodeToString(ByteArray(73728).also(generator::nextBytes),android.util.Base64.NO_WRAP)
                var last=""
                db.withTransaction {
                    repeat(480) { i ->
                        last=note()
                        db.transactionDao().upsert(sample.copy(id="big-"+i,userNote=last))
                    }
                }
                val file=java.io.File(dir,"large.hmenc")
                val live=db.openHelper.writableDatabase
                PortableLedger.export(live,file,"stream-test")
                assertTrue(file.length()>32L*1024*1024)
                live.execSQL("DELETE FROM transactions")
                val guard=com.howmuch.app.data.repository.RestoreGuard(context,
                    LocalEncryptedBackupProvider(s,kotlinx.serialization.json.Json { encodeDefaults=true }),db)
                assertTrue(file.inputStream().use { guard.restore(it,"stream-test",java.io.File(dir,"old.hmenc")) { true }.success })
                assertEquals(480,db.timeline().pendingCount())
                assertEquals(last,s.getTransactionById("big-479")!!.userNote)
                live.execSQL("DELETE FROM transactions")
                db.transactionDao().upsert(sample.copy(userNote="a".repeat(1048576)))
                PortableLedger.export(live,java.io.File(dir,"limit.hmenc"),"stream-test")
                db.transactionDao().upsert(sample.copy(userNote="a".repeat(1048577)))
                assertTrue(runCatching { PortableLedger.export(live,java.io.File(dir,"over.hmenc"),"stream-test") }.isFailure)
            }
        } finally { dir.deleteRecursively();context.deleteDatabase(name) }
    }

    @Test fun planActionsUseOneSettlementPath() = runBlocking {
        withDatabase { db ->
            val s=store(db)
            val dao=db.timeline()
            val accounting=AccountingEngine(s)
            val actions=PlanActions(s,dao,accounting,DeduplicationFusionEngine(s,accounting))
            val tx=TransactionEntity(type=TransactionType.EXPENSE,title="Coffee",accountId=SeedData.ACC_CMB_DEBIT,
                baseAmountCents=1500,originalAmountCents=1500,occurredAt=1700000000000L)
            val plan=Schedule(tx.id,tx.occurredAt,kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(),tx),"[]")
            s.atomic { s.savePlan(plan) }
            actions.changePlan(plan,null,"MONTH")
            val first=dao.watch().first().single()
            val series=requireNotNull(dao.series(requireNotNull(first.seriesId)))
            val original=tx.copy(id="paid",mergedSources="CMB_APP")
            val other=tx.copy(id="supplement",mergedSources="ALIPAY_NOTIFY",status=TransactionStatus.PENDING_REVIEW,
                reviewReason=ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT))
            s.atomic {
                s.upsertTransaction(original)
                accounting.applyBalanceEffect(original)
                s.upsertTransaction(other)
            }
            assertTrue(runCatching { actions.resolve(first,action="book") }.isFailure)
            actions.resolve(first,original,companion=other)
            assertEquals(1,dao.watch().first().single().periodIndex)
            assertEquals(first.id,dao.linked(original.id)!!.id)
            assertEquals(-1500L,s.getAccountById(tx.accountId)!!.balanceCents)
            s.undo(requireNotNull(s.undoToken().first()))
            assertEquals(first,dao.watch().first().single())
            assertEquals(other,s.getTransactionById(other.id))
            actions.resolve(first,original)
            val second=dao.watch().first().single()
            assertEquals(-1500L,s.getAccountById(tx.accountId)!!.balanceCents)
            actions.changePlan(second,series,"amount",cents=1600)
            val edited=requireNotNull(dao.series(series.id))
            val outcomes=List(2) { async(Dispatchers.IO) { runCatching { actions.resolve(second,action="book") }.isSuccess } }.awaitAll()
            assertEquals(1,outcomes.count { it })
            assertEquals(-3000L,s.getAccountById(tx.accountId)!!.balanceCents)
            val third=dao.watch().first().single()
            assertEquals(1600L,third.template().baseAmountCents)
            val row=third.template().copy(id="pending",status=TransactionStatus.PENDING_REVIEW)
            s.atomic { s.upsertTransaction(row) }
            actions.resolve(third,row)
            assertEquals(-4600L,s.getAccountById(tx.accountId)!!.balanceCents)
            val fourth=dao.watch().first().single()
            val preview=edited.dueDates(fourth)
            actions.changePlan(fourth,edited,"catch",preview=preview)
            assertEquals(preview.last(),dao.watch().first().single().due)
            assertEquals(-4600L,s.getAccountById(tx.accountId)!!.balanceCents)
            s.undo(requireNotNull(s.undoToken().first()))
            assertEquals(fourth,dao.watch().first().single())
        }
    }

    @Test fun linkedPlanGuardsAndSafeBackupReset() = runBlocking {
        val dir = java.io.File(context.noBackupFilesDir, name).apply { mkdirs() }
        val app = context
        val isolated = object : android.content.ContextWrapper(app) {
            override fun getNoBackupFilesDir() = dir
            override fun getSharedPreferences(key: String, mode: Int) = app.getSharedPreferences("$name-$key", mode)
            override fun getDatabasePath(key: String) = app.getDatabasePath(name)
        }
        try {
            withDatabase { db ->
                DatabaseSeeder(db).ensureSeeded()
                val s = store(db)
                val dao = db.timeline()
                val accounting = AccountingEngine(s)
                val fusion = DeduplicationFusionEngine(s, accounting)
                val actions = PlanActions(s, dao, accounting, fusion)
                val ts = 1700000000000L
                val ev1 = SourceEvidence(
                    source = "CMB_APP",
                    platform = "CMB",
                    order = "L1",
                    time = ts,
                    amount = 1500L,
                    merchant = "Coffee",
                    last4 = "4321",
                    channel = null
                )
                val ev2 = SourceEvidence(
                    source = "ALIPAY_NOTIFY",
                    platform = "ALIPAY",
                    order = "L2",
                    time = ts + 10_000L,
                    amount = 1500L,
                    merchant = "Coffee",
                    last4 = "4321",
                    channel = "支付宝"
                )
                val draft = TransactionEntity(
                    id = "plan-link-tx",
                    type = TransactionType.EXPENSE,
                    title = "Coffee",
                    merchant = "Coffee",
                    accountId = SeedData.ACC_CMB_DEBIT,
                    categoryId = "cat_exp_food",
                    baseAmountCents = 1500L,
                    originalAmountCents = 1500L,
                    occurredAt = ts,
                    evidence = listOf(ev1, ev2),
                    sourceCount = 2
                )
                val plan = Schedule(draft.id, draft.occurredAt, kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), draft), "[]")
                s.atomic { s.savePlan(plan) }
                actions.changePlan(plan, null, "MONTH")
                val first = dao.watch().first().single()
                actions.resolve(first, action = "book")
                val booked = requireNotNull(s.getTransactionById(draft.id))

                // Guard checks on linked transaction
                assertEquals(
                    StatusChangeKind.BLOCKED_LINKED_PLAN,
                    accounting.changeTransactionStatusChecked(booked.id, TransactionStatus.IGNORED).kind
                )
                assertTrue(runCatching { accounting.softDeleteTransaction(booked.id) }.isFailure)
                assertTrue(runCatching { fusion.splitMergedTransaction(booked.id) }.isFailure)

                val badEdit = executeSafeTransactionSave(
                    store = s,
                    accountingEngine = accounting,
                    txId = booked.id,
                    newType = booked.type,
                    newTitle = booked.title,
                    newCategoryId = booked.categoryId,
                    newAccountId = SeedData.ACC_CASH,
                    newTargetAccountId = null,
                    newUserNote = "",
                    newTagIds = emptyList(),
                    learnMerchant = false,
                    expectedVersion = booked.syncVersion
                )
                assertTrue(badEdit is TransactionSaveResult.ValidationError)

                val goodEdit = executeSafeTransactionSave(
                    store = s,
                    accountingEngine = accounting,
                    txId = booked.id,
                    newType = booked.type,
                    newTitle = "Morning Coffee",
                    newCategoryId = "cat_exp_shopping",
                    newAccountId = booked.accountId,
                    newTargetAccountId = null,
                    newUserNote = "kept link",
                    newTagIds = emptyList(),
                    learnMerchant = false,
                    expectedVersion = booked.syncVersion
                )
                assertTrue(goodEdit is TransactionSaveResult.Success)
                assertEquals(first.id, dao.linked(booked.id)?.id)

                // Healthy backup succeeds first
                val provider = LocalEncryptedBackupProvider(s, kotlinx.serialization.json.Json { encodeDefaults = true })
                val backups = com.howmuch.app.service.ManagedBackups(isolated, provider, db)
                try {
                    backups.enable("reset-check-key", null)
                    val healthyCopy = backups.info().copies.single { it.name.startsWith("snapshot-") }
                    val healthyBytes = healthyCopy.readBytes()
                    assertTrue(backups.info().health.healthy)

                    // Simulate legacy broken plan link in SQLite (linked tx downgraded to IGNORED with entries removed)
                    val live = db.openHelper.writableDatabase
                    live.execSQL("UPDATE transactions SET status='IGNORED' WHERE id=?", arrayOf(booked.id))
                    live.execSQL("DELETE FROM ledger_entries WHERE transactionId=?", arrayOf(booked.id))

                    val unhealthy = PortableLedger.diagnoseHealth(live)
                    assertFalse(unhealthy.healthy)
                    assertEquals(listOf(first.id), unhealthy.brokenPlanLinks.map { it.planId })
                    assertTrue(unhealthy.otherErrors.isEmpty())

                    // Regular/scheduled backup refuses export and preserves last healthy copy
                    val scheduledMsg = backups.runScheduled()
                    assertTrue(scheduledMsg.contains("已暂停自动备份"))
                    assertEquals(1, backups.info().copies.count { it.name.startsWith("snapshot-") })
                    assertArrayEquals(healthyBytes, healthyCopy.readBytes())

                    // Rescue export (validateSemantics = false) remains unobstructed
                    val rescue = java.io.File(dir, "rescue.hmenc")
                    PortableLedger.export(live, rescue, "rescue-key", validateSemantics = false)
                    assertTrue(rescue.length() > 0L)

                    // Minimal safe reset fixes only broken plan links and leaves transaction/balance untouched
                    val txBeforeReset = s.getTransactionById(booked.id)
                    val balBeforeReset = s.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents
                    val resetMsg = backups.resetBrokenPlanLinks(setOf(first.id))
                    assertTrue(resetMsg.contains("已安全重置"))
                    assertTrue(backups.info().health.healthy)
                    assertEquals(txBeforeReset, s.getTransactionById(booked.id))
                    assertEquals(balBeforeReset, s.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
                    assertNull(dao.linked(booked.id))
                    val afterResetMsg = backups.runScheduled()
                    assertTrue(afterResetMsg.contains("已回读校验"))
                } finally {
                    backups.disable()
                }

                // UndoFrame refuses to restore a broken plan-link state
                val uTx = draft.copy(
                    id = "undo-link-tx",
                    status = TransactionStatus.PENDING_REVIEW,
                    originalAmountCents = 800L,
                    baseAmountCents = 800L,
                    evidence = emptyList(),
                    sourceCount = 1
                )
                s.atomic { s.upsertTransaction(uTx) }
                s.atomic {
                    assertEquals(
                        StatusChangeKind.UPDATED,
                        accounting.changeTransactionStatusChecked(uTx.id, TransactionStatus.BOOKED).kind
                    )
                }
                val tok = requireNotNull(s.undoToken().first())
                val uBooked = requireNotNull(s.getTransactionById(uTx.id))
                dao.save(
                    Schedule(
                        id = "u-plan",
                        due = ts,
                        draft = kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), uBooked),
                        tags = "[]",
                        linked = uTx.id,
                        closed = true
                    )
                )
                assertTrue(runCatching { s.undo(tok) }.isFailure)
                assertEquals(TransactionStatus.BOOKED, s.getTransactionById(uTx.id)?.status)
            }
        } finally {
            context.deleteDatabase(name)
            context.deleteSharedPreferences("$name-backup_schedule_v1")
            dir.deleteRecursively()
        }
    }

    @Test fun overviewAndMerchantRevisionDecoupled() = runBlocking {
        withDatabase { db ->
            DatabaseSeeder(db).ensureSeeded()
            val s = store(db)
            val dao = db.timeline()
            val sql = db.openHelper.writableDatabase
            val ts = 1700000000000L
            val tx = TransactionEntity(
                id = "rev-tx",
                title = "Shop",
                merchant = "StarCafe",
                type = TransactionType.EXPENSE,
                accountId = SeedData.ACC_CMB_DEBIT,
                categoryId = SeedData.CAT_EXPENSE_UNCATEGORIZED,
                originalAmountCents = 2000L,
                baseAmountCents = 2000L,
                occurredAt = ts
            )
            s.atomic {
                s.upsertTransaction(tx)
                AccountingEngine(s).applyBalanceEffect(tx)
            }
            val statsBefore = sql.statsRevision()
            val bookBefore = sql.revision()

            // Non-stats tables must advance book_stamp WITHOUT advancing stats_stamp
            val series = ScheduleSeries(
                "rev-series",
                ts,
                "MONTH",
                kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), tx),
                "[]"
            )
            s.atomic {
                s.saveSeries(series)
                s.savePlan(series.instance(0))
                s.upsertTag(TagEntity(id = "rev-tag", name = "TagA"))
                s.upsertParseRule(
                    ParseRuleEntity(
                        id = "rev-rule",
                        name = "RuleA",
                        packageName = "cmb.pb",
                        source = DataSource.CMB_SMS,
                        direction = TransactionType.EXPENSE,
                        contentRegex = "abc",
                        priority = 10
                    )
                )
                s.upsertCalibrationLog(
                    BalanceCalibrationLogEntity(
                        id = "rev-cal",
                        accountId = SeedData.ACC_CMB_DEBIT,
                        expectedBalanceCents = 0L,
                        reportedBalanceCents = 0L,
                        deltaCents = 0L,
                        resolved = true,
                        source = DataSource.CMB_SMS,
                        note = "ok",
                        occurredAt = ts
                    )
                )
                s.upsertMerchantRule(
                    MerchantCategoryRuleEntity(
                        id = "rev-mr",
                        merchantKeyword = "StarCafe",
                        transactionType = TransactionType.EXPENSE,
                        categoryId = "cat_exp_food"
                    )
                )
            }
            assertTrue(sql.revision() > bookBefore)
            assertEquals(statsBefore, sql.statsRevision())

            val uiState = MainUiState(
                transactions = listOf(tx),
                cycleOffset = 0,
                revision = statsBefore,
                settings = com.howmuch.app.data.preferences.AppSettings(budgetCycleStartDay = 1),
                refunds = refundAllocations(listOf(tx))
            )
            val overviewOk = db.overviewText(uiState, false, false, ts)
            assertFalse(overviewOk, overviewOk == "记录已变化，请重新展开")

            // Merchant backfill detects the new rule even while statsRevision stayed unchanged
            val liveRows = dao.merchantRows(SeedData.CAT_EXPENSE_UNCATEGORIZED, SeedData.CAT_INCOME_UNCATEGORIZED)
            val liveRules = s.getMerchantRules()
            assertEquals(1, com.howmuch.app.ui.backfill(liveRows, liveRules).size)

            // Updating transactions DOES advance stats_stamp and invalidates stale overview
            s.atomic { s.upsertTransaction(tx.copy(baseAmountCents = 2500L, originalAmountCents = 2500L)) }
            assertTrue(sql.statsRevision() > statsBefore)
            val overviewStale = db.overviewText(uiState, false, false, ts)
            assertEquals("记录已变化，请重新展开", overviewStale)
        }
    }

    @Test fun batchSupplementGuardsAndAtomicRollback() = runBlocking {
        withDatabase { db ->
            DatabaseSeeder(db).ensureSeeded()
            val s = store(db)
            val dao = db.timeline()
            val accounting = AccountingEngine(s)
            val fusion = DeduplicationFusionEngine(s, accounting)
            val runner = BatchSupplementRunner(s, dao, fusion)
            val account = SeedData.ACC_CMB_DEBIT
            s.upsertAccount(s.getAccountById(account)!!.copy(cardLast4 = "4321"))
            val ts = 1700000000000L

            // Pair 1 satisfies BatchMatch.ORDER
            val ev1a = SourceEvidence(
                source = "ALIPAY_NOTIFY",
                platform = "ALIPAY",
                order = "ORDER-10001",
                time = ts + 1000L,
                amount = 1501L,
                merchant = "Cafe",
                last4 = "4321",
                channel = "支付宝"
            )
            val ev1b = SourceEvidence(
                source = "BILL_IMPORT",
                platform = "ALIPAY",
                order = "ORDER-10001",
                time = ts + 1500L,
                amount = 1501L,
                merchant = "Cafe",
                last4 = "4321",
                channel = "支付宝"
            )
            val a1 = TransactionEntity(
                id = "bs-a-1",
                title = "Cafe",
                merchant = "Cafe",
                type = TransactionType.EXPENSE,
                accountId = account,
                occurredAt = ev1a.time,
                originalAmountCents = ev1a.amount,
                baseAmountCents = ev1a.amount,
                mergedSources = "ALIPAY_NOTIFY",
                externalOrderNo = ev1a.order,
                channel = "支付宝",
                evidence = listOf(ev1a)
            )
            val b1 = a1.copy(
                id = "bs-b-1",
                mergedSources = "BILL_IMPORT",
                status = TransactionStatus.PENDING_REVIEW,
                reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT),
                evidence = listOf(ev1b)
            )

            // Pair 2 satisfies BatchMatch.CARD
            val ev2a = SourceEvidence(
                source = "CMB_APP",
                platform = "CMB",
                order = null,
                time = ts + 5000L,
                amount = 1502L,
                merchant = "Cafe",
                last4 = "4321",
                channel = "支付宝"
            )
            val ev2b = SourceEvidence(
                source = "ALIPAY_NOTIFY",
                platform = "ALIPAY",
                order = null,
                time = ts + 5500L,
                amount = 1502L,
                merchant = "Cafe",
                last4 = "4321",
                channel = "支付宝"
            )
            val a2 = TransactionEntity(
                id = "bs-a-2",
                title = "Cafe",
                merchant = "Cafe",
                type = TransactionType.EXPENSE,
                accountId = account,
                occurredAt = ev2a.time,
                originalAmountCents = ev2a.amount,
                baseAmountCents = ev2a.amount,
                mergedSources = "CMB_APP",
                externalOrderNo = null,
                channel = "支付宝",
                evidence = listOf(ev2a)
            )
            val b2 = a2.copy(
                id = "bs-b-2",
                mergedSources = "ALIPAY_NOTIFY",
                status = TransactionStatus.PENDING_REVIEW,
                reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT),
                evidence = listOf(ev2b)
            )

            s.atomic {
                listOf(a1, b1, a2, b2).forEach {
                    s.upsertTransaction(it)
                    accounting.applyBalanceEffect(it)
                }
            }
            val startBal = s.getAccountById(account)!!.balanceCents
            val suspects = DuplicateDetector.detectSuspects(collectSuspectCandidates(dao), emptySet())
            val options = runner.computeOptions(suspects)
            assertEquals(2, options.size)

            // Successful 2-group supplement runs atomically with zero balance change and single-token undo
            val report = runner.supplement(options, emptySet())
            assertEquals(2, report.mergedCount)
            assertEquals(startBal, s.getAccountById(account)!!.balanceCents)
            assertEquals(1, s.entries(a1.id).size)
            assertEquals(1, s.entries(a2.id).size)
            s.undo(requireNotNull(s.undoToken().first()))
            assertEquals(4, s.getAllTransactions().size)
            assertEquals(startBal, s.getAccountById(account)!!.balanceCents)

            // Stale/plan-linked group causes full-batch rejection with zero partial writes
            val p1 = Schedule("bs-plan", a2.occurredAt, kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), a2), "[]", linked = a2.id, closed = true)
            s.atomic { s.savePlan(p1) }
            val rejected = runner.supplement(options, emptySet())
            assertEquals(0, rejected.mergedCount)
            assertEquals(2, rejected.failedCount)
            assertEquals(4, s.getAllTransactions().size)
            assertEquals(startBal, s.getAccountById(account)!!.balanceCents)

            // Reset plan link and verify refund-protected tx is excluded from computeOptions & supplement
            s.atomic { s.savePlan(p1.copy(linked = null, closed = false)) }
            val refund = a1.copy(
                id = "bs-refund",
                type = TransactionType.REFUND,
                relatedTransactionId = a1.id,
                originalAmountCents = 500L,
                baseAmountCents = 500L
            )
            s.atomic { s.upsertTransaction(refund) }
            val balWithRefund = s.getAccountById(account)!!.balanceCents
            val rejectedRefund = runner.supplement(options, emptySet())
            assertEquals(0, rejectedRefund.mergedCount)
            assertEquals(balWithRefund, s.getAccountById(account)!!.balanceCents)
            val remainingOptions = runner.computeOptions(suspects)
            assertEquals(1, remainingOptions.size)

            // Same-day calibration at or after pair times blocks supplement cleanly
            s.atomic {
                s.upsertCalibrationLog(
                    BalanceCalibrationLogEntity(
                        id = "bs-cal",
                        accountId = account,
                        expectedBalanceCents = balWithRefund,
                        reportedBalanceCents = balWithRefund,
                        deltaCents = 0L,
                        resolved = true,
                        source = DataSource.CMB_SMS,
                        note = "cal",
                        occurredAt = ts + 10_000L
                    )
                )
            }
            assertTrue(runner.computeOptions(suspects).isEmpty())
            val rejectedCal = runner.supplement(remainingOptions, emptySet())
            assertEquals(0, rejectedCal.mergedCount)
            assertEquals(balWithRefund, s.getAccountById(account)!!.balanceCents)
        }
    }

    @Test fun planForeignCurrencyAndCalibrationGuards() = runBlocking {
        withDatabase { db ->
            DatabaseSeeder(db).ensureSeeded()
            val s = store(db)
            val dao = db.timeline()
            val accounting = AccountingEngine(s)
            val fusion = DeduplicationFusionEngine(s, accounting)
            val actions = PlanActions(s, dao, accounting, fusion)
            val ts = 1700000000000L

            val draft = TransactionEntity(
                id = "fx-plan-tx",
                type = TransactionType.EXPENSE,
                title = "Cloud",
                merchant = "Cloud",
                accountId = SeedData.ACC_CMB_DEBIT,
                originalCurrency = "USD",
                originalAmountCents = 1000L,
                baseAmountCents = 7200L,
                exchangeRate = 7.2,
                occurredAt = ts
            )
            val series = ScheduleSeries("fx-series", ts, "MONTH", kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), draft), "[]")
            val first = series.instance(0)
            s.atomic { s.saveSeries(series); s.savePlan(first) }

            val bookedFx = draft.copy(
                id = "fx-booked",
                baseAmountCents = 7350L,
                exchangeRate = 7.35,
                status = TransactionStatus.BOOKED,
                occurredAt = ts + 3600_000L
            )
            val otherLedger = bookedFx.copy(id = "fx-other-ledger", ledgerId = "other")
            s.atomic {
                s.upsertTransaction(bookedFx)
                accounting.applyBalanceEffect(bookedFx)
                s.upsertTransaction(otherLedger)
            }
            val startBal = s.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents

            // Candidate list includes same-ledger FX diff tx, excludes cross-ledger tx
            val suggested = actions.suggestions(first, entire = false)
            assertEquals(listOf("fx-booked"), suggested.map { it.id })
            assertTrue(runCatching { actions.resolve(first, action = "book") }.isFailure)
            assertTrue(runCatching { actions.resolve(first, otherLedger, allowFxDifference = true) }.isFailure)
            assertTrue(runCatching { actions.resolve(first, bookedFx, allowFxDifference = false) }.isFailure)

            // Explicit allowFxDifference links without altering booked baseAmountCents, rate, or balance
            actions.resolve(first, bookedFx, allowFxDifference = true)
            assertEquals(1, dao.watch().first().single().periodIndex)
            assertEquals(7350L, s.getTransactionById("fx-booked")!!.baseAmountCents)
            assertEquals(7.35, s.getTransactionById("fx-booked")!!.exchangeRate, 0.0001)
            assertEquals(startBal, s.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)

            // Rejected companion and stale expectedCandidateIds are blocked
            val second = dao.watch().first().single()
            val p2Draft = second.template()
            val mainTx = p2Draft.copy(
                id = "fx-main-2",
                baseAmountCents = 7200L,
                exchangeRate = 7.2,
                status = TransactionStatus.BOOKED,
                mergedSources = "CMB_APP"
            )
            val compTx = mainTx.copy(
                id = "fx-comp-2",
                status = TransactionStatus.PENDING_REVIEW,
                mergedSources = "ALIPAY_NOTIFY",
                reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT)
            )
            val extraTx = mainTx.copy(id = "fx-extra-2")
            s.atomic {
                s.upsertTransaction(mainTx)
                accounting.applyBalanceEffect(mainTx)
                s.upsertTransaction(compTx)
            }
            val rejectedPlan = second.copy(rejected = compTx.id)
            s.atomic { s.savePlan(rejectedPlan) }
            assertTrue(runCatching { actions.resolve(rejectedPlan, mainTx, companion = compTx) }.isFailure)

            s.atomic { s.savePlan(second); s.upsertTransaction(extraTx) }
            assertTrue(
                runCatching {
                    actions.resolve(second, mainTx, companion = compTx, expectedCandidateIds = listOf(mainTx.id))
                }.isFailure
            )

            // Same-day calibration blocks dateOnly pending confirmation via plan resolve and confirmIndependent
            val calTs = 1700500000000L
            val calDraft = draft.copy(id = "cal-plan-tx", originalCurrency = "CNY", originalAmountCents = 900L, baseAmountCents = 900L, exchangeRate = 1.0, occurredAt = calTs, dateOnly = true)
            val calPlan = Schedule("cal-plan", calTs, kotlinx.serialization.json.Json.encodeToString(TransactionEntity.serializer(), calDraft), "[]")
            val calPending = calDraft.copy(id = "cal-pending", status = TransactionStatus.PENDING_REVIEW, dateOnly = true)
            s.atomic {
                s.savePlan(calPlan)
                s.upsertTransaction(calPending)
                s.upsertCalibrationLog(
                    BalanceCalibrationLogEntity(
                        id = "cal-log",
                        accountId = SeedData.ACC_CMB_DEBIT,
                        expectedBalanceCents = 0L,
                        reportedBalanceCents = 0L,
                        deltaCents = 0L,
                        resolved = true,
                        source = DataSource.CMB_SMS,
                        note = "cal",
                        occurredAt = calTs
                    )
                )
            }
            assertTrue(runCatching { accounting.confirmIndependent(calPending.id, calPending.accountId) }.isFailure)
            assertTrue(runCatching { actions.resolve(calPlan, calPending) }.isFailure)
        }
    }
}
