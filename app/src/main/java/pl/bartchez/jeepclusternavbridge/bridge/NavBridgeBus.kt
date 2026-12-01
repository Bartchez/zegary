package pl.bartchez.jeepclusternavbridge.bridge

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import pl.bartchez.jeepclusternavbridge.model.NavInstruction

object NavBridgeBus {
    private val _latestInstruction = MutableStateFlow<NavInstruction?>(null)
    val latestInstruction: StateFlow<NavInstruction?> = _latestInstruction.asStateFlow()

    private val _listenerConnected = MutableStateFlow(false)
    val listenerConnected: StateFlow<Boolean> = _listenerConnected.asStateFlow()

    fun publishInstruction(instruction: NavInstruction) {
        _latestInstruction.value = instruction
    }

    fun clearInstruction() {
        _latestInstruction.value = null
    }

    fun setListenerConnected(connected: Boolean) {
        _listenerConnected.value = connected
    }
}
