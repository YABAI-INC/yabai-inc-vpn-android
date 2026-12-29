package com.yabaiinc.vpn

import com.yabaiinc.vpn.engine.Bytes
import com.yabaiinc.vpn.engine.DataKeys
import com.yabaiinc.vpn.engine.Gunzip
import com.yabaiinc.vpn.engine.Page
import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.ProfileError
import com.yabaiinc.vpn.finding.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

/** Most examples come from the desktop app, so that both understand the world in the same way. */
class FindingTest {
    private val examples = Json.parseToJsonElement(javaClass.getResource("/examples.json")!!.readText()).jsonObject
    private fun JsonElement.text(name: String) = jsonObject.getValue(name).jsonPrimitive.content
    private fun list(name: String) = examples.getValue(name).jsonArray

    @Test
    fun `answers of services are understood`() {
        for (example in list("answers")) {
            val (status, region) = example.jsonObject.getValue("found").jsonArray.map { it.jsonPrimitive.content }
            val page = Page(example.text("status").toInt(), mapOf("location" to example.text("place")), example.text("body").toByteArray())
            assertEquals("$example", Found(status, region), Services.ALL.getValue(example.text("key")).read(page))
        }
    }

    @Test
    fun `an unexpected page is never called working`() {
        for (service in Services.ALL.values) for (status in listOf(429, 500, 503)) {
            assertEquals(service.key, ERROR, service.read(Page(status, emptyMap(), "<html>Please wait".toByteArray())).status)
        }
    }

    @Test
    fun `services are asked exactly as by the desktop app`() {
        assertEquals(list("services").map { it.text("key") }, Services.ALL.keys.toList())
        for (example in list("services")) {
            val service = Services.ALL.getValue(example.text("key"))
            assertEquals(example.text("name"), service.name)
            assertEquals(example.text("url"), service.url)
            assertEquals("https://" + example.text("site"), service.site)
            assertEquals(example.text("names_country").toBoolean(), service.namesCountry)
            assertEquals(example.jsonObject.getValue("countries").jsonArray.map { it.jsonPrimitive.content }, service.countries.sorted())
            assertEquals(example.jsonObject.getValue("headers").jsonObject.mapValues { it.value.jsonPrimitive.content }, service.headers)
            assertEquals(example.jsonObject.getValue("data"), service.data?.let(Json::parseToJsonElement) ?: JsonNull)
        }
    }

    @Test
    fun `the country must be right`() {
        for (example in list("verdicts")) {
            val found = (example.jsonObject["found"] as? JsonArray)?.map { it.jsonPrimitive.content }?.let { Found(it[0], it[1]) }
            assertEquals("$example", example.text("verdict"), Services.verdict(Services.ALL.getValue(example.text("key")), found, example.text("expected")))
        }
    }

    @Test
    fun `Netflix pages are understood`() {
        for (example in list("netflix")) {
            val found = Netflix.readPage(example.text("status").toInt(), example.text("path"), example.text("page"))
            assertEquals("$example", example.jsonObject.getValue("available").jsonPrimitive.booleanOrNull, found.available)
            assertEquals("$example", example.text("region"), found.region)
            assertEquals(if (found.available == true) "https://v.test/a?b=1&c=2" else "", found.clip)
        }
    }

    @Test
    fun `keys are derived as by OpenVPN`() {
        fun bytes(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val example = examples.getValue("prf")
        assertArrayEquals(bytes(example.text("result")),
            DataKeys.prf(bytes(example.text("secret")), example.text("label"), bytes(example.text("seed")), 256))
    }

    @Test
    fun `altered and repeated packets are ignored`() {
        // Both directions with the same keys, so that one end can talk to itself.
        val secrets = ByteArray(256) { (it % 128).toByte() }
        for (cipher in Profile.CIPHERS.keys) for (peer in listOf(DataKeys.NO_PEER, 7)) {
            val keys = DataKeys(secrets, cipher, "SHA256", 3, if (cipher.endsWith("CBC")) DataKeys.NO_PEER else peer)
            val packets = List(100) { keys.seal(ByteArray(it + 1) { 9 }) }
            assertEquals(3, packets[0][0].toInt() and 7)
            assertArrayEquals(ByteArray(3) { 9 }, keys.open(packets[2]))
            assertArrayEquals(ByteArray(1) { 9 }, keys.open(packets[0])) // Late, but new.
            assertNull(keys.open(packets[2]))
            for (at in packets[5].indices) {
                if (at == 0) continue // Which keys to use. Those would not fit.
                val altered = packets[5].copyOf().also { it[at] = (it[at] + 1).toByte() }
                assertNull("$cipher $at", keys.open(altered))
            }
            assertNotNull(keys.open(packets[5]))
            assertNotNull(keys.open(packets[99]))
            assertNull(keys.open(packets[10])) // Too old to tell.
        }
    }

    @Test
    fun `bad rows of the list are skipped`() {
        val good = Feed.parse(Samples.feed("broken,row", Samples.row("ok", sessions = "-"), Samples.row("bad", config = "no profile here"),
            Samples.row("said", "198.51.100.7", message = "\"Hello, \"\"you\"\"\"")))
        assertEquals(listOf("ok", "said"), good.map { it.hostname })
        assertEquals(0, good[0].sessions)
        for (text in listOf("", "<html>blocked</html>", Samples.feed(), Samples.feed("a,b"))) {
            assertThrows(FeedError::class.java) { Feed.parse(text) }
        }
    }

    @Test
    fun `invalid profiles are rejected`() {
        val bad = listOf("198.51.100.1 0", "198.51.100.1 99999", "host", "-evil 443", "a;b 443", "999.1.1.1 443").map { Samples.profile(it) } +
            Samples.profile(proto = "carrier-pigeon") +
            listOf("up evil.exe", "", "-----BEGIN CERTIFICATE-----\r\nQUJD\r\nup evil.exe\r\n-----END CERTIFICATE-----").map { Samples.profile(ca = it) }
        for (text in bad) assertThrows(text, ProfileError::class.java) { Profile.parse(text) }
        assertEquals(2, Profile.parse(Samples.profile(ca = Samples.pem("CERTIFICATE") + Samples.pem("CERTIFICATE"))).ca.split("BEGIN").size - 1)
    }

    @Test
    fun `other sources' profiles are read with care`() {
        val found = Profile.parse("client\nremote jp.example.net 1194 udp4\nremote jp.example.net 443 tcp-client\nauth-user-pass\n" +
            "data-ciphers AES-256-GCM:AES-128-CBC\ncipher AES-256-CBC\nauth SHA512\nverify-x509-name node-1.example.net name\nup evil.bat\n" + Samples.CA, true)
        assertEquals(listOf("jp.example.net", 1194, false, "AES-256-GCM", "SHA512", "node-1.example.net", true, ""),
            listOf(found.host, found.port, found.tcp, found.cipher, found.auth, found.name, found.needsLogin, found.cert))
        for (extra in listOf("", "auth-user-pass\ncert own.crt\nkey own.key", "auth-user-pass\ntls-crypt ta.key", "auth-user-pass\ncomp-lzo adaptive",
            "auth-user-pass\ncompress lz4", "auth-user-pass\nsecret x", "auth-user-pass\nverify-x509-name C=US,CN=x")) {
            assertThrows(extra, ProfileError::class.java) { Profile.parse("remote a.example 443\n${Samples.CA}$extra\n", true) }
        }
        for ((name, password) in listOf("me\nplugin x" to "x", "me" to "a\rb", "" to "x", "me" to "", "m".repeat(300) to "x")) {
            assertThrows(ProfileError::class.java) { found.withLogin(name, password) }
        }
    }

    @Test
    fun `VPNBook's page is read`() = runBlocking {
        val page = "<script>zz1.vpnbook.com OpenVPN</script><b>us16.vpnbook.com</b> <i>Online</i> OpenVPN uk68.vpnbook.com Online OpenVPN " +
            "pl134.vpnbook.com Online PPTP <p>Username: vpnbook. Password: 94ewr2x. The same login"
        val found = Sources.readVpnbook(page) { Samples.profile("$it.vpnbook.com 443", extra = "auth-user-pass") }
        assertEquals(listOf("uk68 GB uk68.vpnbook.com", "us16 US us16.vpnbook.com"), found.map { "${it.hostname} ${it.code} ${it.profile.host}" })
        assertEquals(setOf("vpnbook/94ewr2x"), found.map { "${it.profile.username}/${it.profile.password}" }.toSet())
        assertTrue(runCatching { Sources.readVpnbook("All new!") { "" } }.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun `Riseup's list is read`() {
        val way = """{"transport": [{"type": "obfs4"}, {"type": "openvpn", "ports": ["53", "1194"]}]}"""
        val list = """{"openvpn_configuration": {"cipher": "AES-256-GCM", "auth": "SHA512"}, "locations": {"Paris": {"country_code": "FR"}}, "gateways": [
            {"host": "vpn02-par.riseup.net", "ip_address": "198.51.100.8", "location": "Paris", "capabilities": $way},
            {"host": "odd", "ip_address": "bad host\nup x", "location": "Paris", "capabilities": $way}, {"host": "gone"}]}"""
        val found = Sources.readRiseup(list.replace("\nup", "\\nup"), Samples.pem("CERTIFICATE").trim(), Samples.pem("RSA PRIVATE KEY") + Samples.pem("CERTIFICATE"))
        assertEquals("vpn02-par", found.first().hostname)
        assertEquals(1194, found.first().profile.port)
        assertTrue(found.first().profile.key.isNotEmpty() && !found.first().profile.needsLogin)
        assertTrue(found.none { "up" in it.profile.host })
    }

    @Test
    fun `the order weighs services against speed`() {
        val servers = Samples.servers("fast", "complete", "dead", "slow")
        val all = Services.MAJOR.associate { it.key to Found(if (it.key == "prime") COUNTRY else FULL, "JP") }
        val none = Services.MAJOR.associate { it.key to Found(BLOCKED, "JP") }
        val results = mapOf(
            servers[0].key to TestResult(status = OK, ping = 100, speed = 90.0, services = none),
            servers[1].key to TestResult(status = OK, ping = 200, speed = 20.0, services = all),
            servers[2].key to TestResult(status = OFFLINE),
            servers[3].key to TestResult(status = OK, ping = 300, speed = 0.8, services = all))
        assertEquals(listOf("complete", "fast", "slow"), Judge.rank(servers, results, Services.MAJOR).map { it.hostname })
        assertEquals("fast", Judge.rank(servers, results, emptyList())[0].hostname)
    }

    @Test
    fun `the first servers of the list are all timed`() {
        // As on a real phone: the first nine are slow, and then others nobody had timed took their places.
        val servers = Samples.servers(*Array(60) { "vpn$it" })
        val good = Services.MAJOR.associate { it.key to Found(if (it.key == "prime") COUNTRY else FULL, "JP") }
        fun timed(most: Int = Timing.MOST, speed: (Int) -> Double): Pair<Int, List<Double>> {
            val results = servers.withIndex().associateTo(HashMap()) { (at, server) -> server.key to TestResult(status = OK, ping = 100 + at, services = good) }
            val timing = Timing(Services.MAJOR, servers, results)
            var count = 0
            while (true) {
                val server = timing.next(most) ?: break
                results[server.key] = results.getValue(server.key).copy(speed = speed(count++))
            }
            return count to Judge.rank(servers, results, Services.MAJOR).take(Timing.FIRST).map { results.getValue(it.key).speed }
        }
        timed { if (it < 9) 1.2 else 8.0 }.let { (count, first) -> assertEquals(21, count); assertTrue("$first", first.all { it == 8.0 }) }
        assertEquals(12, timed { 20.0 }.first)
        assertEquals(Timing.MOST, timed { 0.5 }.first) // Phones have to pay for data.
        assertEquals(Timing.FEW, timed(Timing.FEW) { 0.5 }.first)
        assertEquals(13, timed { if (it == 0) 0.0 else 20.0 }.first) // The one without a speed does not take a place.
    }

    @Test
    fun `what a member saw comes first, and shared addresses last`() {
        val servers = Samples.servers("shared", "own", "seen", "refused")
        fun result(status: String, address: String, speed: Double) =
            TestResult(status = OK, ping = 100, speed = speed, address = address, services = mapOf("netflix" to Found(status, "JP")))
        val results = mapOf(
            servers[0].key to result(FULL, "203.0.113.200", 40.0),
            servers[1].key to result(FULL, servers[1].ip, 40.0),
            servers[2].key to result(CONFIRMED, "203.0.113.200", 12.0),
            servers[3].key to result(ORIGINALS, servers[3].ip, 90.0))
        assertEquals(listOf("seen", "own", "shared", "refused"), Judge.rank(servers, results, listOf(Services.NETFLIX)).map { it.hostname })
    }

    @Test
    fun `lists and settings are remembered`() {
        val folder = Files.createTempDirectory("storage").toFile()
        val storage = Storage(folder)
        val (header, rows) = Feed.split(Samples.feed(Samples.row("a"), Samples.row("b", "198.51.100.2")))
        storage.mergeListed(header, rows)
        storage.mergeListed(header, Feed.split(Samples.feed(Samples.row("c", "198.51.100.3"))).second)
        storage.settings = storage.settings.copy(country = "JP", favourites = listOf("b|198.51.100.2"))
        storage.results = mapOf("new" to TestResult(System.currentTimeMillis(), OK), "old" to TestResult(5, OK))
        storage.saveResults()
        val again = Storage(folder)
        assertEquals(setOf("a", "b", "c"), Feed.parse(again.loadListed()).map { it.hostname }.toSet())
        assertEquals("JP", again.settings.country)
        assertEquals(setOf("new"), again.results.keys)
        folder.resolve("settings.json").writeText("{broken")
        assertEquals(Settings(), Storage(folder).settings)
    }

    @Test
    fun `compressed pages arrive in pieces`() {
        val text = "Hello ".repeat(20_000)
        val packed = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
        for (size in listOf(1, 7, 100_000)) {
            val body = Bytes()
            val gunzip = Gunzip()
            for (at in packed.indices step size) gunzip.unpack(packed.copyOfRange(at, minOf(packed.size, at + size)), body)
            assertEquals(text, body.latin())
        }
    }

    @Test
    fun `the public address is read`() {
        assertEquals(PublicAddress("192.0.2.1", "JP"), PublicAddress.parse("fl=1\nip=192.0.2.1\nloc=JP\n"))
        assertNull(PublicAddress.parse("nonsense"))
    }
}
