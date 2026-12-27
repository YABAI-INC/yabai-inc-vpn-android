package com.yabaiinc.vpn.ui

import android.content.Context
import android.os.LocaleList
import org.json.JSONObject

/**
 * Translations. English text is the key, so a missing one still reads well. The files are those of the
 * desktop app, with only the texts that this one uses; see tools/languages.py.
 */
object Texts {
    @Volatile private var texts = emptyMap<String, String>()
    @Volatile private var countries = emptyMap<String, String>()
    private var language = ""

    /** In their own names, as whoever looks for one may not read any other. */
    val LANGUAGES = linkedMapOf("en" to "English", "de" to "Deutsch", "es" to "Español", "fr" to "Français", "ja" to "日本語",
        "ko" to "한국어", "pt" to "Português", "zh_CN" to "简体中文", "zh_TW" to "繁體中文")

    fun locales(code: String): LocaleList = if (code.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(code.replace('_', '-'))

    /** Our language for the first of these that we know. */
    fun nearest(wanted: LocaleList): String = (0 until wanted.size()).firstNotNullOfOrNull { number ->
        val locale = wanted[number]
        when (locale.language) {
            "zh" -> if (locale.script == "Hant" || locale.country in listOf("TW", "HK", "MO")) "zh_TW" else "zh_CN"
            in LANGUAGES -> locale.language
            else -> null
        }
    } ?: "en"

    fun follow(context: Context, wanted: LocaleList) {
        val found = nearest(wanted)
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
