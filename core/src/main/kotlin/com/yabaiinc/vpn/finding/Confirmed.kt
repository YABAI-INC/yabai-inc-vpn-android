package com.yabaiinc.vpn.finding

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Which servers a member of Netflix has really seen working.
 *
 * Netflix refuses most VPNs only once somebody is signed in, so a test without an account cannot tell.
 * The user can sign in for exact tests; the best few servers are then checked with that session, one
 * after another. What was found is kept here by the address websites see, and may be shared through the
 * list that the desktop app uses, too, so that others profit without an account.
 *
 * Netflix is stricter with some profiles than with others. That one of the less strict sees everything
 * helps nobody else, so such answers are only shared once the same session has been refused somewhere
 * that looks fine without an account.
 */
class Confirmed(private val storage: Storage, /** Empty: no list. */ private val list: String = LIST) {
    @Serializable
    data class Entry(val address: String, val works: Boolean, val time: Long)

    /** The password is never known to the app. */
    @Serializable
    data class Account(
        val cookies: Map<String, String>,
        /** The name of the profile, to show it. */
        val profile: String,
        /** When it was last refused where visitors are not. */
        val strict: Long = 0,
        /** Netflix has forgotten the session. */
        val ended: Boolean = false,
    )

    private val own = ConcurrentHashMap<String, Entry>()
    @Volatile private var shared = emptyMap<String, Entry>()
    private val found = ConcurrentHashMap<String, Boolean>() // Not saved and shared yet.
    @Volatile private var looked = 0L

    @Volatile var account: Account? = storage.account
        private set

    /** One that can be used. */
    val usable: Account? get() = account?.takeUnless { it.ended }

    /** A test is using the account right now. */
    @Volatile var checking = false

    init {
        storage.checks.filter(::counts).forEach { own[it.address] = it }
    }

    // -- the account --------------------------------------------------------

    private fun use(account: Account?) {
        this.account = account
        storage.account = account
    }

    fun signedIn(cookies: Map<String, String>, profile: String) {
        own.clear() // What another profile saw says nothing about this one.
        storage.checks = emptyList()
        use(Account(cookies, profile))
    }

    fun signOut() {
        own.clear()
        storage.checks = emptyList()
        use(null)
    }

    fun ended() = use(account?.copy(ended = true))

    // -- what is known ------------------------------------------------------

    /** What the user's own account saw counts more than what others say. Null: nobody has looked lately. */
    fun look(address: String): Boolean? = (own[address]?.takeIf(::counts) ?: shared[address]?.takeIf(::counts))?.works

    /**
     * What a test without an account found, corrected by what is known. That test has the last word when
     * it says no: whatever is refused to everybody is refused to members.
     */
    fun apply(address: String, status: String): String {
        if (address.isNotEmpty() && status == ORIGINALS && look(address) == true) {
            own.remove(address)
            shared = shared - address
            found[address] = false // Whoever counted on it should hear of this.
        }
        val known = if (address.isNotEmpty() && status == FULL) look(address) else null
        return when (known) { null -> status; true -> CONFIRMED; false -> ORIGINALS }
    }

    fun learn(address: String, works: Boolean) {
        own[address] = Entry(address, works, System.currentTimeMillis())
        found[address] = works
        if (!works) account = account?.copy(strict = System.currentTimeMillis())
    }

    /**
     * The same as [apply], with the user's account asked over the phone's current connection. That may
     * have ended meanwhile, so [stillThere] says whether the answer is about it.
     */
    suspend fun overConnection(address: String, status: String, stillThere: () -> Boolean): String {
        val account = usable
        if (account != null && address.isNotEmpty() && status == FULL) {
            val sees = try { Netflix.member(account.cookies) } catch (_: Netflix.SignedOut) { ended(); null }
            if (sees != null && stillThere()) learn(address, sees)
        }
        return apply(address, status)
    }

    /** How many more servers may be checked, so that somebody who tests all day does not stand out. */
    fun leftToday(atOnce: Int) = maxOf(0, TESTS_A_DAY * atOnce - own.values.count { younger(it.time, DAY) })

    /** After a test. Takes a moment, as it tells the list. */
    suspend fun finish(share: Boolean) {
        val news = found.toMap()
        if (news.isEmpty()) return
        news.keys.forEach(found::remove)
        storage.checks = own.values.filter(::counts)
        storage.account = account
        val strict = account?.let { younger(it.strict, 30 * DAY) } == true
        val sent = news.filterValues { works -> !works || strict }
        if (!share || sent.isEmpty() || list.isEmpty()) return
        val text = buildJsonObject {
            putJsonArray("checks") {
                for ((address, works) in sent) addJsonObject { put("service", "netflix"); put("ip", address); put("works", works) }
            }
        }.toString()
        // It gets addresses of servers and nothing about the user.
        try { Web.get("$list/v1/checks", mapOf("Content-Type" to "application/json"), text.toByteArray(), seconds = 8, follow = false) } catch (_: IOException) { }
    }

    /** Ask the list what others found. Without an answer, what was known stays. */
    suspend fun fetch() {
        if (list.isEmpty() || System.nanoTime() / 1_000_000 - looked < 10 * MINUTE && looked != 0L) return
        val text = try { Web.text("$list/v1/checks", seconds = 6) } catch (_: IOException) { return }
        shared = read(text) ?: return
        looked = System.nanoTime() / 1_000_000
    }

    companion object {
        const val LIST = "https://api.yabailist.workers.dev"
        private const val DAY = 24 * HOUR
        private const val TESTS_A_DAY = 5 // With as many checks as the user allows for one test.
        private const val MOST = 5000
        private val ADDRESS = Regex("\\d{1,3}(\\.\\d{1,3}){3}")

        // A server that works may be recognised any day. One that was recognised mostly stays so, but
        // the address may be given to somebody else.
        private fun counts(entry: Entry) = younger(entry.time, if (entry.works) DAY else 3 * DAY)

        /** Whoever runs the list, or changed it, may have sent anything. */
        fun read(text: String): Map<String, Entry>? {
            val rows = try { Json.parseToJsonElement(text).jsonObject["checks"]?.jsonArray } catch (_: IllegalArgumentException) { null } ?: return null
            return rows.take(MOST).mapNotNull { row ->
                try {
                    val (service, address, works, age) = (row as JsonArray).map { it as JsonPrimitive }
                    if (service.content != "netflix" || !ADDRESS.matches(address.content) || works.int !in 0..1 || age.isString || age.long < 0) null
                    else Entry(address.content, works.int == 1, System.currentTimeMillis() - age.long * 1000)
                } catch (_: RuntimeException) {
                    null
                }
            }.associateBy { it.address }
        }
    }
}
