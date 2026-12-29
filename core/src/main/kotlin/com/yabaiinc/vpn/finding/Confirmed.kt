package com.yabaiinc.vpn.finding

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
 *
 * Which servers are refused differs even between the profiles of one account. With profile cycling the
 * user chooses several, and a server is good if it works with one of them. What was seen is therefore
 * kept for each profile. Only the main one, which is asked first, tells the shared list.
 */
class Confirmed(private val storage: Storage, /** Empty: no list. */ private val list: String = LIST) {
    @Serializable
    data class Entry(val address: String, val works: Boolean, val time: Long, /** Its number. Null: the main one. */ val profile: String? = null)

    /** The password is never known to the app. */
    @Serializable
    data class Account(
        /** Of the main profile. */
        val cookies: Map<String, String>,
        /** Its name, to show it. */
        val profile: String,
        /** When it was last refused where visitors are not. */
        val strict: Long = 0,
        /** Netflix has forgotten the session. */
        val ended: Boolean = false,
        /** Of the main profile, as Netflix calls it. */
        val number: String = Netflix.profileOf(cookies),
        /** All names, by number. */
        val profiles: Map<String, String> = emptyMap(),
        /** Try the chosen profiles one after another. */
        val cycling: Boolean = false,
        /** Their numbers. */
        val chosen: List<String> = emptyList(),
        /** The cookies of the others. */
        val sessions: Map<String, Map<String, String>> = emptyMap(),
    ) {
        fun session(number: String) = if (number == this.number) cookies else sessions[number]

        /** The profiles that count, the main one first. */
        val asked: List<String> get() = listOf(number) + if (cycling) chosen.filter { it != number && it in sessions } else emptyList()

        fun name(number: String) = profiles[number] ?: if (number == this.number) profile else "?"
        val names: List<String> get() = asked.map(::name)
    }

    /** By address and profile. */
    private val own = ConcurrentHashMap<Pair<String, String>, Entry>()
    @Volatile private var shared = emptyMap<String, Entry>()
    private val found = ConcurrentHashMap<String, Entry>() // Not saved and shared yet, or the list did not answer.
    @Volatile private var unsaved = false
    @Volatile private var looked = 0L

    @Volatile var account: Account? = storage.account
        private set

    /** One that may be used now. The user can turn that off, and stays signed in. */
    val usable: Account? get() = account?.takeUnless { it.ended || !storage.settings.useAccount }

    /** A test is using the account right now. */
    @Volatile var checking = false

    init {
        storage.checks.filter(::counts).forEach { own[it.address to (it.profile ?: main)] = it }
    }

    // -- the account --------------------------------------------------------

    private fun use(account: Account?) {
        this.account = account
        storage.account = account
    }

    private val main get() = account?.number.orEmpty()

    /** Turned off, only what others found counts. What the account saw is kept for later. */
    private val counted get() = account?.takeIf { storage.settings.useAccount }
    private val asked get() = counted?.asked ?: listOf("")

    fun signedIn(cookies: Map<String, String>, profile: String, profiles: Map<String, String> = emptyMap()) {
        own.clear() // It may be another account.
        storage.checks = emptyList()
        use(Account(cookies, profile, profiles = profiles))
    }

    /**
     * Watch with the [chosen] profiles, or without [cycling] with the first of them. The main profile stays
     * if it is there. Returns whether something changed, and the names of
     * those that Netflix did not open.
     */
    suspend fun useProfiles(chosen: List<String>, cycling: Boolean, enter: suspend (Map<String, String>, String) -> Map<String, String>? = Netflix::enter): Pair<Boolean, List<String>> {
        val before = usable ?: return false to emptyList()
        val opened = LinkedHashMap<String, Map<String, String>>()
        for (number in chosen) (before.session(number) ?: enter(before.cookies, number))?.let { opened[number] = it }
        val missing = chosen.filter { it !in opened }.map(before::name)
        val now = usable
        if (opened.isEmpty() || now?.cookies != before.cookies) return false to missing // Signed out meanwhile, for example.
        val main = if (cycling && now.number in opened) now.number else opened.keys.first()
        val known = now.sessions + (now.number to now.cookies) + opened
        use(now.copy(cookies = known.getValue(main), number = main, profile = now.name(main), strict = if (main == now.number) now.strict else 0,
            cycling = cycling, chosen = if (cycling) opened.keys.toList() else now.chosen, sessions = known - main))
        val same = cycling == now.cycling && usable?.asked?.toSet() == now.asked.toSet() // If only locked ones were added.
        return !same to missing
    }

    /** Ask Netflix for the profiles again. The user may have made another one. False if it did not say. */
    suspend fun refreshProfiles(ask: suspend (Map<String, String>) -> Map<String, String> = Netflix::profiles): Boolean {
        val before = usable ?: return false
        val profiles = ask(before.cookies)
        val now = usable
        if (profiles.isEmpty() || now?.cookies != before.cookies) return false
        use(now.copy(profiles = profiles))
        return true
    }

    fun signOut() {
        own.clear()
        storage.checks = emptyList()
        use(null)
    }

    fun ended() = use(account?.copy(ended = true))

    // -- what is known ------------------------------------------------------

    /** What the user's own account saw counts more than what others say. Null: nobody has looked lately. */
    fun look(address: String): Boolean? {
        ownSees(address)?.let { return it }
        // That somebody else was refused does not mean that all of several profiles are.
        return shared[address]?.takeIf(::counts)?.works?.takeIf { it || asked.size == 1 }
    }

    /** What each profile that counts saw there. */
    private fun each(address: String) = asked.associateWith { own[address to it]?.takeIf(::counts)?.works }

    /** Whether one of the profiles works. Null: not known for all. */
    fun ownSees(address: String): Boolean? = each(address).values.let { seen -> if (true in seen) true else if (null in seen) null else false }

    /**
     * Whether there is nothing to ask. With several profiles, that it works for somebody else does not say
     * with which of them.
     */
    fun settled(address: String): Boolean = when {
        asked.size == 1 -> look(address) != null
        storage.settings.firstProfileOnly -> ownSees(address) != null
        else -> toAsk(address).isEmpty()
    }

    /** The profiles that have not seen this address yet, in the order to try them. */
    fun toAsk(address: String): List<String> = each(address).filterValues { it == null }.keys.toList()

    /** With profile cycling: the name of each profile, and whether this address works with it. Empty if none was asked. */
    fun seenBy(address: String): List<Pair<String, Boolean?>> {
        val account = counted?.takeIf { it.cycling && address.isNotEmpty() } ?: return emptyList()
        return each(address).map { (number, works) -> account.name(number) to works }.takeIf { seen -> seen.any { it.second != null } }.orEmpty()
    }

    /**
     * What a test without an account found, corrected by what is known. That test has the last word when
     * it says no: whatever is refused to everybody is refused to members.
     */
    fun apply(address: String, status: String): String {
        if (address.isNotEmpty() && status == ORIGINALS && look(address) == true) {
            own.keys.removeAll { it.first == address }
            shared = shared - address
            found[address] = Entry(address, false, System.currentTimeMillis()) // Whoever counted on it should hear of this.
        }
        val known = if (address.isNotEmpty() && status == FULL) look(address) else null
        return when (known) { null -> status; true -> CONFIRMED; false -> ORIGINALS }
    }

    /** [number] is the profile that saw it. */
    fun learn(address: String, works: Boolean, number: String = main) {
        val entry = Entry(address, works, System.currentTimeMillis(), number)
        own[address to number] = entry
        unsaved = true // Also what only the other profiles saw.
        if (number != main) return
        found[address] = entry
        if (!works) account = account?.copy(strict = System.currentTimeMillis())
    }

    /**
     * The same as [apply]. If the user wants that, the account is asked over the phone's current connection.
     * That may have ended meanwhile, so [stillThere] says whether the answer is about it. All profiles that
     * count are asked, to show which of them work here.
     */
    suspend fun overConnection(address: String, status: String, ask: suspend (Map<String, String>) -> Boolean? = Netflix::member, stillThere: () -> Boolean): String {
        // Usually not: a test has just asked, and each question more is a risk for the account.
        val account = usable?.takeIf { storage.settings.accountOnConnect }
        if (account != null && address.isNotEmpty() && status == FULL) {
            val sees = try {
                coroutineScope { account.asked.map { number -> async { number to account.session(number)?.let { ask(it) } } }.awaitAll() } // Each answer takes some seconds.
            } catch (_: Netflix.SignedOut) {
                ended()
                emptyList()
            }
            if (stillThere()) for ((number, works) in sees) if (works != null) learn(address, works, number)
        }
        return apply(address, status)
    }

    /** How many more servers may be checked, so that somebody who tests all day does not stand out. */
    fun leftToday(atOnce: Int) = maxOf(0, TESTS_A_DAY * atOnce - own.values.filter { younger(it.time, DAY) }.distinctBy { it.address }.size)

    /** After a test. Takes a moment, as it tells the list. */
    suspend fun finish(share: Boolean) {
        val all = found.toMap()
        if (all.isEmpty() && !unsaved) return
        unsaved = false
        all.forEach { (address, entry) -> found.remove(address, entry) }
        val news = all.filterValues { younger(it.time, SEND_WITHIN) }
        storage.checks = own.values.filter(::counts)
        storage.account = account
        val strict = account?.let { younger(it.strict, 30 * DAY) } == true
        val sent = news.values.filter { !it.works || strict }.sortedBy { it.time }.takeLast(MOST_SENT)
        if (!share || sent.isEmpty() || list.isEmpty()) return
        val text = buildJsonObject {
            putJsonArray("checks") {
                for (each in sent) addJsonObject { put("service", "netflix"); put("ip", each.address); put("works", each.works) }
            }
        }.toString()
        // It gets addresses of servers and nothing about the user.
        val taken = try {
            Web.get("$list/v1/checks", mapOf("Content-Type" to "application/json"), text.toByteArray(), seconds = 8, follow = false).status.let { it != 429 && it < 500 }
        } catch (_: IOException) {
            false
        }
        if (!taken) sent.forEach { found.putIfAbsent(it.address, it) } // With the next test, if that comes soon.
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
        private const val MOST_SENT = 40 // At once.
        private const val SEND_WITHIN = 6 * HOUR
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
