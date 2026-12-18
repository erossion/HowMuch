package com.howmuch.app

import androidx.room.Room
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
        .addMigrations(ledgerMigration, historyMigration, reviewMigration, fundingMigration).build()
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
                val guard = com.howmuch.app.data.repository.RestoreGuard(isolated, provider)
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
                    assertTrue(first.readBytes().take(4).toByteArray().decodeToString() == "HME1")
                    assertFalse(isolated.getSharedPreferences("backup_schedule_v1", 0).all.toString().contains("synthetic-backup-7"))
                    val clean = jobs.read(first.name)
                    DeduplicationFusionEngine(live, AccountingEngine(live)).ingestParsedEvent(event, LocalRuleCategoryClassifier(live))
                    assertEquals(98000L, live.getAccountById(id)!!.balanceCents)
                    assertFalse(guard.restore(clean, "wrong", fallback).success)
                    assertFalse(fallback.exists())
                    assertEquals(98000L, live.getAccountById(id)!!.balanceCents)
                    assertTrue(guard.restore(clean, "synthetic-backup-7", fallback).success)
                    assertEquals(100000L, live.getAccountById(id)!!.balanceCents)
                    assertTrue(live.getAllTransactions().isEmpty())
                    assertTrue(guard.restore(fallback.readBytes(), "synthetic-backup-7", fallback).success)
                    assertEquals(98000L, live.getAccountById(id)!!.balanceCents)
                    assertEquals(-2000L, live.entries(live.getAllTransactions().single().id).single().deltaCents)
                    repeat(7) { jobs.runScheduled() }
                    assertEquals(7, jobs.info().copies.size)
                    assertFalse(first.exists())
                    assertTrue(jobs.info().databaseBytes > 0)
                } finally { jobs.disable() }
                assertFalse(jobs.info().enabled)
                assertTrue(jobs.info().copies.size == 7)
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
            withDatabase { db ->
                val s = store(db)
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
            }
        } finally { context.deleteDatabase(name) }
    }
}
