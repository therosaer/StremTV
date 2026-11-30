package dev.stremtv.data

import android.content.Context
import java.util.Locale

/** Small on-device preferences for the player and picker (not synced). */
class PlayerPrefs(context: Context) {
    private val sp = context.getSharedPreferences("player", Context.MODE_PRIVATE)

    var subLang: String
        get() = sp.getString("sublang", "eng") ?: ""
        set(v) = sp.edit().putString("sublang", v).apply()
    var audioLang: String
        get() = sp.getString("audiolang", "") ?: ""
        set(v) = sp.edit().putString("audiolang", v).apply()
    var autoPick: Boolean
        get() = sp.getBoolean("autopick", false)
        set(v) = sp.edit().putBoolean("autopick", v).apply()
    var hud: Boolean
        get() = sp.getBoolean("hud", false)
        set(v) = sp.edit().putBoolean("hud", v).apply()
    var subSize: Int
        get() = sp.getInt("size", 1)
        set(v) = sp.edit().putInt("size", v).apply()
    var subColor: Int
        get() = sp.getInt("color", 0)
        set(v) = sp.edit().putInt("color", v).apply()
    var subBox: Boolean
        get() = sp.getBoolean("box", false)
        set(v) = sp.edit().putBoolean("box", v).apply()
    var subOutline: Boolean
        get() = sp.getBoolean("outline", true)
        set(v) = sp.edit().putBoolean("outline", v).apply()
    var subOpacity: Int
        get() = sp.getInt("opacity", 0)
        set(v) = sp.edit().putInt("opacity", v).apply()
    var lastAddon: String?
        get() = sp.getString("lastAddon", null)
        set(v) = sp.edit().putString("lastAddon", v).apply()
    var lastRes: String?
        get() = sp.getString("lastRes", null)
        set(v) = sp.edit().putString("lastRes", v).apply()

    fun isWatched(videoId: String) = sp.getStringSet("watched", emptySet())!!.contains(videoId)
    fun markWatched(videoId: String) {
        val s = HashSet(sp.getStringSet("watched", emptySet())!!); s.add(videoId)
        sp.edit().putStringSet("watched", s).apply()
    }

    companion object {
        val LANGS = listOf(
            "" to "None", "eng" to "English", "spa" to "Spanish", "fra" to "French", "deu" to "German", "ita" to "Italian",
            "por" to "Portuguese", "rus" to "Russian", "ara" to "Arabic", "tur" to "Turkish", "pol" to "Polish",
            "nld" to "Dutch", "swe" to "Swedish", "ron" to "Romanian", "ell" to "Greek", "heb" to "Hebrew",
            "hin" to "Hindi", "jpn" to "Japanese", "kor" to "Korean", "zho" to "Chinese",
        )
        fun langLabel(code: String) = LANGS.firstOrNull { it.first == code }?.second ?: code.ifBlank { "None" }

        /** Does a track's language tag (2- or 3-letter) match a 3-letter preference? */
        fun matches(tag: String?, pref3: String): Boolean {
            if (tag.isNullOrBlank() || pref3.isBlank()) return false
            val t = tag.lowercase().substringBefore('-')
            if (t == pref3) return true
            val iso2 = Locale.getAvailableLocales().firstOrNull { runCatching { it.isO3Language }.getOrNull() == pref3 }?.language
            return iso2 != null && t == iso2
        }
    }
}
