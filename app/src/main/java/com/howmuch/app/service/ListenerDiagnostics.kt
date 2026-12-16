package com.howmuch.app.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

data class ListenerDiagnosticState(
    val notificationListenerConnected: Boolean = false,
    val lastConnectedAtMs: Long = 0L,
    val accessibilityConnected: Boolean = false,
    val totalNotificationsSeen: Int = 0,
    val lastSeenPackage: String = "",
    val lastSeenTitle: String = "",
    val lastSeenAtMs: Long = 0L,
    val lastError: String? = null
)

@Singleton
class ListenerDiagnostics @Inject constructor() {
    private val _state = MutableStateFlow(ListenerDiagnosticState())
    val state: StateFlow<ListenerDiagnosticState> = _state.asStateFlow()

    fun setNotificationConnected(connected: Boolean) {
        val now = System.currentTimeMillis()
        _state.update {
            it.copy(
                notificationListenerConnected = connected,
                lastConnectedAtMs = if (connected) now else it.lastConnectedAtMs
            )
        }
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _state.update { it.copy(accessibilityConnected = connected) }
    }

    fun recordNotificationSeen(pkg: String, title: String) {
        val now = System.currentTimeMillis()
        _state.update {
            it.copy(
                notificationListenerConnected = true,
                totalNotificationsSeen = it.totalNotificationsSeen + 1,
                lastSeenPackage = pkg,
                lastSeenTitle = title.take(60),
                lastSeenAtMs = now
            )
        }
    }

    fun recordError(msg: String) {
        _state.update { it.copy(lastError = msg) }
    }
}
