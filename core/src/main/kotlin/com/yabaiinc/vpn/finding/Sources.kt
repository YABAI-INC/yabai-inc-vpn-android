package com.yabaiinc.vpn.finding

import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.ProfileError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Where servers come from. What they send is read like any other profile: only checked values are used. */
class Sources(private val storage: Storage) {
    /**
     * Ask every source, and report each list as it arrives. False if VPN Gate gave nothing; the
     * others are only an addition.
     */
    suspend fun collect(report: suspend (String, List<Server>) -> Unit): Boolean = coroutineScope {
        val gate = async { attempt { gate() }?.also { report(Feed.SOURCE, it) } != null }
        launch { attempt { vpnbook() }?.let { report(BOOK, it) } }
        launch { attempt { riseup() }?.let { report(RISEUP, it) } }
        val answered = gate.await()
        val more = attempt { mirrors() }.orEmpty()
        if (more.isNotEmpty()) report(Feed.SOURCE, more)
        answered || more.isNotEmpty()
    }

    /** Another site's surprise must not hide the rest. */
    private suspend fun <T> attempt(work: suspend () -> T): T? = try {
        work()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    private suspend fun gate(): List<Server> {
        repeat(2) { // VPN Gate's website is often slow to answer.
            val page = attempt { Web.get(FEED, seconds = 20) }
            // A hotel's login page, for example, must not replace the remembered list.
            if (page != null && page.status == 200 && "#HostName" in page.text) {
                val (header, rows) = Feed.split(page.text)
                return Feed.parse(storage.mergeListed(header, rows))
            }
        }
        throw FeedError("Could not reach VPN Gate.")
    }

    /**
     * Servers from some of VPN Gate's mirror sites, which each list about 80 others.
     *
     * Volunteers run the mirrors, and refuse those who ask too much. So each is asked once, never two
     * of the same network, and no more than now and then.
     */
    private suspend fun mirrors(): List<Server> = coroutineScope {
        val saved = storage.mirrors
        if (EVERY in saved.rests) return@coroutineScope emptyList()
        val sites = attempt { SITE.findAll(Web.text(MIRRORS)).map { it.value }.toSortedSet().toList() }
            .orEmpty().ifEmpty { saved.sites }
        val networks = sites.groupBy(::network).filterKeys { it !in saved.rests }
        val chosen = networks.keys.shuffled().take(4)
        val now = System.currentTimeMillis()
        val rests = ConcurrentHashMap(saved.rests + (chosen + EVERY).associateWith { now + 30 * MINUTE })
        storage.mirrors = Mirrors(sites, rests) // First, so that a crash cannot lead to asking again.
        val remembered = storage.loadListed()
        if (chosen.isEmpty() || remembered.isEmpty()) return@coroutineScope emptyList()
        val header = Feed.split(remembered).first
        // These came over plain HTTP from a stranger. VPN Gate's servers all have the same
        // authority, so any other server does not belong in this list.
        val known = Feed.parse(remembered).map { it.profile.ca }.toSet()
        val rows = chosen.map { name ->
            async {
                attempt {
                    // Asked for a compressed list, mirrors start to answer but never finish. What a
                    // slow one has sent after 20 seconds is of use too.
                    val late = now + 20_000
                    val page = Web.get(networks.getValue(name).random() + "api/iphone/", mapOf("Accept-Encoding" to "identity"),
                        seconds = 12) { System.currentTimeMillis() > late }
                    if (page.status != 200) rests[name] = now + 24 * HOUR
                    val (kind, found) = Feed.split(page.text)
                    val genuine = if (kind == header) Feed.parse(page.text).filter { it.profile.ca in known }.map { it.key }.toSet() else emptySet()
                    found.filterKeys { it in genuine }
                }.orEmpty()
            }
        }.awaitAll().fold(emptyMap<String, String>()) { all, some -> all + some }
        storage.mirrors = Mirrors(sites, rests)
        if (rows.isEmpty()) emptyList() else Feed.parse(storage.mergeListed(header, rows, replace = false))
    }

    /** Neighbouring addresses probably belong to the same volunteer. */
    private fun network(site: String): String {
        val host = site.substringAfter("//").substringBefore(':')
        return if (host.all { it.isDigit() || it == '.' }) host.split('.').take(2).joinToString(".") else host
    }

    private suspend fun vpnbook(): List<Server> = readVpnbook(Web.text("https://www.vpnbook.com/freevpn")) { name ->
        Web.text("https://www.vpnbook.com/api/openvpn?hostname=$name.vpnbook.com&protocol=udp25000")
    }

    private suspend fun riseup(): List<Server> = readRiseup(
        Web.text("${BLACK}config/eip-service.json"), Web.text("https://black.riseup.net/ca.crt").trim(),
        Web.text("${BLACK}cert")) // Anonymous, and valid for about a month.

    companion object {
        const val BOOK = "vpnbook"
        const val RISEUP = "riseup"
        private const val FEED = "https://www.vpngate.net/api/iphone/"
        private const val MIRRORS = "https://www.vpngate.net/en/sites.aspx"
        private const val BLACK = "https://api.black.riseup.net/3/"
        private const val EVERY = "*"
        private val SITE = Regex("http://[\\w.-]+:\\d{1,5}/")
        private val COUNTRIES = mapOf("us" to "US", "ca" to "CA", "uk" to "GB", "de" to "DE", "fr" to "FR", "pl" to "PL")

        suspend fun readVpnbook(page: String, profile: suspend (String) -> String): List<Server> {
            val text = page.replace(Regex("(?s)<(script|style).*?</\\1>"), " ").replace(Regex("<[^>]+>"), " ")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace(Regex("\\s+"), " ")
            val names = Regex("\\b([a-z]{2}\\d{1,4})\\.vpnbook\\.com (?:Online )?OpenVPN").findAll(text)
                .map { it.groupValues[1] }.filter { it.take(2) in COUNTRIES }.toSortedSet()
            val login = Regex("Username: (\\S+?)\\. Password: (\\S+?)\\. ").find(text)
            if (names.isEmpty() || login == null) throw IOException("VPNBook's page has changed")
            // Their profiles differ only in the server's name. Over TCP, some carry no traffic.
            val common = Profile.parse(profile(names.first()), personal = true).withLogin(login.groupValues[1], login.groupValues[2])
            return names.map {
                val code = COUNTRIES.getValue(it.take(2))
                Server(it, "$it.vpnbook.com", code, code, 0, common.copy(host = "$it.vpnbook.com"), BOOK)
            }
        }

        fun readRiseup(list: String, authority: String, own: String): List<Server> {
            fun part(kind: String) = Regex("(?s)-----BEGIN ([A-Z ]*$kind)-----.*?-----END \\1-----").find(own)?.value
                ?: throw IOException("missing $kind")

            val listed = Json.parseToJsonElement(list).jsonObject
            val options = listed.getValue("openvpn_configuration").jsonObject
            val places = listed.getValue("locations").jsonObject
            val servers = listed.getValue("gateways").jsonArray.mapNotNull { item ->
                try {
                    val gateway = item.jsonObject
                    fun word(name: String) = gateway.getValue(name).jsonPrimitive.content
                    val way = gateway.getValue("capabilities").jsonObject.getValue("transport").jsonArray
                        .first { it.jsonObject["type"]?.jsonPrimitive?.content == "openvpn" }.jsonObject
                    val ports = way.getValue("ports").jsonArray.map { it.jsonPrimitive.content }
                    val profile = Profile.parse(
                        "remote ${word("ip_address")} ${if ("1194" in ports) "1194" else ports[0]}\nproto udp\n" +
                            "cipher ${options.getValue("cipher").jsonPrimitive.content}\nauth ${options.getValue("auth").jsonPrimitive.content}\n" +
                            "<ca>\n$authority\n</ca>\n<cert>\n${part("CERTIFICATE")}\n</cert>\n<key>\n${part("PRIVATE KEY")}\n</key>\n",
                        personal = true)
                    val code = places.getValue(word("location")).jsonObject.getValue("country_code").jsonPrimitive.content
                    Server(word("host").substringBefore('.'), word("ip_address"), code, code, 0, profile, RISEUP)
                } catch (_: NoSuchElementException) {
                    null
                } catch (_: ProfileError) {
                    null
                } catch (_: SerializationException) {
                    null
                }
            }
            if (servers.isEmpty()) throw IOException("Riseup listed no usable servers")
            return servers
        }
    }
}
