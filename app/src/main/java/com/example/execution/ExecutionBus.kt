package com.example.execution

import com.example.domain.CalibrationMap
import com.example.domain.ExecutionPlan
import com.example.domain.ExecutionStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bus status eksekusi jujur antara UI dan AiBrushAccessibilityService.
 */
object ExecutionBus {
    private val _serviceConnected = MutableStateFlow(false)
    val serviceConnected: StateFlow<Boolean> = _serviceConnected.asStateFlow()

    private val _status = MutableStateFlow(ExecutionStatus())
    val status: StateFlow<ExecutionStatus> = _status.asStateFlow()

    @Volatile
    private var activeService: AiBrushAccessibilityService? = null

    fun attachService(service: AiBrushAccessibilityService) {
        activeService = service
        _serviceConnected.value = true
    }

    fun detachService() {
        activeService = null
        _serviceConnected.value = false
    }

    fun updateStatus(status: ExecutionStatus) {
        _status.value = status
    }

    fun startPlan(plan: ExecutionPlan, calibration: CalibrationMap): Boolean {
        val svc = activeService ?: return false
        return svc.executePlan(plan, calibration)
    }

    fun togglePause() {
        activeService?.togglePause()
    }

    fun stop() {
        activeService?.stopExecution()
    }
}
