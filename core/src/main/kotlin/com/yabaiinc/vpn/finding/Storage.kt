package com.yabaiinc.vpn.finding

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

const val OFFLINE = "offline"
const val BROKEN = "broken" // It answered, but could not be used.
const val REFUSED = "refused" // It did not accept our login.
const val FULL_UP = "full"
const val OK = "ok"

/** What a service answered, and the country it sees if it said so. */
@Serializable
data class Found(val status: String, val region: String = "")

@Serializable
data class TestResult(
    val time: Long = 0,
    val status: String = "",
    /** Milliseconds. */
    val ping: Int? = null,
    val services: Map<String, Found> = emptyMap(),
    /** Measured, in megabits per second. 0 if not measured. */
    val speed: Double = 0.0,
    /** Where the server's traffic leaves, which websites see. */
    val address: String = "",
    val country: String = "",
) {
    /** Recent enough to offer a server without testing it again. */
    val fresh: Boolean get() = younger(time, 10 * MINUTE)
}

@Serializable
data class Settings(
    val noticeAccepted: Boolean = false,
    val country: String = "",
    /** What a server should work with, as ticked on the screen. */
    val services: List<String> = listOf("netflix", "disney", "prime"),
    /** The services that can be ticked there. */
    val offered: List<String> = listOf("netflix", "disney", "prime"),
    val favourites: List<String> = emptyList(),
    val lastServer: String = "",
)

@Serializable
data class Listed(val header: String = "", val rows: Map<String, Row> = emptyMap()) {
    @Serializable
    data class Row(val time: Long, val line: String)
}

@Serializable
data class Mirrors(val sites: List<String> = emptyList(), /** Until when to leave which of them alone. */ val rests: Map<String, Long> = emptyMap())

const val MINUTE = 60_000L
const val HOUR = 60 * MINUTE

/** Clocks get corrected, so a moment may lie a little in the future. */
fun younger(moment: Long, limit: Long) = System.currentTimeMillis() - moment in -5 * MINUTE until limit

/** What is remembered between two starts. Changes come from one thread at a time. */
class Storage(private val folder: File) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    var settings: Settings = read("settings", Settings.serializer()) ?: Settings()
        set(value) {
            field = value
            write("settings", Settings.serializer(), value)
        }

    @Volatile var results: Map<String, TestResult> = read("results", RESULTS).orEmpty().filterValues { younger(it.time, 24 * HOUR) }

    fun saveResults() = write("results", RESULTS, results)

    var mirrors: Mirrors
        get() = (read("mirrors", Mirrors.serializer()) ?: Mirrors()).let { saved ->
            val now = System.currentTimeMillis()
            // A clock that was wrong must not stop this for ever.
            saved.copy(rests = saved.rests.filterValues { it - now in 1..24 * HOUR })
        }
        set(value) = write("mirrors", Mirrors.serializer(), value)

    fun loadListed(): String = (read("servers", Listed.serializer()) ?: Listed()).text()

    /**
     * Remember downloaded rows; returns a list that includes recent ones. Each download holds only
     * about 100 of the servers that exist, so this gives more to choose from, and an instant start.
     */
    @Synchronized
    fun mergeListed(header: String, rows: Map<String, String>, replace: Boolean = true): String {
        val now = System.currentTimeMillis()
        val saved = read("servers", Listed.serializer())?.takeIf { it.header == header } ?: Listed(header)
        val kept = settings.favourites + settings.lastServer
        val merged = LinkedHashMap(saved.rows.filter { (key, row) ->
            younger(row.time, if (key in kept) 60 * 24 * HOUR else 8 * HOUR) })
        for ((key, line) in rows) merged[key] = Listed.Row(now, if (replace) line else merged[key]?.line ?: line)
        val newest = merged.entries.sortedWith(compareBy({ it.key !in kept }, { -it.value.time })).take(600)
        return Listed(header, newest.associate { it.key to it.value }).also { write("servers", Listed.serializer(), it) }.text()
    }

    private fun Listed.text() = if (rows.isEmpty()) "" else (listOf(header) + rows.values.map { it.line }).joinToString("\n")

    private fun <T> read(name: String, kind: KSerializer<T>): T? = try {
        json.decodeFromString(kind, File(folder, "$name.json").readText())
    } catch (_: IOException) {
        null
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    @Synchronized
    private fun <T> write(name: String, kind: KSerializer<T>, value: T) {
        try {
            val temporary = File(folder, "$name.tmp")
            temporary.writeText(json.encodeToString(kind, value))
            if (!temporary.renameTo(File(folder, "$name.json"))) temporary.copyTo(File(folder, "$name.json"), overwrite = true)
        } catch (_: IOException) { // A full disk, for example. The app still works.
        }
    }

    private companion object {
        val RESULTS = kotlinx.serialization.builtins.MapSerializer(
            kotlinx.serialization.serializer<String>(), TestResult.serializer())
    }
}
