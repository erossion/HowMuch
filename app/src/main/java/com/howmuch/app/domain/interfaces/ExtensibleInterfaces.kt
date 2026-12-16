package com.howmuch.app.domain.interfaces

import com.howmuch.app.domain.model.TransactionType

data class CategoryClassificationResult(
    val categoryId: String,
    val categoryName: String,
    val confidence: Int,
    val matchedBy: String
)

interface CategoryClassifier {
    suspend fun classify(
        merchant: String?,
        rawText: String,
        type: TransactionType,
        amountCents: Long
    ): CategoryClassificationResult
}

data class SyncResult(
    val success: Boolean,
    val message: String,
    val exportedCount: Int = 0,
    val importedCount: Int = 0
)

interface SyncProvider {
    val providerName: String
    val isConfigured: Boolean

    suspend fun exportSnapshot(password: String?): ByteArray
    suspend fun importSnapshot(data: ByteArray, password: String?): SyncResult
    suspend fun syncNow(): SyncResult
}

interface LockGracePeriodPolicy {
    fun shouldLock(
        lastBackgroundAtMs: Long,
        nowMs: Long,
        gracePeriodSeconds: Long,
        isBiometricShowing: Boolean,
        isExternalFlowExempt: Boolean
    ): Boolean
}

class ConfigurableGracePeriodPolicy : LockGracePeriodPolicy {
    override fun shouldLock(
        lastBackgroundAtMs: Long,
        nowMs: Long,
        gracePeriodSeconds: Long,
        isBiometricShowing: Boolean,
        isExternalFlowExempt: Boolean
    ): Boolean {
        if (isBiometricShowing || isExternalFlowExempt) return false
        if (lastBackgroundAtMs <= 0L) return true
        if (gracePeriodSeconds <= 0L) return true
        val elapsedMs = (nowMs - lastBackgroundAtMs).coerceAtLeast(0L)
        return elapsedMs >= gracePeriodSeconds * 1000L
    }
}
