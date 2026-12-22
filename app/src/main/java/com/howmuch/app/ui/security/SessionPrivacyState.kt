package com.howmuch.app.ui.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Process-scoped session privacy flag shared across MainActivity and
 * QuickCategorizeActivity without persisting across cold restarts.
 */
@Singleton
class SessionPrivacyState @Inject constructor() {
    private val _hideAmounts = MutableStateFlow(false)
    val hideAmounts: StateFlow<Boolean> = _hideAmounts.asStateFlow()

    fun toggle() {
        _hideAmounts.value = !_hideAmounts.value
    }

    fun setHidden(hidden: Boolean) {
        _hideAmounts.value = hidden
    }
}
