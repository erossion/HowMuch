package com.howmuch.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.hilt.work.HiltWorker
import androidx.room.withTransaction
import androidx.work.*
import com.howmuch.app.data.local.*
import java.util.UUID
import java.time.*
import com.howmuch.app.data.preferences.BackupSecret
import com.howmuch.app.domain.engine.*
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class BackupInfo(
    val enabled: Boolean, val external: Boolean, val message: String, val lastLocal: Long,
    val lastExternal: Long, val copies: List<File>, val databaseBytes: Long, val journalBytes: Long,
    val reusableBytes: Long, val cacheBytes: Long, val cleanableBytes: Long,
    val rollbackBytes: Long, val availableBytes: Long, val monthly:Boolean=false, val changed:Boolean=false,
    val health: LedgerHealthReport = LedgerHealthReport(emptyList(), emptyList())
)

private const val PERIODIC = "encrypted-ledger-backup"
private const val CHANNEL = "backup-health"
private const val ALERT_ID = 63001
private const val GRANT = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

@Singleton
class ManagedBackups @Inject constructor(
    @ApplicationContext private val context: Context,
    private val provider: LocalEncryptedBackupProvider,
    private val db: HowMuchDatabase
) {
    private val lock = Mutex()
    private val prefs = context.getSharedPreferences("backup_schedule_v1", Context.MODE_PRIVATE)
    private val archive = BackupArchive(File(context.noBackupFilesDir, "daily"))
    private val resolver get() = context.contentResolver
    private val enabled get() = prefs.contains("sealed")
    private val tree get() = prefs.getString("tree", null)?.let(Uri::parse)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)

    suspend fun info(): BackupInfo = withContext(Dispatchers.IO) {
        val main = context.getDatabasePath("howmuch.db")
        val readable = db.openHelper.readableDatabase
        fun scalar(sql: String) = readable.query(sql).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
        val cache = context.cacheDir
        BackupInfo(
            enabled, tree != null, prefs.getString("status", "").orEmpty(),
            prefs.getLong("local", 0), prefs.getLong("external", 0), copies(),
            main.length(), listOf("-wal","-shm","-journal").sumOf { File(main.path + it).length() },
            scalar("PRAGMA page_size") * scalar("PRAGMA freelist_count"),
            cache.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            staleImports(cache, System.currentTimeMillis()).sumOf { it.length() },
            File(context.noBackupFilesDir, "pre-restore.hmenc").length(), main.usableSpace,
            prefs.getBoolean("monthly",false), prefs.getLong("rev",-1L)!=readable.revision(),
            PortableLedger.diagnoseHealth(readable)
        )
    }

    suspend fun resetBrokenPlanLinks(expectedPlanIds: Set<String>): String = withContext(Dispatchers.IO) {
        lock.withLock {
            db.withTransaction {
                val live = db.openHelper.writableDatabase
                val report = PortableLedger.diagnoseHealth(live)
                require(
                    expectedPlanIds.isNotEmpty() &&
                        report.otherErrors.isEmpty() &&
                        report.brokenPlanLinks.map { it.planId }.toSet() == expectedPlanIds
                ) { "异常清单已变化或存在其他账目问题，未修改账本" }
                val dao = db.timeline()
                val allPlans = dao.allPlans()
                for (broken in report.brokenPlanLinks) {
                    val plan = requireNotNull(dao.plan(broken.planId))
                    if (plan.seriesId == null) {
                        dao.save(plan.copy(linked = null, closed = false, closeReason = null, reminded = true))
                    } else {
                        val series = requireNotNull(dao.series(plan.seriesId))
                        val siblings = allPlans.filter { it.seriesId == plan.seriesId && it.id != plan.id }
                        val hasOpenOrLater = siblings.any {
                            !it.closed || (it.periodIndex ?: -1) > (plan.periodIndex ?: -1)
                        }
                        if (series.stopped || hasOpenOrLater) {
                            dao.save(plan.copy(linked = null, closed = true, closeReason = "SKIPPED", reminded = true))
                        } else {
                            dao.save(plan.copy(linked = null, closed = false, closeReason = null, reminded = true))
                        }
                    }
                }
                PortableLedger.validate(live)
            }
            "已安全重置 ${expectedPlanIds.size} 条损坏的计划关联，未改动流水和余额，可重新备份"
        }
    }

    suspend fun cleanImports(): String = withContext(Dispatchers.IO) {
        val old = staleImports(context.cacheDir, System.currentTimeMillis())
        val count = old.count { it.delete() }
        "已清理 $count 个过期导入临时文件或空目录"
    }

    private val daily get() = File(context.noBackupFilesDir,"daily").apply { mkdirs() }
    private fun copies() = (archive.copies() + daily.listFiles().orEmpty().filter {
        it.isFile && (it.name.startsWith("year-") || it.name.startsWith("month-")) && it.name.endsWith(".hmenc")
    } + context.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("before-") && it.name.endsWith(".hmenc") }).sortedByDescending { it.lastModified() }

    fun monthly(on:Boolean) { prefs.edit().putBoolean("monthly",on).apply() }

    suspend fun discardProtection(name:String):String=withContext(Dispatchers.IO) {
        lock.withLock {
            val file=copies().single { it.name==name && name.startsWith("before-") }
            check(file.delete())
            "已删除选定的旧恢复保护副本"
        }
    }

    suspend fun read(name:String) = withContext(Dispatchers.IO) {
        lock.withLock { copies().single { it.name==name }.inputStream() }
    }

    suspend fun manual(key:String,uri:Uri):String = withContext(Dispatchers.IO) {
        lock.withLock {
            val file = File(context.noBackupFilesDir,"export-${UUID.randomUUID()}.partial")
            try {
                PortableLedger.export(db.openHelper.readableDatabase,file,key,validateSemantics = true)
                writeFile(file,uri)
                "HME2 加密文件已回读校验，网盘上传状态由文件服务确认"
            } catch (_: LedgerIntegrityException) {
                "检测到计划关联或账目异常，已阻止导出并保留旧档，请在备份与存储页处理后重试"
            } finally { file.delete() }
        }
    }

    private fun writeFile(file:File,uri:Uri) {
        val hash = file.inputStream().use { it.streamDigest() }
        check(requireNotNull(resolver.openInputStream(uri)).use { it.read()==-1 }) { "目标已存在" }
        requireNotNull(resolver.openOutputStream(uri,"wt")).use { out -> file.inputStream().use { it.copyTo(out) } }
        check(requireNotNull(resolver.openInputStream(uri)).use { it.streamDigest() }==hash)
    }

    suspend fun archiveNow(password:String):String = withContext(Dispatchers.IO) {
        lock.withLock {
            val file=File(context.noBackupFilesDir,"export-${UUID.randomUUID()}.partial")
            try {
                val stamp=PortableLedger.export(db.openHelper.readableDatabase,file,password,validateSemantics = true)
                val count=copies().size
                archives(file,stamp.rev,null,annualOnly=true)
                if(copies().size>count) "已生成本机年度快照" else "暂无待归档的往年变更"
            } catch (_: LedgerIntegrityException) {
                "检测到计划关联或账目异常，已阻止导出并保留旧档，请在备份与存储页处理后重试"
            } finally { file.delete() }
        }
    }

    internal fun archives(file:File,rev:Long,directory:Uri?,annualOnly:Boolean=false,now:LocalDate=LocalDate.now(ZoneId.of("Asia/Shanghai"))):Boolean {
        val sql = db.openHelper.readableDatabase
        var ok = true
        // A file provider can round modification times or return ties. The month
        // in the managed filename is the calendar period we promised to keep.
        fun monthlyCopies() = copies().filter { it.name.startsWith("month-") }.sortedByDescending { it.name }
        fun saveAs(label:String) {
            check(daily.usableSpace>file.length()+4194304L)
            val next = File(daily,"$label-${System.currentTimeMillis()}-${UUID.randomUUID()}.hmenc")
            val part = File(daily,next.name+".partial")
            try {
                file.copyTo(part)
                check(part.inputStream().use { it.streamDigest() }==file.inputStream().use { it.streamDigest() })
                if(annualOnly) check(prefs.edit().putBoolean("private-"+next.name,true).commit())
                check(part.renameTo(next))

            } finally { part.delete() }
        }
        val month = YearMonth.from(now).toString()
        if(!annualOnly && prefs.getBoolean("monthly",false) && prefs.getString("month","")!=month) {
            if (monthlyCopies().none { it.name.startsWith("month-$month-") }) saveAs("month-$month")
            monthlyCopies().drop(12).forEach { it.delete() }
            prefs.edit().putString("month",month).apply()
        }
        sql.query("SELECT year,rev FROM year_stamp WHERE year<'${now.year}'").use { c ->
            while(c.moveToNext()) {
                val year = c.getString(0) ?: continue
                val version = c.getLong(1)
                val key = "year-$year"
                if(version>rev || version<=prefs.getLong(key,-1) || (annualOnly && version<=prefs.getLong("local-$key",-1))) continue
                val number = daily.listFiles().orEmpty().count { it.name.startsWith("$key-R") && it.name.endsWith(".hmenc") }
                saveAs("$key-R$number")
                if(!annualOnly) prefs.edit().putLong(key,version).apply() else prefs.edit().putLong("local-$key",version).apply()
            }
        }
        if(directory!=null) {
            val folder=digestOf(directory.toString().toByteArray())
            val months=monthlyCopies().take(12).asReversed()
            val years=copies().filter { it.name.startsWith("year-") }
            for(item in months+years) {
                if(prefs.getBoolean("private-"+item.name,false)) continue
                val marker="mirrored-$folder-"+item.name
                if(!prefs.getBoolean(marker,false)) {
                    val monthly=item.name.startsWith("month-")
                    ok=mirror(directory,item,if(monthly) "month" else "year",if(monthly) 12 else Int.MAX_VALUE) && ok
                    check(prefs.edit().putBoolean(marker,true).commit())
                }
            }
        }
        return ok
    }

    private fun schedule() {
        val work = PeriodicWorkRequestBuilder<EncryptedBackupWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setInitialDelay(1, TimeUnit.DAYS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    suspend fun resume() = withContext(Dispatchers.IO) {
        lock.withLock {
            val cutoff=System.currentTimeMillis()-86400000L
            val dir=context.noBackupFilesDir
            for(folder in listOf(dir,daily)) folder.listFiles().orEmpty().filter {
                it.isFile && it.lastModified() in 1..cutoff && it.name.endsWith(".partial") &&
                    listOf("export-","migration-","year-","month-").any { prefix -> it.name.startsWith(prefix) }
            }.forEach { it.delete() }
            staleImports(context.cacheDir,System.currentTimeMillis()).forEach { it.delete() }
            if(enabled) schedule()
        }
    }

    suspend fun enable(password: String, directory: Uri?): String = withContext(Dispatchers.IO) {
        require(password.isNotBlank())
        lock.withLock {
            val protectedPassword = BackupSecret.seal(password)
            check(BackupSecret.open(protectedPassword) == password)
            val previous = tree
            if (directory != null) {
                require(DocumentsContract.isTreeUri(directory))
                resolver.takePersistableUriPermission(directory, GRANT)
            }
            val edit = prefs.edit().putString("sealed", protectedPassword).putString("tree", directory?.toString())
            if (previous != directory) edit.remove("external")
            check(edit.commit())
            if (previous != null && previous != directory) release(previous)
            schedule()
            save()
        }
    }

    private fun release(uri: Uri) {
        runCatching { resolver.releasePersistableUriPermission(uri, GRANT) }
    }

    suspend fun disable(): String = withContext(Dispatchers.IO) {
        lock.withLock {
            val old = tree
            check(prefs.edit().remove("sealed").remove("tree").remove("external").remove("status").commit())
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            notifications.cancel(ALERT_ID)
            old?.let { release(it) }
            BackupSecret.forget()
            "已关闭自动备份，已有文件继续保留"
        }
    }

    suspend fun runScheduled(): String = withContext(Dispatchers.IO) {
        lock.withLock { if (enabled) save() else "自动备份已关闭" }
    }

    private suspend fun save(): String {
        var alert = false
        var localVerified = false
        val result = try {
            val secret = BackupSecret.open(prefs.getString("sealed", null).orEmpty())
            check(secret.isNotBlank())
            var copy: File? = null
            var stamp: Stamp? = null
            var lastWriteConflict: IllegalStateException? = null
            repeat(3) { attempt ->
                if (stamp != null) return@repeat
                val candidate = File(daily, "snapshot-${System.currentTimeMillis()}-${UUID.randomUUID()}.hmenc")
                try {
                    stamp = PortableLedger.export(
                        db.openHelper.readableDatabase,
                        candidate,
                        secret,
                        validateSemantics = true
                    )
                    copy = candidate
                } catch (e: LedgerIntegrityException) {
                    candidate.delete()
                    throw e
                } catch (e: IllegalStateException) {
                    candidate.delete()
                    if (e.message == "备份期间新增流水，请重试" && attempt < 2) {
                        lastWriteConflict = e
                    } else {
                        throw e
                    }
                }
            }
            val finalCopy = requireNotNull(copy) { lastWriteConflict?.message ?: "备份期间新增流水，请重试" }
            val finalStamp = requireNotNull(stamp)
            archive.copies().filterNot { it == finalCopy }.drop(6).forEach { it.delete() }
            prefs.edit().putLong("rev", finalStamp.rev).apply()
            localVerified = true
            prefs.edit().putLong("local", System.currentTimeMillis()).apply()
            val destination = tree
            val kept = archives(finalCopy, finalStamp.rev, destination)
            if (destination != null) {
                val rotated = mirror(destination, finalCopy, "daily", 7) && kept
                prefs.edit().putLong("external", System.currentTimeMillis()).apply()
                alert = !rotated
                if (rotated) "本机及所选目录已回读校验。网盘上传状态由文件服务确认。"
                else "两处新文件已校验。旧文件未能安全轮换，已保留，请检查目录。"
            } else "本机加密备份已回读校验"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: LedgerIntegrityException) {
            alert = true
            "检测到计划关联或账目异常，已暂停自动备份并保留上一份健康旧档，请在本页核对处理"
        } catch (_: BackupTooLarge) {
            alert = true
            "账本备份超过 32 MiB。新副本未生成，已有副本继续保留。"
        } catch (_: Exception) {
            alert = true
            if (localVerified) "本机副本已校验。所选目录未能写入或回读，请检查授权和可用空间。"
            else "本机备份失败，请检查设备密钥、账本和可用空间。"
        }
        prefs.edit().putString("status", result).apply()
        if (alert) warn() else notifications.cancel(ALERT_ID)
        return result
    }

    private fun warn() {
        try {
            notifications.createNotificationChannel(
                NotificationChannel(CHANNEL, "备份提醒", NotificationManager.IMPORTANCE_DEFAULT))
            notifications.notify(ALERT_ID, Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle("自动备份需要检查")
                .setContentText("请在应用的备份设置中查看详情")
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setAutoCancel(true).build())
        } catch (_: SecurityException) {
            // The status remains visible in Settings without notification permission.
        }
    }

    // Only rotate documents created by this installation and still byte-identical to our original.
    @kotlinx.serialization.Serializable
    private data class Document(val id:String,val digest:String)
    private fun mirror(directory:Uri,file:File,bucket:String,keep:Int):Boolean {
        val parent = DocumentsContract.buildDocumentUriUsingTree(directory,DocumentsContract.getTreeDocumentId(directory))
        val key = "owned-$bucket-"+digestOf(directory.toString().toByteArray())
        val old = Json.decodeFromString<List<Document>>(prefs.getString(key,null)?:"[]")
        val uri = requireNotNull(DocumentsContract.createDocument(resolver,parent,"application/octet-stream",file.name))
        check(old.none { it.id==uri.toString() })
        writeFile(file,uri)
        val docs = old + Document(uri.toString(),file.inputStream().use { it.streamDigest() })
        fun save(records:List<Document>) = check(prefs.edit().putString(key,Json.encodeToString(records)).commit())
        save(docs)
        val stale = docs.dropLast(keep)
        val failed = stale.filterNot { doc -> runCatching {
            val path = Uri.parse(doc.id)
            path.authority==directory.authority && DocumentsContract.getTreeDocumentId(path)==DocumentsContract.getTreeDocumentId(directory) &&
                resolver.openInputStream(path)?.use { it.streamDigest() }==doc.digest && DocumentsContract.deleteDocument(resolver,path)
        }.getOrDefault(false) }
        save(failed+docs.takeLast(keep))
        return failed.isEmpty()
    }
}

@HiltWorker
class EncryptedBackupWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val backups: ManagedBackups
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app=applicationContext as com.howmuch.app.HowMuchApplication
        if(app.startup.value!=com.howmuch.app.HowMuchApplication.Startup.READY) return Result.retry()
        backups.runScheduled()
        return Result.success()
    }
}
