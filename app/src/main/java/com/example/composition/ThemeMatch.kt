package com.example.composition

/**
 * Pencocokan tema Speed Draw ke koleksi template yang SUDAH diproses
 * sebelum main. AI tidak mengarang koordinat saat ronde jalan: tema di
 * layar dicocokkan ke koleksi, aplikasi langsung menggambar stroke
 * template itu. Tema tak ada di koleksi -> template paling mirip dipilih
 * (dilaporkan kemiripannya), bukan koordinat karangan.
 */
object ThemeMatch {

    /** Baca timer "02:50" / "2:50" dari teks layar; detik tersisa atau null. */
    fun parseTimerSeconds(texts: List<String>): Int? {
        val regex = Regex("""\b(\d{1,2}):([0-5]\d)\b""")
        for (text in texts) {
            val m = regex.find(text) ?: continue
            val minutes = m.groupValues[1].toIntOrNull() ?: continue
            val seconds = m.groupValues[2].toIntOrNull() ?: continue
            val total = minutes * 60 + seconds
            if (total in 1..3600) return total
        }
        return null
    }

    fun normalize(text: String): String =
        text.lowercase().replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Kemiripan 0..1: token overlap + Levenshtein ternormalisasi. */
    fun similarity(a: String, b: String): Float {
        val na = normalize(a); val nb = normalize(b)
        if (na.isEmpty() || nb.isEmpty()) return 0f
        if (na == nb) return 1f
        if (na.contains(nb) || nb.contains(na)) return 0.9f
        val ta = na.split(" ").toSet(); val tb = nb.split(" ").toSet()
        val overlap = ta.intersect(tb).size.toFloat() / maxOf(ta.size, tb.size).coerceAtLeast(1)
        val lev = 1f - levenshtein(na, nb).toFloat() / maxOf(na.length, nb.length).coerceAtLeast(1)
        return maxOf(overlap, lev * 0.85f).coerceIn(0f, 1f)
    }

    data class Match(val theme: String, val similarity: Float, val exact: Boolean)

    /** Template koleksi paling mirip dengan tema; null bila koleksi kosong. */
    fun bestMatch(theme: String, collection: List<String>): Match? {
        if (collection.isEmpty()) return null
        val scored = collection.map { it to similarity(theme, it) }
        val (best, score) = scored.maxByOrNull { it.second } ?: return null
        return Match(best, score, exact = score >= 0.99f)
    }

    /**
     * Cari tema di teks layar: nama koleksi yang muncul sebagai teks
     * (mis. judul tema Speed Draw). Mengembalikan nama koleksi itu.
     */
    fun findThemeInTexts(texts: List<String>, collection: List<String>): String? {
        val normalizedTexts = texts.map { normalize(it) }.filter { it.isNotEmpty() }
        for (name in collection) {
            val n = normalize(name)
            if (n.isNotEmpty() && normalizedTexts.any { it == n || it.contains(n) }) return name
        }
        return null
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val tmp = dp[j]
                dp[j] = minOf(
                    dp[j] + 1,
                    dp[j - 1] + 1,
                    prev + if (a[i - 1] == b[j - 1]) 0 else 1
                )
                prev = tmp
            }
        }
        return dp[b.length]
    }
}
