package com.yabaiinc.vpn.finding

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.security.MessageDigest

/** A newer version of this app. */
data class Release(val version: String, val url: String, val sha256: String, val size: Int)

/**
 * Newer versions, from this project's page on GitHub. A file is only used if its SHA-256 is the one that
 * GitHub lists. Android then also refuses whatever is not signed with the key of the installed app.
 */
object Releases {
    // By the project's number, which stays the same when it is renamed. Its former name could one day
    // belong to somebody else.
    private const val URL = "https://api.github.com/repositories/1514056898/releases?per_page=10"
    private val FILE = Regex("https://github\\.com/[\\w.-]+/[\\w.-]+/releases/download/[^?#]+\\.apk")
    private val SHA256 = Regex("sha256:([0-9a-f]{64})")
    private const val MOST = 50_000_000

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
            val version = release.text("tag_name").removePrefix("v")
            (release["assets"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstNotNullOfOrNull { file ->
                val url = file.text("browser_download_url")
                val sha256 = SHA256.matchEntire(file.text("digest"))?.groupValues?.get(1)
                val size = file.text("size").toIntOrNull() ?: 0
                if (sha256 != null && FILE.matches(url) && size in 1..MOST) Release(version, url, sha256, size) else null
            }
        }.filter { newer(it.version, current) }.reduceOrNull { best, next -> if (newer(next.version, best.version)) next else best }
    }

    suspend fun newest(current: String): Release? = read(Web.text(URL, mapOf("Accept" to "application/vnd.github+json")), current)

    /** [report] gets the part that has arrived, from 0 to 1. */
    suspend fun download(release: Release, report: (Float) -> Unit): ByteArray {
        val page = Web.get(release.url, seconds = 20) { body ->
            report((body.size.toFloat() / release.size).coerceAtMost(1f))
            body.size > release.size // It is not what was announced.
        }
        if (page.status != 200 || !matches(release, page.body)) throw IOException("not the announced file")
        return page.body
    }

    fun matches(release: Release, file: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) } == release.sha256
}
