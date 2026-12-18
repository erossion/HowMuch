package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.domain.interfaces.AccountingStore

/** Transaction-scoped write buffer. Postings are still recorded individually by AccountingEngine. */
internal class ImportBalances(
    private val parent: AccountingStore,
    accounts: List<AccountEntity>,
    logs: List<BalanceCalibrationLogEntity>
) : AccountingStore by parent {
    private val accountMap = accounts.associateBy { it.id }.toMutableMap()
    private val logMap = logs.associateBy { it.id }.toMutableMap()
    private val changedAccounts = linkedSetOf<String>()
    private val changedLogs = linkedSetOf<String>()

    // Called only inside the importing store's outer atomic block.
    override suspend fun <T> atomic(block: suspend () -> T): T = block()
    override suspend fun getAccountById(id: String) = accountMap[id]
    override suspend fun upsertAccount(account: AccountEntity) {
        accountMap[account.id] = account
        changedAccounts.add(account.id)
    }
    override suspend fun getCalibrationLogs() = logMap.values.toList()
    override suspend fun upsertCalibrationLog(log: BalanceCalibrationLogEntity) {
        logMap[log.id] = log
        changedLogs.add(log.id)
    }
    suspend fun flush() {
        for (id in changedAccounts) parent.upsertAccount(accountMap.getValue(id))
        for (id in changedLogs) parent.upsertCalibrationLog(logMap.getValue(id))
    }
}
