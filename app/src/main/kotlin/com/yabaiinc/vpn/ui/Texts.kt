package com.yabaiinc.vpn.ui

import android.content.Context
import org.json.JSONObject

/**
 * Translations. English text is the key, so a missing one still reads well. The files are those of the
 * desktop app, with only the texts that this one uses; see tools/languages.py.
 */
object Texts {
    @Volatile private var texts = emptyMap<String, String>()
    @Volatile private var countries = emptyMap<String, String>()
    private var language = ""

    /** Use the phone's language, or the one chosen for this app in Android's settings. */
    fun follow(context: Context) {
        val wanted = context.resources.configuration.locales
        val found = (0 until wanted.size()).firstNotNullOfOrNull { number ->
            val locale = wanted[number]
            when (locale.language) {
                "zh" -> if (locale.script == "Hant" || locale.country in listOf("TW", "HK", "MO")) "zh_TW" else "zh_CN"
                "en", "de", "es", "fr", "ja", "ko", "pt" -> locale.language
                else -> null
            }
        } ?: "en"
        if (found == language) return
        val file = JSONObject(context.assets.open("languages/$found.json").bufferedReader().use { it.readText() })
        fun part(name: String) = file.getJSONObject(name).let { part -> part.keys().asSequence().associateWith(part::getString) }
        texts = part("texts")
        countries = part("countries")
        language = found
    }

    fun find(text: String) = texts[text] ?: text
    fun country(code: String, fallback: String = "") = countries[code] ?: fallback.ifEmpty { code }
}

fun tr(text: String, vararg values: Pair<String, Any>): String =
    values.fold(Texts.find(text)) { all, (name, value) -> all.replace("{$name}", value.toString()) }
