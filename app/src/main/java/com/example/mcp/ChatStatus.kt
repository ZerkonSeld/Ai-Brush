package com.example.mcp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Indikator status chat pill yang jelas untuk pengguna:
 * terkirim menunggu agent -> dibaca agent (nama+jam) -> agent membalas.
 * MCP tidak bisa push ke model agent; agent harus long-poll
 * get_chat_messages. Bila lama tidak dibaca, tampil jujur, bukan diam.
 */
object ChatStatus {
    const val STALE_AFTER_MS = 2 * 60_000L

    enum class State { EMPTY, WAITING, STALE, READ, REPLIED }

    fun state(messages: List<McpChatMessage>, nowMs: Long = System.currentTimeMillis()): State {
        val lastUser = messages.lastOrNull { it.sender == ChatSender.USER } ?: return State.EMPTY
        val replied = messages.any { it.sender == ChatSender.AGENT && it.id > lastUser.id }
        if (replied) return State.REPLIED
        if (lastUser.readByAgents.isNotEmpty()) return State.READ
        return if (nowMs - lastUser.timestampMs >= STALE_AFTER_MS) State.STALE else State.WAITING
    }

    fun clock(ms: Long): String =
        if (ms <= 0L) "--:--" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    /** Satu baris status untuk header drawer chat pill. */
    fun statusLine(messages: List<McpChatMessage>, nowMs: Long = System.currentTimeMillis()): String {
        val lastUser = messages.lastOrNull { it.sender == ChatSender.USER }
            ?: return "Belum ada pesan. Ketik perintah untuk agent."
        return when (state(messages, nowMs)) {
            State.REPLIED -> {
                val reply = messages.last { it.sender == ChatSender.AGENT && it.id > lastUser.id }
                "💬 ${reply.author} membalas ${clock(reply.timestampMs)}"
            }
            State.READ ->
                "✓✓ Dibaca ${lastUser.readByAgents.joinToString(", ")} ${clock(lastUser.readAtMs)} · menunggu balasan…"
            State.WAITING ->
                "⏳ Terkirim ${clock(lastUser.timestampMs)} · menunggu agent membaca…"
            State.STALE -> {
                val mins = ((nowMs - lastUser.timestampMs) / 60_000L).coerceAtLeast(1)
                "⚠ Belum ada agent membaca sejak ${clock(lastUser.timestampMs)} ($mins mnt). " +
                    "Agent harus memanggil get_chat_messages (long-poll); MCP tidak bisa push."
            }
            State.EMPTY -> "Belum ada pesan."
        }
    }

    /** Akhiran status per pesan pengguna di daftar chat. */
    fun messageSuffix(msg: McpChatMessage, messages: List<McpChatMessage>, nowMs: Long = System.currentTimeMillis()): String {
        if (msg.sender != ChatSender.USER) return " · ${clock(msg.timestampMs)}"
        val replied = messages.any { it.sender == ChatSender.AGENT && it.id > msg.id }
        return when {
            replied -> " · ${clock(msg.timestampMs)} ✓✓ dibalas"
            msg.readByAgents.isNotEmpty() ->
                " · ${clock(msg.timestampMs)} ✓✓ dibaca ${msg.readByAgents.joinToString(", ")} ${clock(msg.readAtMs)}"
            nowMs - msg.timestampMs >= STALE_AFTER_MS ->
                " · ${clock(msg.timestampMs)} ⚠ belum dibaca agent"
            else -> " · ${clock(msg.timestampMs)} ⏳ menunggu agent"
        }
    }

    /** Teks pill mini: badge balasan > menunggu > dibaca. */
    fun miniPillText(messages: List<McpChatMessage>, unreadAgentCount: Int, nowMs: Long = System.currentTimeMillis()): String =
        when {
            unreadAgentCount > 0 -> "💬 $unreadAgentCount"
            else -> when (state(messages, nowMs)) {
                State.WAITING -> "💬⏳"
                State.STALE -> "💬⚠"
                State.READ -> "💬✓✓"
                else -> "💬"
            }
        }
}
