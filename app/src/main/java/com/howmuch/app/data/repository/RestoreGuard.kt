package com.howmuch.app.data.repository

import android.content.Context
import androidx.room.Room
import com.howmuch.app.data.local.DatabaseSeeder
import com.howmuch.app.data.local.HowMuchDatabase
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.interfaces.SyncResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Reject changes made during the trial. Once the final write starts, Room serializes new receipts. */
@Singleton
class RestoreGuard @Inject constructor(
    @ApplicationContext private val context: Context,
    private val provider: LocalEncryptedBackupProvider
) {
    private val mutex = Mutex()

    suspend fun restore(data: ByteArray, password: String, previous: File): SyncResult =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                provider.restore(data, password, preflight = ::trial) { old ->
                    val temp = File(previous.parentFile, previous.name + ".tmp")
                    try {
                        temp.outputStream().use { it.write(old); it.fd.sync() }
                        check(temp.inputStream().use { it.matchesContent(old.size, digestOf(old)) })
                        check(temp.renameTo(previous))
                    } finally {
                        temp.delete()
                    }
                }
            }
        }

    private suspend fun trial(snapshot: HowMuchBackupSnapshot) {
        val sandbox = Room.inMemoryDatabaseBuilder(context, HowMuchDatabase::class.java).build()
        try {
            snapshot.replaceLedger(RoomAccountingStore(sandbox, DatabaseSeeder(sandbox)))
            check(sandbox.accountDao().getAllRaw().toSet() == snapshot.accounts.toSet())
            check(sandbox.transactionDao().getAllRaw().toSet() == snapshot.transactions.toSet())
            check(sandbox.transactionDao().allEntries().toSet() == snapshot.transactions.flatMap { it.postings() }.toSet())
            check(sandbox.tagDao().getAllCrossRefs().toSet() == snapshot.tagRefs.toSet())
            check(sandbox.categoryDao().getAllRaw().toSet() == snapshot.categories.toSet())
            check(sandbox.tagDao().getAllRaw().toSet() == snapshot.tags.toSet())
            check(sandbox.budgetDao().getAllRaw().toSet() == snapshot.budgets.toSet())
            check(sandbox.balanceCalibrationDao().getAllRaw().toSet() == snapshot.calibrationLogs.toSet())
            check(sandbox.parseRuleDao().getAllRaw().toSet() == snapshot.parseRules.toSet())
            check(sandbox.merchantCategoryRuleDao().getAllRaw().toSet() == snapshot.merchantRules.toSet())
        } finally {
            sandbox.close()
        }
    }
}
