package com.example.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Antrean pesan chat pill yang PERSISTEN di disk.
 *
 * Sebelumnya pesan hanya hidup di memori proses: crash, update APK, atau
 * proses dibunuh Android membuat pesan pengguna (mis. "hi") hilang sebelum
 * agent MCP sempat membacanya, dan id pesan mulai lagi dari 1.
 *
 * Semantik broadcast: pesan TIDAK dihapus saat dibaca. Agent mana pun yang
 * terhubung lewat MCP/funnel dengan token sah bisa membaca antrean yang sama
 * (pakai since_id untuk mengejar ketertinggalan). `readByAgents` mencatat
 * agent mana saja yang sudah membaca, jadi satu agent membaca tidak membuat
 * agent lain kehilangan pesan.
 */
object ChatMessageStore {

    fun encode(messages: List<McpChatMessage>): String {
        val arr = JSONArray()
        for (m in messages) {
            arr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("sender", m.sender.name)
                    .put("author", m.author)
                    .put("text", m.text)
                    .put("timestampMs", m.timestampMs)
                    .put("readByAgent", m.readByAgent)
                    .put("readByAgents", JSONArray(m.readByAgents))
                    .put("readAtMs", m.readAtMs)
            )
        }
        return JSONObject().put("messages", arr).toString()
    }

    fun decode(raw: String): List<McpChatMessage> {
        if (raw.isBlank()) return emptyList()
        val arr = try {
            JSONObject(raw).optJSONArray("messages") ?: return emptyList()
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<McpChatMessage>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sender = try {
                ChatSender.valueOf(o.optString("sender", "USER"))
            } catch (_: Exception) {
                ChatSender.USER
            }
            val readers = ArrayList<String>()
            val rArr = o.optJSONArray("readByAgents")
            if (rArr != null) {
                for (j in 0 until rArr.length()) {
                    rArr.optString(j).takeIf { it.isNotBlank() }?.let { readers.add(it) }
                }
            }
            out.add(
                McpChatMessage(
                    id = o.optInt("id", 0),
                    sender = sender,
                    author = o.optString("author", "Kamu"),
                    text = o.optString("text", ""),
                    timestampMs = o.optLong("timestampMs", 0L),
                    readByAgent = o.optBoolean("readByAgent", false) || readers.isNotEmpty(),
                    readByAgents = readers,
                    readAtMs = o.optLong("readAtMs", 0L)
                )
            )
        }
        return out.filter { it.id > 0 && it.text.isNotBlank() }.sortedBy { it.id }
    }

    fun load(file: File): List<McpChatMessage> = try {
        if (file.exists()) decode(file.readText()) else emptyList()
    } catch (_: Exception) {
        emptyList()
    }

    fun save(file: File, messages: List<McpChatMessage>) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(encode(messages))
            if (!tmp.renameTo(file)) {
                file.writeText(encode(messages))
                tmp.delete()
            }
        } catch (_: Exception) {
            // Persistensi gagal tidak boleh menjatuhkan chat/MCP.
        }
    }
}
