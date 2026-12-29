package com.yabaiinc.vpn.finding

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** A newer version of this app. */
data class Release(val version: String, /** Where people download it. */ val page: String)

/**
 * Newer versions, from this project's page on GitHub. The app only links to it: one that installs others,
 * even itself, looks like malware to Google Play Protect.
 */
object Releases {
    // By the project's number, which stays the same when it is renamed. Its former name could one day
    // belong to somebody else.
    private const val URL = "https://api.github.com/repositories/1514056898/releases?per_page=10"
    private val PAGE = Regex("https://github\\.com/[\\w.-]+/[\\w.-]+/releases/tag/[\\w.-]+")

    private fun numbers(version: String): List<Int>? =
        Regex("v?(\\d{1,6})\\.(\\d{1,6})\\.(\\d{1,6})").matchEntire(version.trim())?.groupValues?.drop(1)?.map(String::toInt)

    fun newer(one: String, other: String): Boolean {
        val pairs = (numbers(one) ?: return false).zip(numbers(other) ?: return false)
        return pairs.firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } == true
    }

    /** The newest version after [current]. Trial versions count, as there are no others yet. */
    fun read(text: String, current: String): Release? {
        val all = try { Json.parseToJsonElement(text) as? JsonArray } catch (_: SerializationException) { null }.orEmpty()
        fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
        return all.filterIsInstance<JsonObject>().filter { (it["draft"] as? JsonPrimitive)?.booleanOrNull == false }.mapNotNull { release ->
            val page = release.text("html_url")
            // The page is there before its file is.
            val ready = (release["assets"] as? JsonArray).orEmpty().any { (it as? JsonObject)?.text("name")?.endsWith(".apk") == true }
            if (ready && PAGE.matches(page)) Release(release.text("tag_name").removePrefix("v"), page) else null
        }.filter { newer(it.version, current) }.reduceOrNull { best, next -> if (newer(next.version, best.version)) next else best }
    }

    suspend fun newest(current: String): Release? = read(Web.text(URL, mapOf("Accept" to "application/vnd.github+json")), current)
}
