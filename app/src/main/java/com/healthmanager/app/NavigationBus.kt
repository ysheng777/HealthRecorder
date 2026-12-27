package com.healthmanager.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridges notification taps (from MainActivity intents) to Compose navigation.
 * Routes are consumed once by the navigation host.
 */
class NavigationBus {
    private val _route = MutableStateFlow<String?>(null)
    val route: StateFlow<String?> = _route.asStateFlow()

    fun open(route: String?) {
        if (!route.isNullOrBlank()) _route.value = route
    }

    fun consume() {
        _route.value = null
    }
}
