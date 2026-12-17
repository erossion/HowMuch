package com.howmuch.app.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class PaymentAccessibilityService : AccessibilityService() {

    @Inject lateinit var coordinator: TransactionIngestionCoordinator
    @Inject lateinit var preferencesRepository: AppPreferencesRepository
    @Inject lateinit var diagnostics: ListenerDiagnostics

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        diagnostics.recordError("无障碍异常: ${throwable.message ?: throwable.javaClass.simpleName}")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    @Volatile
    private var lastProcessedTimeMs = 0L

    @Volatile
    private var lastScreenSignature = ""

    companion object {
        // Strict 3-app whitelist (NEVER touches ICBC/CMB bank UIs)
        private val ALLOWED_PACKAGES = setOf(
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.unionpay"
        )
        private val SCREEN_CUES = listOf(
            "支付成功", "付款成功", "已支付", "已付款", "收款成功", "已收钱", "扣款成功", "交易成功",
            "账单详情", "交易详情", "已存入零钱", "提现申请已提交"
        )
    }

    @Volatile private var optedIn = false
    private var preferenceJob: kotlinx.coroutines.Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        preferenceJob?.cancel()
        preferenceJob = scope.launch {
            preferencesRepository.settings.collect { optedIn = it.accessibilityEnabledByUser }
        }
        diagnostics.setAccessibilityConnected(true)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        diagnostics.setAccessibilityConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        diagnostics.setAccessibilityConnected(false)
        preferenceJob?.cancel()
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (!optedIn || event == null) return
            val pkg = event.packageName?.toString() ?: return
            if (pkg !in ALLOWED_PACKAGES) return

            val now = System.currentTimeMillis()
            if (now - lastProcessedTimeMs < 500L) return

            val root = rootInActiveWindow ?: return
            try {
                val collected = ArrayList<String>(40)
                collectBoundedText(root, collected, depth = 0, maxDepth = 12, maxNodes = 60)
                if (collected.isEmpty()) return

                val joined = collected.joinToString(" ")
                if (SCREEN_CUES.none { joined.contains(it) }) return

                // Require an amount cue to avoid unnecessary coroutine wakeups
                if (!joined.contains("¥") && !joined.contains("￥") && !joined.contains("元") &&
                    !Regex("\\d+\\.\\d{2}").containsMatchIn(joined)
                ) {
                    return
                }

                val signature = "$pkg|${joined.take(120)}"
                if (signature == lastScreenSignature && now - lastProcessedTimeMs < 8_000L) return

                lastProcessedTimeMs = now
                lastScreenSignature = signature

                val source = when (pkg) {
                    "com.tencent.mm" -> DataSource.WECHAT_A11Y
                    "com.eg.android.AlipayGphone" -> DataSource.ALIPAY_A11Y
                    else -> DataSource.UNIONPAY_A11Y
                }

                scope.launch {
                    try {
                        val settings = preferencesRepository.current()
                        if (!settings.accessibilityEnabledByUser) return@launch
                        coordinator.processIncomingEvent(
                            input = RawEventInput(
                                source = source,
                                packageName = pkg,
                                rawTitle = source.displayName,
                                rawContent = joined,
                                occurredAt = now
                            ),
                            isMonitoredPackage = true
                        )
                    } catch (t: Throwable) {
                        diagnostics.recordError("无障碍入账异常: ${t.message ?: t.javaClass.simpleName}")
                    }
                }
            } finally {
                @Suppress("DEPRECATION")
                runCatching { root.recycle() }
            }
        } catch (t: Throwable) {
            diagnostics.recordError("无障碍节点异常: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    private fun collectBoundedText(
        node: AccessibilityNodeInfo?,
        out: MutableList<String>,
        depth: Int,
        maxDepth: Int,
        maxNodes: Int
    ) {
        if (node == null || depth > maxDepth || out.size >= maxNodes) return
        val txt = node.text?.toString()?.trim()
        if (!txt.isNullOrBlank()) {
            out += txt
        }
        for (i in 0 until node.childCount) {
            if (out.size >= maxNodes) break
            collectBoundedText(node.getChild(i), out, depth + 1, maxDepth, maxNodes)
        }
    }

    override fun onInterrupt() = Unit
}
