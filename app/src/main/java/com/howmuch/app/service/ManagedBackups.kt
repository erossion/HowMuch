package com.howmuch.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.howmuch.app.data.local.HowMuchDatabase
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
    val rollbackBytes: Long, val availableBytes: Long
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
        fun scalar(sql: String) = db.openHelper.readableDatabase.query(sql).use {
            check(it.moveToFirst())
            it.getLong(0)
        }
        val cache = context.cacheDir
        BackupInfo(
            enabled, tree != null, prefs.getString("status", "").orEmpty(),
            prefs.getLong("local", 0), prefs.getLong("external", 0), archive.copies(),
            main.length(), listOf("-wal","-shm","-journal").sumOf { File(main.path + it).length() },
            scalar("PRAGMA page_size") * scalar("PRAGMA freelist_count"),
            cache.walkTopDown().filter { it.isFile }.sumOf { it.length() },
            staleImports(cache, System.currentTimeMillis()).sumOf { it.length() },
            File(context.noBackupFilesDir, "pre-restore.hmenc").length(), main.usableSpace
        )
    }

    suspend fun cleanImports(): String = withContext(Dispatchers.IO) {
        val old = staleImports(context.cacheDir, System.currentTimeMillis())
        val count = old.count { it.delete() }
        "已清理 $count 个过期导入临时文件或空目录"
    }

    suspend fun read(name: String): ByteArray = withContext(Dispatchers.IO) {
        lock.withLock { archive.load(name) }
    }

    private fun schedule() {
        val work = PeriodicWorkRequestBuilder<EncryptedBackupWorker>(1, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build())
            .setInitialDelay(1, TimeUnit.DAYS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, work)
    }

    suspend fun resume() = withContext(Dispatchers.IO) {
        lock.withLock { if (enabled) schedule() }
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
            val bytes = provider.exportSnapshot(secret)
            val copy = archive.save(bytes)
            localVerified = true
            prefs.edit().putLong("local", System.currentTimeMillis()).apply()
            val destination = tree
            if (destination != null) {
                val rotated = mirror(destination, copy.name, bytes)
                prefs.edit().putLong("external", System.currentTimeMillis()).apply()
                alert = !rotated
                if (rotated) "本机及所选目录已回读校验。网盘上传状态由文件服务确认。"
                else "两处新文件已校验。旧文件未能安全轮换，已保留，请检查目录。"
            } else "本机加密备份已回读校验"
        } catch (cancelled: CancellationException) {
            throw cancelled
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
    private fun mirror(directory: Uri, name: String, bytes: ByteArray): Boolean {
        val parent = DocumentsContract.buildDocumentUriUsingTree(directory, DocumentsContract.getTreeDocumentId(directory))
        val key = "copies-" + digestOf(directory.toString().toByteArray())
        val records = Json.decodeFromString<List<OwnedDocument>>(prefs.getString(key, null) ?: "[]")
        val destination = object : BackupDirectory {
            private fun checked(id: String): Uri = Uri.parse(id).also {
                require(it.authority == directory.authority &&
                    DocumentsContract.getTreeDocumentId(it) == DocumentsContract.getTreeDocumentId(directory))
            }

            override fun create(name: String): String =
                requireNotNull(DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)).toString()

            override fun write(id: String, bytes: ByteArray) {
                requireNotNull(resolver.openOutputStream(checked(id), "wt")).use { it.write(bytes) }
            }

            override fun read(id: String) = requireNotNull(resolver.openInputStream(checked(id)))

            override fun remove(id: String) = DocumentsContract.deleteDocument(resolver, checked(id))
        }
        return destination.addVerified(name, bytes, records) {
            check(prefs.edit().putString(key, Json.encodeToString(it)).commit())
        }
    }
}

@HiltWorker
class EncryptedBackupWorker @AssistedInject constructor(
    @Assisted context: Context, @Assisted params: WorkerParameters,
    private val backups: ManagedBackups
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        backups.runScheduled()
        return Result.success()
    }
}
