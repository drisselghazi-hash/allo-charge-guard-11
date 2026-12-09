package com.example.simpleguard

import android.content.Context

data class WakeWord(val id: String, val label: String, val variants: List<String>)

object GuardSettings {

    val ALL_WORDS = listOf(
        WakeWord("allo", "allo  |  ألو",
            listOf("allo", "alo", "hallo", "ألو", "آلو", "الو")),
        WakeWord("driss", "Driss  |  ادريس",
            listOf("driss", "idriss", "dris", "idris", "ادريس", "إدريس", "دريس")),
        WakeWord("wafae", "Wafae  |  وفاء",
            listOf("wafae", "wafa", "wafaa", "وفاء", "وفا")),
        WakeWord("soukaina", "Soukaina  |  سكينة",
            listOf("soukaina", "soukayna", "sukaina", "sakina", "سكينة")),
        WakeWord("hayat", "Hayat  |  حياة",
            listOf("hayat", "hayate", "حياة"))
    )

    val stopWords: Set<String> =
        listOf("stop", "ستوب", "ستب", "اسطوب").map { normalize(it) }.toSet()

    private fun prefs(c: Context) = c.getSharedPreferences("guard", Context.MODE_PRIVATE)

    fun enabledIds(c: Context): Set<String> =
        (prefs(c).getStringSet("words", null) ?: setOf("allo")).toSet()

    fun setEnabled(c: Context, ids: Set<String>) {
        prefs(c).edit().putStringSet("words", ids.toSet()).apply()
    }

    fun stopEnabled(c: Context) = prefs(c).getBoolean("stop_enabled", true)
    fun setStopEnabled(c: Context, v: Boolean) {
        prefs(c).edit().putBoolean("stop_enabled", v).apply()
    }

    fun stopForTheft(c: Context) = prefs(c).getBoolean("stop_theft", false)
    fun setStopForTheft(c: Context, v: Boolean) {
        prefs(c).edit().putBoolean("stop_theft", v).apply()
    }

    /** كل صيغ الكلمات المختارة بعد التطبيع */
    fun activeWords(c: Context): Set<String> {
        val ids = enabledIds(c)
        return ALL_WORDS.filter { it.id in ids }
            .flatMap { it.variants }
            .map { normalize(it) }
            .toSet()
    }

    fun tokens(text: String): List<String> =
        normalize(text).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** توحيد الحروف العربية (أ إ آ ← ا، ة ← ه، ى ← ي) وحذف التشكيل */
    fun normalize(s: String): String {
        val sb = StringBuilder()
        for (ch in s.lowercase()) {
            when {
                ch in '\u064B'..'\u0652' || ch == '\u0640' -> {}
                ch == 'أ' || ch == 'إ' || ch == 'آ' || ch == 'ٱ' -> sb.append('ا')
                ch == 'ى' -> sb.append('ي')
                ch == 'ة' -> sb.append('ه')
                ch == 'ï' || ch == 'î' -> sb.append('i')
                ch == 'é' || ch == 'è' || ch == 'ê' -> sb.append('e')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }
}
