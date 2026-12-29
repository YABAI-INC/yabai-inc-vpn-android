package com.yabaiinc.vpn.finding

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.Base64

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
    /** Empty: as the phone. */
    val language: String = "",
    /** "light" or "dark". Empty: as the phone. */
    val theme: String = "",
    /** Off: the account is left alone, and stays signed in. */
    val useAccount: Boolean = true,
    /** Servers to check with the user's own account in each test. See [Confirmed]. */
    val accountChecks: Int = 5,
    /** Tell others which of them work. */
    val shareChecks: Boolean = true,
    /** With profile cycling: whether one profile that works is enough, or all are asked. */
    val firstProfileOnly: Boolean = true,
    /** Ask with the account again after connecting. */
    val accountOnConnect: Boolean = false,
    /** Say when there is a newer version of this app. */
    val checkUpdates: Boolean = true,
) {
    companion object {
        val ACCOUNT_CHECKS = 1..15
    }
}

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

/** Keeps something from other apps and people. Null means that this is not possible, or no longer. */
interface Vault {
    fun lock(open: ByteArray): ByteArray?
    fun unlock(locked: ByteArray): ByteArray?
}

/** What is remembered between two starts. Changes come from one thread at a time. */
class Storage(private val folder: File, private val vault: Vault? = null) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    var settings: Settings = read("settings", Settings.serializer()) ?: Settings()
        set(value) {
            field = value
            write("settings", Settings.serializer(), value)
        }

    @Volatile var results: Map<String, TestResult> = read("results", RESULTS).orEmpty().filterValues { younger(it.time, 24 * HOUR) }

    fun saveResults() = write("results", RESULTS, results)

    var checks: List<Confirmed.Entry>
        get() = read("checks", CHECKS).orEmpty()
        set(value) = write("checks", CHECKS, value)

    /** Whoever has this could use the user's account with a streaming service. */
    var account: Confirmed.Account?
        get() = try {
            val locked = Base64.getDecoder().decode(File(folder, "account").readText())
            vault?.unlock(locked)?.let { json.decodeFromString(Confirmed.Account.serializer(), String(it)) }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) { // Also if it is no JSON.
            null
        }
        @Synchronized set(value) {
            val file = File(folder, "account")
            val locked = value?.let { vault?.lock(json.encodeToString(Confirmed.Account.serializer(), it).toByteArray()) }
            if (locked == null) file.delete() // Rather than keep it where others could read it.
            else try {
                file.writeText(Base64.getEncoder().encodeToString(locked))
            } catch (_: IOException) {
            }
        }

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
        val CHECKS = kotlinx.serialization.builtins.ListSerializer(Confirmed.Entry.serializer())
    }
}
