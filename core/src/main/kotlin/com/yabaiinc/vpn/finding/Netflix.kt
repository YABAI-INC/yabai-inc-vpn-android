package com.yabaiinc.vpn.finding

import com.yabaiinc.vpn.engine.Bytes
import com.yabaiinc.vpn.engine.Page
import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.engine.TunnelError
import com.yabaiinc.vpn.engine.WebConnection
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.net.URI
import java.net.URLDecoder

/**
 * Finds out what Netflix offers at an internet address, and in which country.
 *
 * This is unofficial. To an address it believes is a VPN, Netflix shows only its own productions. There
 * are two ways to ask:
 *
 * - Its public title pages, without an account. They name the country, and give away the addresses that
 *   are refused to everybody. But most refusals concern only members.
 * - The question its own player asks about a title, with the user's session. The answer depends on the
 *   profile, too: Netflix is stricter with some than with others in the same account. The first
 *   time a profile comes from an address, Netflix may say yes, and no a second later. So a yes counts
 *   only if it is still one after a while.
 */
object Netflix {
    data class Result(val found: Found, /** A trailer on Netflix's own video servers, for a speed test. */ val clip: String = "")
    data class Title(val available: Boolean?, val region: String = "", val clip: String = "")

    private const val HOST = "www.netflix.com"
    private const val ORIGINAL = 80018499 // A Netflix test clip, available everywhere.
    private val LICENSED = listOf(70143836, 81280792) // Breaking Bad; LEGO Ninjago
    const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    val BROWSER = mapOf(
        "User-Agent" to AGENT,
        "Accept-Language" to "en",
    )

    // The notice comes before the main picture ("hero") on a page that has both. Both are near the
    // start of a large page, so reading stops as soon as one has been seen.
    private const val UNAVAILABLE = "data-uia=\"locally-unavailable\""
    private const val SHOWN = "data-uia=\"hero\""
    private val DECIDED = Regex("$UNAVAILABLE|$SHOWN")
    private val PLACE = Regex("^/([a-z]{2})(?:-[a-z]{2,4})?/title/")
    private val LANGUAGE = Regex("<html[^>]*\\blang=\"[a-z]{2,3}-([A-Z]{2})\"")
    private val CLIP = Regex("property=\"og:video\" content=\"(https://[^\"]+)\"")

    fun readPage(status: Int, path: String, body: String): Title {
        // Only visitors in the United States stay at an address with no country.
        val region = (PLACE.find(path) ?: LANGUAGE.find(body.take(2000)))?.groupValues?.get(1)?.uppercase().orEmpty()
        return when {
            status in listOf(403, 404, 451) -> Title(false, region)
            // A fault or rate limit proves nothing.
            status != 200 || !DECIDED.containsMatchIn(body) -> Title(null, region)
            UNAVAILABLE in body -> Title(false, region)
            else -> Title(true, region, CLIP.find(body)?.groupValues?.get(1)?.replace("&amp;", "&").orEmpty())
        }
    }

    private fun conclude(licensed: List<Boolean?>, original: Boolean?, region: String) = Found(
        if (true in licensed) FULL else if (null in licensed || original == null) ERROR
        else if (original) ORIGINALS else BLOCKED, region)

    /** Ask over the phone's own connection. */
    suspend fun check(): Found {
        val seen = ArrayList<Boolean?>()
        var region = ""
        for (title in LICENSED + ORIGINAL) {
            val page = try {
                Web.get("https://$HOST/title/$title", BROWSER) { it.has(DECIDED) }
            } catch (_: IOException) {
                return Found(ERROR, region)
            }
            val found = readPage(page.status, URI(page.place).path.orEmpty(), page.text)
            region = region.ifEmpty { found.region }
            if (found.available == true && title != ORIGINAL) return Found(FULL, region)
            seen += found.available
        }
        return conclude(seen.dropLast(1), seen.last(), region)
    }

    private suspend fun openTitle(tunnel: Tunnel, title: Int, country: String): Title {
        var path = if (country.isEmpty()) "/title/$title" else "/$country/title/$title"
        var connection: WebConnection? = null
        try {
            repeat(5) {
                val open = connection ?: tunnel.openWebsite(HOST).also { connection = it }
                val page = open.get(path, BROWSER) { it.has(DECIDED) }
                if (page.status !in REDIRECTS) return readPage(page.status, path, page.text)
                val target = target(path, page) ?: return Title(null)
                if (target.host != HOST) return Title(null)
                path = target.rawPath
                if (!open.reusable) {
                    open.close()
                    connection = null
                }
            }
            return Title(null)
        } finally {
            connection?.close()
        }
    }

    private fun target(path: String, page: Page): URI? =
        try { URI("https://$HOST$path").resolve(page.place) } catch (_: IllegalArgumentException) { null }

    /** Where Netflix sends a visitor who does not say which country they want. */
    private suspend fun visitorCountry(tunnel: Tunnel): String {
        val connection = tunnel.openWebsite(HOST)
        try {
            val path = "/title/${LICENSED[0]}"
            val page = connection.get(path, BROWSER) { it.size > 500 }
            return readPage(page.status, target(path, page)?.path ?: path, page.text).region
        } finally {
            connection.close()
        }
    }

    /** Check the internet address of a server we are logged in to. */
    suspend fun checkThrough(tunnel: Tunnel, expected: String): Result = coroutineScope {
        suspend fun look(title: Int, country: String): Title {
            var page = Title(null)
            repeat(2) {
                try {
                    page = openTitle(tunnel, title, country)
                    if (page.available != null) return page
                } catch (_: TunnelError) {
                }
            }
            return page
        }

        // Ask two things at once instead of following a redirect: which country Netflix sees, and
        // whether that country's page offers the title. There is no such redirect in the US.
        var country = expected.lowercase().takeIf { it.length == 2 && it != "us" }.orEmpty()
        var region = ""
        var first = Title(null)
        if (country.isNotEmpty()) {
            val seen = async { try { visitorCountry(tunnel) } catch (_: TunnelError) { "" } }
            first = look(LICENSED[0], country)
            region = seen.await()
        }
        if (country.isEmpty() || region.lowercase() != country) {
            country = ""
            first = look(LICENSED[0], "")
            region = first.region
        }
        if (first.available == true) return@coroutineScope Result(Found(FULL, region), first.clip)
        val others = (LICENSED.drop(1) + ORIGINAL).map { async { look(it, country) } }.awaitAll()
        region = region.ifEmpty { others.firstOrNull { it.region.isNotEmpty() }?.region.orEmpty() }
        Result(conclude(listOf(first.available) + others.dropLast(1).map { it.available }, others.last().available, region),
            others.firstOrNull { it.clip.isNotEmpty() }?.clip.orEmpty())
    }

    private val REDIRECTS = listOf(301, 302, 303, 307, 308)

    // -- as a member --------------------------------------------------------

    const val LOGIN = "https://$HOST/login"
    const val HOME = "https://$HOST"
    private val INSIDE = listOf("/browse", "/profiles", "/ProfilesGate") // Pages that only members reach.
    private val SESSION = listOf("NetflixId", "SecureNetflixId") // The cookies that are the whole session.
    private const val MEMBER = "/nq/website/memberapi/release/"
    private val PROFILE = Regex("\"profileName\":\"((?:[^\"\\\\]|\\\\.)*)\",\"guid\":\"([A-Z0-9]{20,40})\"")
    private val ESCAPED = Regex("\\\\(?:x([0-9A-Fa-f]{2})|u([0-9A-Fa-f]{4})|(.))")

    /** Netflix does not know this session any more. */
    class SignedOut : Exception()

    fun isInside(url: String): Boolean = try {
        URI(url).run { host == HOST && INSIDE.any { path.orEmpty().startsWith(it) } }
    } catch (_: java.net.URISyntaxException) { false }

    /** The session in what a browser would send, or nothing if it is not complete. Visitors who are not signed in have one, too. */
    fun session(cookies: String): Map<String, String> = cookies.split(';').filter { '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }.filterKeys(SESSION::contains).takeIf { it.size == SESSION.size }.orEmpty()

    private fun asMember(cookies: Map<String, String>) =
        BROWSER + mapOf("Accept" to "application/json", "Cookie" to SESSION.joinToString("; ") { "$it=${cookies[it]}" })

    private fun question(title: Int) = "${MEMBER}metadata?movieid=$title"

    /** Whether a member may watch the title that was asked about. Null: no clear answer. */
    fun readMember(status: Int, body: String): Boolean? {
        if (status == 401) throw SignedOut()
        val answer = try { if (status == 200) Json.parseToJsonElement(body) as? JsonObject else null } catch (_: SerializationException) { null }
        return if (answer?.get("video") is JsonObject) true
            else if ((answer?.get("name") as? JsonPrimitive)?.content == "PathBoundError") false else null
    }

    private const val SETTLE = 5_000L // Milliseconds until a yes is asked for again.

    /** Ask as few questions as possible: each is one with the user's account. */
    internal suspend fun memberSees(settle: Long = SETTLE, ask: suspend (Int) -> Boolean?): Boolean? {
        val licensed = LICENSED.map { title ->
            val first = ask(title)
            if (first != true) return@map first
            delay(settle)
            ask(title).also { if (it == true) return true }
        }
        // If not even its own title is there, something else is wrong.
        return if (null in licensed || ask(ORIGINAL) != true) null else false
    }

    /** Whether a member sees everything through this server, and not only originals. Only on its loop. */
    suspend fun memberThrough(tunnel: Tunnel, cookies: Map<String, String>): Boolean? {
        var connection = tunnel.openWebsite(HOST)
        try {
            return memberSees { title ->
                if (!connection.reusable) {
                    connection.close()
                    connection = tunnel.openWebsite(HOST)
                }
                val page = connection.get(question(title), asMember(cookies))
                readMember(page.status, page.text)
            }
        } finally {
            connection.close()
        }
    }

    /** The same over the phone's current connection. */
    suspend fun member(cookies: Map<String, String>): Boolean? = try {
        memberSees { title -> Web.get(HOME + question(title), asMember(cookies), follow = false).let { readMember(it.status, it.text) } }
    } catch (_: IOException) {
        null
    }

    /** The names of an account's profiles, by their number. */
    fun readProfiles(page: String): Map<String, String> = PROFILE.findAll(page).associate { found ->
        found.groupValues[2] to ESCAPED.replace(found.groupValues[1]) { part ->
            val (short, long, other) = part.destructured
            (short + long).ifEmpty { null }?.toInt(16)?.toChar()?.toString() ?: other
        }
    }

    suspend fun profiles(cookies: Map<String, String>): Map<String, String> {
        repeat(3) { // Large pages of Netflix's sometimes end too early.
            try {
                val page = Web.get("$HOME/browse", asMember(cookies) + ("Accept" to "*/*"), follow = false)
                if (page.status != 200) return emptyMap()
                readProfiles(page.text).ifEmpty { null }?.let { return it }
            } catch (_: IOException) {
            }
        }
        return emptyMap()
    }

    /** The number of the profile that a session is in. */
    fun profileOf(cookies: Map<String, String>): String =
        URLDecoder.decode(cookies["NetflixId"].orEmpty(), "UTF-8").split('&').firstOrNull { it.startsWith("pg=") }?.substring(3).orEmpty()

    /** The same session in another profile, as when one is chosen on the website. Null if Netflix did not open it. */
    suspend fun enter(cookies: Map<String, String>, number: String): Map<String, String>? {
        val page = try {
            Web.get("$HOME${MEMBER}profiles/switch?switchProfileGuid=$number", asMember(cookies), follow = false)
        } catch (_: IOException) {
            return null
        }
        val changed = cookies + page.cookies.filter { (name, value) -> name in SESSION && value.isNotEmpty() }
        return changed.takeIf { page.status == 200 && profileOf(it) == number }
    }

    suspend fun signOut(cookies: Map<String, String>) {
        try { Web.get("$HOME/SignOut", asMember(cookies) + ("Accept" to "*/*"), follow = false) } catch (_: IOException) { }
    }
}
