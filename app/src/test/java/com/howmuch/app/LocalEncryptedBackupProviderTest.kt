package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.LocalEncryptedBackupProvider
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalEncryptedBackupProviderTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun encryptedRoundTripAndWrongPasswordRejection() = runTest {
        val storeA = InMemoryAccountingStore()
        storeA.upsertTransaction(
            TransactionEntity(
                id = "tx_backup_1",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.BOOKED,
                title = "午餐",
                originalAmountCents = 2500L,
                baseAmountCents = 2500L,
                accountId = SeedData.ACC_WECHAT,
                categoryId = "cat_exp_food",
                userNote = "工作餐",
                occurredAt = 1_700_000_000_000L
            )
        )

        val providerA = LocalEncryptedBackupProvider(storeA, json)
        val encrypted = providerA.exportSnapshot("secret-123")

        val storeB = InMemoryAccountingStore(seedDefaults = false)
        val providerB = LocalEncryptedBackupProvider(storeB, json)

        val badResult = providerB.importSnapshot(encrypted, "wrong-password")
        assertFalse(badResult.success)

        val goodResult = providerB.importSnapshot(encrypted, "secret-123")
        assertTrue(goodResult.success)
        assertEquals(1, storeB.getAllTransactions().size)
        assertEquals("工作餐", storeB.getTransactionById("tx_backup_1")!!.userNote)
    }
}
