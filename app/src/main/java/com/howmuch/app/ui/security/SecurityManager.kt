package com.howmuch.app.ui.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.interfaces.LockGracePeriodPolicy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppLockManager @Inject constructor(
    private val gracePeriodPolicy: LockGracePeriodPolicy,
    private val preferencesRepository: AppPreferencesRepository
) {
    private val _isLocked = MutableStateFlow(false)
    val isLocked: StateFlow<Boolean> = _isLocked.asStateFlow()

    private val _showBackgroundShield = MutableStateFlow(false)
    val showBackgroundShield: StateFlow<Boolean> = _showBackgroundShield.asStateFlow()

    @Volatile
    private var lastBackgroundAtMs: Long = 0L

    @Volatile
    private var isBiometricShowing: Boolean = false

    @Volatile
    private var isExternalFlowExempt: Boolean = false

    @Volatile
    private var hasInitializedLock: Boolean = false

    suspend fun evaluateInitialLaunch() {
        if (hasInitializedLock) return
        hasInitializedLock = true
        val settings = preferencesRepository.current()
        if (settings.biometricLockEnabled) {
            _isLocked.value = true
        }
    }

    fun setBiometricShowing(showing: Boolean) {
        isBiometricShowing = showing
        if (showing) {
            _showBackgroundShield.value = false
        }
    }

    fun setExternalFlowExempt(exempt: Boolean) {
        isExternalFlowExempt = exempt
    }

    suspend fun onPauseOrBackground() {
        val settings = preferencesRepository.current()
        if (!isBiometricShowing && !settings.flagSecureEnabled) {
            _showBackgroundShield.value = true
        }
        if (!isBiometricShowing) {
            lastBackgroundAtMs = System.currentTimeMillis()
        }
    }

    suspend fun onResumeForeground() {
        _showBackgroundShield.value = false
        val settings = preferencesRepository.current()
        if (!settings.biometricLockEnabled) {
            _isLocked.value = false
            isExternalFlowExempt = false
            return
        }
        val shouldLock = gracePeriodPolicy.shouldLock(
            lastBackgroundAtMs = lastBackgroundAtMs,
            nowMs = System.currentTimeMillis(),
            gracePeriodSeconds = settings.lockGracePeriodSeconds,
            isBiometricShowing = isBiometricShowing,
            isExternalFlowExempt = isExternalFlowExempt
        )
        isExternalFlowExempt = false
        if (shouldLock) {
            _isLocked.value = true
        }
    }

    fun unlock() {
        _isLocked.value = false
    }

    fun lockNow() {
        _isLocked.value = true
    }
}

object BiometricHelper {
    fun canAuthenticate(activity: FragmentActivity): Boolean {
        val manager = BiometricManager.from(activity)
        val res = manager.canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )
        return res == BiometricManager.BIOMETRIC_SUCCESS
    }

    fun prompt(
        activity: FragmentActivity,
        title: String = "验证身份以解锁 HowMuch",
        subtitle: String = "支持指纹、面容或系统锁屏密码",
        lockManager: AppLockManager? = null,
        onSuccess: () -> Unit,
        onError: (String) -> Unit = {}
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        lockManager?.setBiometricShowing(true)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    lockManager?.setBiometricShowing(false)
                    lockManager?.unlock()
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    lockManager?.setBiometricShowing(false)
                    onError(errString.toString())
                }

                override fun onAuthenticationFailed() {
                    // Keep dialog open; biometric framework handles retry
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
        prompt.authenticate(info)
    }
}

@Composable
fun LockScreenGate(
    onRequestUnlock: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Lock,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp)
            )
            Text(
                text = "HowMuch 已锁定",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "保护您的个人账单与资产隐私",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Button(onClick = onRequestUnlock) {
                Icon(Icons.Default.Fingerprint, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text("验证生物识别解锁")
            }
        }
    }
}

@Composable
fun BackgroundPrivacyShield() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Default.VisibilityOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(52.dp)
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "HowMuch · 隐私保护中",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
