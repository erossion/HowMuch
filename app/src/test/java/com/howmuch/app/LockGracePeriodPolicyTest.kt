package com.howmuch.app

import com.howmuch.app.domain.interfaces.ConfigurableGracePeriodPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LockGracePeriodPolicyTest {
    private val policy = ConfigurableGracePeriodPolicy()

    @Test
    fun honorsGracePeriodAndConflictGuards() {
        val t0 = 1_000_000L
        // Within 60s grace period -> do NOT lock
        assertFalse(
            policy.shouldLock(
                lastBackgroundAtMs = t0,
                nowMs = t0 + 30_000L,
                gracePeriodSeconds = 60L,
                isBiometricShowing = false,
                isExternalFlowExempt = false
            )
        )
        // After 60s grace period -> MUST lock
        assertTrue(
            policy.shouldLock(
                lastBackgroundAtMs = t0,
                nowMs = t0 + 61_000L,
                gracePeriodSeconds = 60L,
                isBiometricShowing = false,
                isExternalFlowExempt = false
            )
        )
        // BiometricPrompt showing -> NEVER trigger background lock loop
        assertFalse(
            policy.shouldLock(
                lastBackgroundAtMs = t0,
                nowMs = t0 + 120_000L,
                gracePeriodSeconds = 0L,
                isBiometricShowing = true,
                isExternalFlowExempt = false
            )
        )
        // External file picker / system settings flow -> exempt from re-lock
        assertFalse(
            policy.shouldLock(
                lastBackgroundAtMs = t0,
                nowMs = t0 + 120_000L,
                gracePeriodSeconds = 0L,
                isBiometricShowing = false,
                isExternalFlowExempt = true
            )
        )
    }
}
