package com.example.execution

/**
 * Kebijakan privasi Fase 5: MCP/Funnel mati otomatis saat idle, dan
 * eksekusi jeda saat aplikasi foreground berubah dari aplikasi awal.
 */
object IdlePolicy {
    /** Idle 30 menit tanpa request MCP -> server dimatikan. */
    const val IDLE_OFF_MS = 30L * 60L * 1000L

    fun shouldAutoOff(
        serverRunning: Boolean,
        funnelEnabled: Boolean,
        lastActivityMs: Long,
        nowMs: Long,
        idleOffMs: Long = IDLE_OFF_MS
    ): Boolean {
        if (!serverRunning || !funnelEnabled) return false
        if (lastActivityMs <= 0L) return false
        return nowMs - lastActivityMs >= idleOffMs
    }

    /** Jeda bila package foreground berubah dari package saat eksekusi mulai. */
    fun shouldPauseForAppChange(startPackage: String?, currentPackage: String?): Boolean {
        if (startPackage.isNullOrBlank() || currentPackage.isNullOrBlank()) return false
        return startPackage != currentPackage
    }
}
