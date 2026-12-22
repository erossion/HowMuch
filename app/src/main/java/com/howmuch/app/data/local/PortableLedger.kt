package com.howmuch.app.data.local

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import com.howmuch.app.domain.engine.*
import java.io.*
import java.security.*
import java.util.UUID

internal fun SupportSQLiteDatabase.number(query: String) = query(query).use { c ->
    check(c.moveToFirst())
    c.getLong(0)
}
internal fun SupportSQLiteDatabase.revision() = number("SELECT rev FROM book_stamp WHERE id=1")
internal fun SupportSQLiteDatabase.statsRevision() = number("SELECT rev FROM stats_stamp WHERE id=1")

data class BrokenPlanLink(
    val planId: String,
    val seriesId: String?,
    val periodIndex: Int?,
    val planTitle: String,
    val linkedTxId: String,
    val txStatus: String?,
    val reason: String
)

data class LedgerHealthReport(
    val brokenPlanLinks: List<BrokenPlanLink>,
    val otherErrors: List<String>
) {
    val healthy: Boolean get() = brokenPlanLinks.isEmpty() && otherErrors.isEmpty()
}

class LedgerIntegrityException(
    val report: LedgerHealthReport,
    message: String
) : IllegalStateException(message)

internal data class Stamp(val time:Long,val rev:Long,val count:Long)
private const val END = 0x454e4421
private const val FIELD_LIMIT = 1024 * 1024

/** No schema, SQL identifiers or statement text are taken from the file. */
internal object PortableLedger {
    internal val SCHEMA_V5: Map<String, List<String>> = linkedMapOf(
        "accounts" to listOf(
            "balanceCents", "billingDay", "cardLast4", "createdAt", "creditLimitCents",
            "creditUsedCents", "currency", "deletedAt", "id", "institution", "isArchived",
            "name", "repaymentDay", "syncId", "syncVersion", "type", "updatedAt"
        ),
        "categories" to listOf(
            "colorHex", "createdAt", "deletedAt", "iconKey", "id", "isSystem",
            "isUncategorized", "name", "sortOrder", "syncId", "syncVersion", "type", "updatedAt"
        ),
        "tags" to listOf(
            "colorHex", "createdAt", "deletedAt", "id", "name", "syncId", "syncVersion", "updatedAt"
        ),
        "transactions" to listOf(
            "accountId", "autoNote", "baseAmountCents", "candidateId", "categoryId", "channel",
            "confidence", "coverage", "createdAt", "dateOnly", "deletedAt", "evidence",
            "exchangeRate", "externalOrderNo", "id", "ledgerId", "merchant", "mergedSources",
            "occurredAt", "originalAmountCents", "originalCurrency", "reconciled",
            "relatedTransactionId", "reviewReason", "separateDecisions", "sourceCount",
            "status", "syncId", "syncVersion", "targetAccountId", "title", "transferSubType",
            "type", "updatedAt", "userConfirmed", "userNote"
        ),
        "transaction_tags" to listOf("tagId", "transactionId"),
        "budgets" to listOf(
            "alertPercent1", "alertPercent2", "categoryId", "createdAt", "deletedAt",
            "enabled", "id", "limitCents", "name", "syncId", "syncVersion", "updatedAt"
        ),
        "parse_rules" to listOf(
            "amountGroup", "balanceGroup", "cardLast4Group", "contentRegex", "createdAt",
            "deletedAt", "direction", "enabled", "id", "institution", "isBuiltIn",
            "merchantGroup", "name", "packageName", "priority", "source", "syncId",
            "syncVersion", "titleRegex", "transferSubType", "updatedAt"
        ),
        "merchant_category_rules" to listOf(
            "categoryId", "createdAt", "deletedAt", "hitCount", "id", "merchantKeyword",
            "syncId", "syncVersion", "transactionType", "updatedAt"
        ),
        "balance_calibration_logs" to listOf(
            "accountId", "createdAt", "deletedAt", "deltaCents", "expectedBalanceCents", "id",
            "note", "occurredAt", "reportedBalanceCents", "resolved", "source", "syncId",
            "syncVersion", "transactionId", "unexplainedCents", "updatedAt"
        ),
        "ledger_entries" to listOf("accountId", "currency", "deltaCents", "occurredAt", "transactionId")
    )

    internal val SCHEMA_V6: Map<String, List<String>> = linkedMapOf<String, List<String>>().apply {
        for ((table, cols) in SCHEMA_V5) {
            put(
                table,
                if (table == "transactions") (cols + listOf("fundsAt", "sourceAt", "sourceDateOnly")).sorted()
                else cols
            )
        }
        put("schedules", listOf("closed", "draft", "due", "id", "linked", "rejected", "reminded", "tags"))
        put("time_changes", listOf("afterJson", "batch", "beforeJson", "id", "stamp"))
    }

    const val CURRENT_PORTABLE_VERSION=7
    internal val SCHEMA_V7 = linkedMapOf<String,List<String>>().apply {
        for ((table,columns) in SCHEMA_V6) {
            if(table=="schedules") {
                put("schedule_series",listOf("anchor","draft","frequency","id","paused","revision","stopped","tags"))
                put(table,(columns+listOf("seriesId","periodIndex","closeReason")).sorted())
            } else put(table,columns)
        }
    }

    internal fun schemaFor(version: Int): Map<String, List<String>> = when (version) {
        5 -> SCHEMA_V5
        6 -> SCHEMA_V6
        7 -> SCHEMA_V7
        else -> error("备份版本不支持")
    }

    private fun tables(version: Int) = schemaFor(version).keys.toList()

    private fun columns(table: String, version: Int): List<String> =
        schemaFor(version)[table] ?: error("备份表不支持: $table")

    fun export(
        db: SupportSQLiteDatabase,
        target: File,
        password: String,
        version: Int = CURRENT_PORTABLE_VERSION,
        validateSemantics: Boolean = false
    ): Stamp {
        val rev = if (version >= 6) db.revision() else 0L
        if (validateSemantics && version >= CURRENT_PORTABLE_VERSION) {
            val report = diagnoseHealth(db)
            if (!report.healthy) {
                throw LedgerIntegrityException(report, "检测到账本完整性异常，已暂停导出并保留健康旧档")
            }
        }
        val stamp = Stamp(System.currentTimeMillis(), rev, db.number("SELECT count(*) FROM transactions WHERE deletedAt IS NULL"))
        val tmp = File.createTempFile("export-", ".partial",target.parentFile)
        val hash = MessageDigest.getInstance("SHA-256")
        try {
            tmp.outputStream().use { file ->
                val sink = object:FilterOutputStream(file) {
                    override fun write(b:ByteArray,o:Int,n:Int) = file.write(b,o,n)
                    override fun close() = flush()
                }
                StreamEnvelope.write(DigestOutputStream(sink,hash),password) { out ->
                    out.writeInt(version)
                    out.writeLong(stamp.time)
                    out.writeLong(rev)
                    out.writeLong(stamp.count)
                    for(table in tables(version)) {
                        val cols = columns(table,version).joinToString(",")
                        out.writeUTF(table)
                        out.writeUTF(cols)
                        val count = db.number("SELECT count(*) FROM $table")
                        out.writeLong(count)
                        var rows = 0L
                        db.query("SELECT $cols FROM $table ORDER BY rowid").use { c ->
                            while(c.moveToNext()) {
                                rows++
                                for(i in 0 until c.columnCount) {
                                    val type = c.getType(i)
                                    out.writeByte(type)
                                    when(type) {
                                        Cursor.FIELD_TYPE_NULL -> Unit
                                        Cursor.FIELD_TYPE_INTEGER -> out.writeLong(c.getLong(i))
                                        Cursor.FIELD_TYPE_FLOAT -> out.writeDouble(c.getDouble(i))
                                        Cursor.FIELD_TYPE_STRING -> {
                                            val b = c.getString(i).toByteArray()
                                            require(b.size<=FIELD_LIMIT) { "单个文本字段超过 1 MiB" }
                                            out.writeInt(b.size)
                                            out.write(b)
                                        }
                                        else -> error("不支持的字段")
                                    }
                                }
                            }
                        }
                        check(rows==count)
                    }
                    out.writeInt(END)
                }
                file.fd.sync()
            }
            if(version>=6) check(rev==db.revision()) { "备份期间新增流水，请重试" }
            val verified = MessageDigest.getInstance("SHA-256")
            tmp.inputStream().use { source ->
                check(read(db,DigestInputStream(source,verified),password,Long.MAX_VALUE,false)==stamp)
            }
            check(hash.digest().contentEquals(verified.digest()))
            check(!target.exists() && tmp.renameTo(target))
            return stamp
        } finally { tmp.delete() }
    }

    fun read(db:SupportSQLiteDatabase,source:InputStream,password:String,limit:Long,insert:Boolean,sourceVersion:Int?=null):Stamp =
        StreamEnvelope.read(source,password,limit) { input ->
            val version = input.readInt()
            require(sourceVersion==null || version==sourceVersion) { "保护文件与升级来源不一致" }
            val stamp = Stamp(input.readLong(),input.readLong(),input.readLong())
            for (table in tables(version)) {
                val cols = columns(table,version)
                check(input.readUTF()==table && input.readUTF()==cols.joinToString(","))
                val n = input.readLong()
                require(n>=0 && n<=limit)
                val statement = if(insert) db.compileStatement("INSERT INTO $table (${cols.joinToString()}) VALUES (${cols.joinToString { "?" }})") else null
                statement.use { st ->
                    var rows = 0L
                    while(rows++<n) {
                        for(i in 1..cols.size) when(input.readUnsignedByte()) {
                            Cursor.FIELD_TYPE_NULL -> st?.bindNull(i)
                            Cursor.FIELD_TYPE_INTEGER -> input.readLong().also { st?.bindLong(i,it) }
                            Cursor.FIELD_TYPE_FLOAT -> input.readDouble().also { require(it.isFinite()); st?.bindDouble(i,it) }
                            Cursor.FIELD_TYPE_STRING -> {
                                val size = input.readInt()
                                require(size in 0..FIELD_LIMIT) { "文本字段长度无效或超过 1 MiB" }
                                val b = ByteArray(size)
                                input.readFully(b)
                                st?.bindString(i,b.decodeToString(throwOnInvalidSequence=true))
                            }
                            else -> error("记录格式无效")
                        }
                        st?.executeInsert()
                    }
                }
            }
            check(input.readInt()==END)
            stamp
        }

    private val scheduleAndEntryChecks = listOf(
        "schedules WHERE id='' OR (seriesId IS NULL)!=(periodIndex IS NULL) OR periodIndex<0 OR (seriesId IS NOT NULL AND seriesId NOT IN (SELECT id FROM schedule_series)) OR (linked IS NOT NULL AND (closed=0 OR linked NOT IN (SELECT id FROM transactions WHERE deletedAt IS NULL AND status='BOOKED')))",
        "schedule_series WHERE id='' OR frequency NOT IN ('WEEK','MONTH') OR revision<1 OR paused NOT IN (0,1) OR stopped NOT IN (0,1) OR (SELECT count(*) FROM schedules WHERE seriesId=schedule_series.id AND closed=0)<>(1-stopped)",
        """schedule_series s WHERE NOT EXISTS(SELECT 1 FROM schedules WHERE seriesId=s.id)
                OR (SELECT count(*) FROM schedules WHERE seriesId=s.id) <>
                   (SELECT max(periodIndex)+1 FROM schedules WHERE seriesId=s.id)
                OR (SELECT count(*) FROM schedules WHERE seriesId=s.id AND closeReason='STOPPED')<>stopped""",
        """schedules WHERE closed NOT IN (0,1) OR reminded NOT IN (0,1)
                OR (seriesId IS NULL AND closeReason IS NOT NULL)
                OR (seriesId IS NOT NULL AND (periodIndex>=100000 OR
                  (closed=0 AND closeReason IS NOT NULL) OR
                  (closed=1 AND (closeReason IS NULL OR closeReason NOT IN ('SKIPPED','LINKED','STOPPED'))) OR
                  (linked IS NOT NULL AND closeReason<>'LINKED') OR (linked IS NULL AND closeReason='LINKED') OR
                  ((closed=0 OR closeReason='STOPPED') AND EXISTS(SELECT 1 FROM schedules later
                    WHERE later.seriesId=schedules.seriesId AND later.periodIndex>schedules.periodIndex))))""",
        "transactions t WHERE (SELECT COUNT(*) FROM ledger_entries e WHERE e.transactionId=t.id) <> CASE WHEN deletedAt IS NOT NULL OR status<>'BOOKED' THEN 0 WHEN type='TRANSFER' AND targetAccountId IS NOT NULL THEN 2 ELSE 1 END",
        """ledger_entries e LEFT JOIN transactions t ON t.id=e.transactionId WHERE t.id IS NULL OR
               t.baseAmountCents<=0 OR e.occurredAt<>coalesce(t.fundsAt,t.occurredAt) OR
               NOT (e.accountId=t.accountId AND e.deltaCents=CASE WHEN t.type IN ('EXPENSE','TRANSFER') THEN -t.baseAmountCents ELSE t.baseAmountCents END
               OR t.type='TRANSFER' AND t.targetAccountId IS NOT NULL AND e.accountId=t.targetAccountId AND e.deltaCents=t.baseAmountCents)"""
    )

    private val referenceChecks = listOf(
        "transactions WHERE accountId NOT IN (SELECT id FROM accounts) OR targetAccountId NOT IN (SELECT id FROM accounts) OR baseAmountCents<0 OR originalAmountCents<0",
        "balance_calibration_logs WHERE accountId NOT IN (SELECT id FROM accounts)",
        "transaction_tags WHERE transactionId NOT IN (SELECT id FROM transactions) OR tagId NOT IN (SELECT id FROM tags)"
    )

    fun validateScheduleAndEntryIntegrity(db: SupportSQLiteDatabase) {
        for (sql in scheduleAndEntryChecks) {
            check(db.number("SELECT EXISTS(SELECT 1 FROM $sql)") == 0L)
        }
    }

    fun diagnoseHealth(db: SupportSQLiteDatabase): LedgerHealthReport {
        val broken = mutableListOf<BrokenPlanLink>()
        val other = mutableListOf<String>()
        val json = kotlinx.serialization.json.Json
        try {
            db.query(
                """SELECT p.id, p.seriesId, p.periodIndex, p.draft, p.linked, p.closed,
                          t.id, t.status, t.deletedAt, t.ledgerId, t.type, t.accountId,
                          t.targetAccountId, t.originalCurrency, t.originalAmountCents, t.baseAmountCents
                   FROM schedules AS p
                   LEFT JOIN transactions AS t ON t.id = p.linked
                   WHERE p.linked IS NOT NULL"""
            ).use { c ->
                while (c.moveToNext()) {
                    val planId = c.getString(0)
                    val seriesId = if (c.isNull(1)) null else c.getString(1)
                    val periodIndex = if (c.isNull(2)) null else c.getInt(2)
                    val draftJson = c.getString(3)
                    val linkedId = c.getString(4)
                    val closed = c.getInt(5) != 0
                    val txId = if (c.isNull(6)) null else c.getString(6)
                    val txStatus = if (c.isNull(7)) null else c.getString(7)
                    val txDeleted = !c.isNull(8)
                    val tpl = runCatching {
                        json.decodeFromString<com.howmuch.app.data.local.entity.TransactionEntity>(draftJson)
                    }.getOrNull()
                    if (tpl == null) {
                        broken += BrokenPlanLink(planId, seriesId, periodIndex, "损坏计划", linkedId, txStatus, "计划模板解析失败")
                        continue
                    }
                    val reason = when {
                        !closed -> "计划仍为未关闭但已挂接流水"
                        txId == null -> "关联的流水已不存在"
                        txDeleted -> "关联的流水已被删除"
                        txStatus != "BOOKED" -> "关联流水状态异常（当前：$txStatus）"
                        else -> {
                            val ledgerId = c.getString(9)
                            val txType = c.getString(10)
                            val accId = c.getString(11)
                            val targetId = if (c.isNull(12)) null else c.getString(12)
                            val currency = c.getString(13)
                            val originalAmount = c.getLong(14)
                            val baseAmount = c.getLong(15)
                            when {
                                tpl.ledgerId != ledgerId -> "关联流水账本与计划不符"
                                tpl.type.name != txType -> "关联流水类型与计划不符"
                                tpl.accountId != accId || tpl.targetAccountId != targetId -> "关联流水账户与计划不符"
                                !tpl.originalCurrency.equals(currency, ignoreCase = true) ||
                                    tpl.originalAmountCents != originalAmount -> "关联流水原币金额与计划不符"
                                tpl.originalCurrency.equals("CNY", ignoreCase = true) &&
                                    tpl.baseAmountCents != baseAmount -> "关联流水人民币金额与计划不符"
                                else -> null
                            }
                        }
                    }
                    if (reason != null) {
                        broken += BrokenPlanLink(planId, seriesId, periodIndex, tpl.title, linkedId, txStatus, reason)
                    }
                }
            }
        } catch (e: Exception) {
            other += "计划关联扫描失败：${e.message ?: "数据库读取异常"}"
        }
        val checkLabels = listOf(
            "基础账户或分类缺失" to { db.number("SELECT count(*) FROM accounts") > 0 && db.number("SELECT count(*) FROM categories") > 0 },
            "计划与流水引用异常" to {
                db.number(
                    """SELECT EXISTS(SELECT 1 FROM schedules WHERE id='' OR (seriesId IS NULL)!=(periodIndex IS NULL) OR periodIndex<0
                       OR (seriesId IS NOT NULL AND seriesId NOT IN (SELECT id FROM schedule_series)))"""
                ) == 0L
            },
            "循环计划系列状态异常" to {
                db.number("SELECT EXISTS(SELECT 1 FROM ${scheduleAndEntryChecks[1]})") == 0L &&
                    db.number("SELECT EXISTS(SELECT 1 FROM ${scheduleAndEntryChecks[2]})") == 0L &&
                    db.number("SELECT EXISTS(SELECT 1 FROM ${scheduleAndEntryChecks[3]})") == 0L
            },
            "流水外键或金额异常" to { db.number("SELECT EXISTS(SELECT 1 FROM ${referenceChecks[0]})") == 0L },
            "余额校准账户引用异常" to { db.number("SELECT EXISTS(SELECT 1 FROM ${referenceChecks[1]})") == 0L },
            "标签关联引用异常" to { db.number("SELECT EXISTS(SELECT 1 FROM ${referenceChecks[2]})") == 0L },
            "复式分录数量或金额不一致" to {
                db.number("SELECT EXISTS(SELECT 1 FROM ${scheduleAndEntryChecks[4]})") == 0L &&
                    db.number("SELECT EXISTS(SELECT 1 FROM ${scheduleAndEntryChecks[5]})") == 0L
            }
        )
        for ((label, checkFn) in checkLabels) {
            val ok = runCatching(checkFn).getOrDefault(false)
            if (!ok) other += label
        }
        return LedgerHealthReport(broken, other)
    }

    fun validate(db:SupportSQLiteDatabase) {
        check(db.number("SELECT count(*) FROM accounts")>0 && db.number("SELECT count(*) FROM categories")>0)
        for (sql in scheduleAndEntryChecks + referenceChecks) {
            check(db.number("SELECT EXISTS(SELECT 1 FROM $sql)") == 0L)
        }
    }

    fun copy(source:SupportSQLiteDatabase,db:SupportSQLiteDatabase) {
        for(table in listOf("undo_parts","repair_parts","notification_queue","raw_events","proof_index")+portableTables.reversed())
            db.execSQL("DELETE FROM $table")
        for(table in portableTables) {
            val cols = columns(table,CURRENT_PORTABLE_VERSION)
            db.compileStatement("INSERT INTO $table (${cols.joinToString()}) VALUES (${cols.joinToString { "?" }})").use { statement ->
                source.query("SELECT ${cols.joinToString()} FROM $table").use { c ->
                    while(c.moveToNext()) {
                        for(i in cols.indices) when(c.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> statement.bindNull(i+1)
                            Cursor.FIELD_TYPE_INTEGER -> statement.bindLong(i+1,c.getLong(i))
                            Cursor.FIELD_TYPE_FLOAT -> statement.bindDouble(i+1,c.getDouble(i))
                            else -> statement.bindString(i+1,c.getString(i))
                        }
                        statement.executeInsert()
                    }
                }
            }
        }
        rebuildProofs(db)
        validate(db)
    }
}
