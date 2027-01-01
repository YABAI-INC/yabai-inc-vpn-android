package com.yabaiinc.vpn

import com.yabaiinc.vpn.engine.Line
import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.Refused
import com.yabaiinc.vpn.engine.TunnelError
import com.yabaiinc.vpn.finding.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

/** What the app decides, with a made-up phone and internet. */
class ControllerTest {
    private val home = PublicAddress("203.0.113.5", "US")

    private inner class FakeLine(val host: String) : Line {
        val end = CompletableDeferred<Nothing>()
        var closed = false
        override suspend fun stay(): Nothing = end.await()
        override fun close() { closed = true }
    }

    private inner class World(scope: CoroutineScope) : com.yabaiinc.vpn.World, Device {
        var servers = Samples.servers("one", "two", "three", "four")
        var status = mutableMapOf<String, String>()
        val speeds = mutableMapOf("one" to 40.0, "two" to 30.0, "three" to 20.0, "four" to 10.0)
        val refusing = mutableSetOf<String>()
        val silent = mutableSetOf<String>()
        val leaking = mutableSetOf<String>()
        val dialled = ArrayList<String>()
        val events = ArrayList<Event>()
        var line: FakeLine? = null
        var ended = 0
        var tests = 0
        var allowed = true
        val go = Channel<Unit>(Channel.UNLIMITED) // Lets a test finish.
        var wait = false
        var slow = false // Websites do not answer for a while.
        override val network = MutableStateFlow<String?>("wifi")
        val storage = Storage(Files.createTempDirectory("controller").toFile())
        val confirmed = Confirmed(storage, list = "")
        val controller = Controller(storage, this, scope, confirmed, this)

        override suspend fun collect(report: suspend (String, List<Server>) -> Unit): Boolean { report("vpngate", servers); return true }
        override suspend fun test(servers: List<Server>, wanted: List<Service>, hurry: () -> Boolean, report: suspend (Server, TestResult) -> Unit) {
            tests++
            for (server in servers) report(server, TestResult(System.currentTimeMillis(), status[server.hostname] ?: OK, 100,
                wanted.associate { it.key to Found(if (it.key == "prime") COUNTRY else FULL, server.code) }, speeds[server.hostname] ?: 1.0, server.ip, server.code))
            if (wait) go.receive()
        }
        override suspend fun address(seconds: Int, attempts: Int): PublicAddress? {
            while (slow) delay(20)
            val host = line?.takeIf { !it.closed }?.host ?: return home
            val server = servers.first { it.ip == host }
            return if (server.hostname in silent) null else if (server.hostname in leaking) home else PublicAddress(server.ip, server.code)
        }
        var netflix = Found(FULL, "JP") // Over the connection.
        override suspend fun ask(services: List<Service>) = services.associate { it.key to if (it.key == "netflix") netflix else Found(FULL, "JP") }
        override suspend fun begin() = allowed
        override suspend fun dial(profile: Profile): Line {
            val name = servers.first { it.ip == profile.host }.hostname
            dialled += name
            if (name in refusing) throw Refused()
            return FakeLine(profile.host)
        }
        override suspend fun carry(line: Line) { this.line = line as FakeLine }
        override fun end() { ended++; line = null }
        override fun notify(event: Event) { events += event }

        suspend fun see(what: String, condition: (Screen) -> Boolean): Screen = withTimeoutOrNull(8000) { controller.screen.first(condition) }
            ?: throw AssertionError("never $what: ${controller.screen.value}")
        suspend fun started(country: String = "JP") { controller.start(); if (country.isNotEmpty()) controller.chooseCountry(country) }
        suspend fun connected(name: String) = see("connected to $name") { it.connection?.let { c -> c.verified && c.server.hostname == name && !c.busy } == true }
    }

    private fun run(test: suspend World.() -> Unit) {
        // Like Android's main thread: one thing at a time, and the user's taps come from there too.
        val main = Dispatchers.Default.limitedParallelism(1)
        val job = Job()
        try { runBlocking(main) { World(CoroutineScope(job + main)).test() } } finally { job.cancel() }
    }

    @Test
    fun `a chosen country is tested and its working servers are offered, best first`() = run {
        status["one"] = OFFLINE
        started()
        val screen = see("offered") { it.choices.size >= 3 && !it.testing }
        assertEquals(listOf("two", "three", "four"), screen.choices.map { it.first.hostname })
        assertEquals(1, tests)
        assertNull(screen.connection)
    }

    @Test
    fun `opening the app forgets the country and tests nothing`() = run {
        storage.settings = storage.settings.copy(country = "JP")
        controller.start()
        controller.opened()
        see("listed") { it.countries.isNotEmpty() && !it.loading }
        delay(100)
        val screen = controller.screen.value
        assertEquals("", screen.settings.country)
        assertTrue(!screen.testing && screen.choices.isEmpty() && screen.connection == null)
        assertEquals(0, tests)
    }

    @Test
    fun `opening the app ends a test that had begun, but no connection`() = run {
        wait = true
        started()
        see("testing") { it.testing }
        controller.opened()
        see("empty") { !it.testing && it.settings.country.isEmpty() }
        wait = false
        controller.connectTo(servers[0])
        connected("one")
        controller.chooseCountry("JP")
        controller.opened()
        assertEquals("JP", storage.settings.country)
        assertEquals("one", controller.screen.value.connection?.server?.hostname)
    }

    @Test
    fun `choosing for the user connects to the best, and to the next if that one is full`() = run {
        refusing += "one"
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.chooseForMe()
        val screen = connected("two")
        assertEquals(listOf("one", "one", "one", "two"), dialled)
        assertEquals(FULL, screen.connection!!.services["netflix"]!!.status)
        assertEquals("two|198.51.100.2", storage.settings.lastServer)
        assertEquals(listOf(Event.CONNECTED), events)
        controller.disconnect()
        see("disconnected") { it.connection == null && it.problem.isEmpty() && it.known.isNotEmpty() }
        assertEquals(1, ended)
    }

    @Test
    fun `choosing during a test connects once that has ended`() = run {
        wait = true
        started()
        see("testing") { it.testing && it.done == 4 }
        controller.chooseForMe()
        see("choosing") { it.choosing }
        assertTrue(dialled.isEmpty())
        go.send(Unit)
        connected("one")
    }

    @Test
    fun `a server that lets us in but carries nothing is passed over`() = run {
        silent += "one"
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.chooseForMe()
        connected("two")
        assertEquals(listOf("one", "two"), dialled)
    }

    @Test
    fun `it is said if websites still see the normal address`() = run {
        leaking += "one"
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.connectTo(servers[0])
        val seen = see("checked") { it.connection?.checked == true }.connection!!
        assertTrue(seen.problem && !seen.verified && seen.homeKnown)
        assertEquals("", storage.settings.lastServer)
    }

    @Test
    fun `a lost connection goes on with the next best server`() = run {
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.connectTo(servers[0])
        connected("one")
        line!!.end.completeExceptionally(TunnelError("gone"))
        connected("two")
        assertEquals(listOf(Event.CONNECTED, Event.LOST, Event.CONNECTED), events)
        assertEquals(0, ended) // Android's traffic never took its normal way in between.
    }

    @Test
    fun `on another network the same server is tried first`() = run {
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.connectTo(servers[1])
        connected("two")
        network.value = null
        delay(50)
        assertEquals(1, dialled.size)
        network.value = "mobile"
        withTimeout(8000) { while (dialled.size < 2) delay(20) }
        connected("two")
        assertEquals(listOf("two", "two"), dialled)
    }

    @Test
    fun `a network change before the first check is no failure`() = run {
        silent += "one"
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        slow = true
        controller.connectTo(servers[0])
        see("carrying") { it.connection?.phase == Phase.CONNECTED }
        network.value = "mobile"
        withTimeout(8000) { while (dialled.size < 2) delay(20) }
        silent -= "one"
        slow = false
        connected("one")
        assertEquals("", controller.screen.value.problem)
        assertEquals(listOf(Event.CONNECTED), events)
    }

    @Test
    fun `giving up is said, and leaves nothing behind`() = run {
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.connectTo(servers[0])
        connected("one")
        refusing += listOf("one", "two", "three", "four")
        servers.forEach { storage.results -= it.key } // So that no other is known to work.
        // A server that refuses is asked patiently if it is the last one, so this one fails outright.
        refusing -= "one"
        silent += "one"
        line!!.end.completeExceptionally(TunnelError("gone"))
        see("without an address") { it.connection?.let { c -> c.phase == Phase.CONNECTED && c.checked && c.address == null } == true }
        controller.disconnect()
        see("disconnected") { it.connection == null }
        assertEquals(1, ended)
        assertTrue(line == null)
    }

    @Test
    fun `without Android's permission nothing is dialled`() = run {
        allowed = false
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.connectTo(servers[0])
        see("told") { it.connection == null && it.problem.isNotEmpty() }
        assertTrue(dialled.isEmpty())
    }

    @Test
    fun `a newly ticked service is tested, and an unticked one is not`() = run {
        controller.offerServices(listOf("netflix", "disney", "prime", "abema"))
        controller.tickService("abema", false)
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        val before = tests
        controller.tickService("prime", false)
        delay(1100)
        assertEquals(before, tests)
        controller.tickService("abema", true)
        see("tested with ABEMA") { screen -> screen.choices.size == 4 && screen.choices.all { "abema" in it.second.services } && !screen.testing }
        assertEquals(before + 1, tests)
    }

    @Test
    fun `without a country the user's own is avoided`() = run {
        servers = Samples.servers("near", code = "US") + Samples.servers("far").map { it.copy(ip = "198.51.100.9", profile = it.profile.copy(host = "198.51.100.9")) }
        started("")
        see("listed") { it.countries.size == 2 && !it.loading }
        delay(100)
        controller.chooseForMe()
        connected("far")
        assertEquals(listOf("far"), dialled)
    }

    @Test
    fun `stopping a test keeps what was found`() = run {
        wait = true
        started()
        see("testing") { it.testing && it.done == 4 }
        controller.stopTest()
        val screen = see("stopped") { !it.testing }
        assertEquals(4, screen.choices.size) // During the test, only the first three.
        assertTrue(dialled.isEmpty())
    }

    @Test
    fun `only a few are shown while the order still changes`() = run {
        wait = true
        started()
        assertEquals(3, see("testing") { it.testing && it.done == 4 }.choices.size)
        go.send(Unit)
        assertEquals(4, see("tested") { !it.testing }.choices.size)
    }

    @Test
    fun `whoever signs in gets new results at once`() = run {
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        val before = tests
        confirmed.signedIn(mapOf("NetflixId" to "a", "SecureNetflixId" to "b"), "Me")
        controller.accountChanged()
        see("tested again") { !it.testing && tests == before + 1 && it.account?.profile == "Me" }
        confirmed.signOut()
        controller.accountChanged()
        assertNull(see("signed out") { it.account == null }.account)
        assertEquals(before + 1, tests)
    }

    @Test
    fun `what members saw is used for the current connection`() = run {
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        confirmed.learn("198.51.100.1", false)
        confirmed.learn("198.51.100.2", true)
        controller.connectTo(servers[0])
        assertEquals(ORIGINALS, connected("one").connection!!.services["netflix"]!!.status)
        controller.disconnect()
        see("disconnected") { it.connection == null }
        controller.connectTo(servers[1])
        assertEquals(CONFIRMED, connected("two").connection!!.services["netflix"]!!.status)
        assertEquals(CONFIRMED, storage.results.getValue(servers[1].key).services["netflix"]!!.status)
    }

    @Test
    fun `what the account saw still counts if Netflix does not answer after connecting`() = run {
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        netflix = Found(ERROR)
        confirmed.learn("198.51.100.1", true)
        controller.connectTo(servers[0])
        assertEquals(Found(CONFIRMED, "JP"), connected("one").connection!!.services["netflix"])
        controller.disconnect()
        see("disconnected") { it.connection == null }
        controller.connectTo(servers[1]) // Nobody has seen anything there.
        assertEquals(ERROR, connected("two").connection!!.services["netflix"]!!.status)
    }

    @Test
    fun `a server that cannot be reached is no longer offered`() = run {
        silent += "two"
        refusing += "one"
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.chooseForMe()
        connected("three")
        controller.disconnect()
        val screen = see("disconnected") { it.connection == null }
        assertEquals(listOf("three", "four"), screen.choices.map { it.first.hostname })
        assertEquals(listOf(FULL_UP, OFFLINE), servers.take(2).map { storage.results.getValue(it.key).status })
    }

    @Test
    fun `settings are kept`() = run {
        controller.chooseTheme("dark")
        controller.chooseLanguage("ja")
        controller.checkWithAccount(99)
        controller.shareChecks(false)
        val now = controller.screen.value.settings
        assertEquals(now, storage.settings)
        assertEquals(listOf("dark", "ja", 15, false), listOf(now.theme, now.language, now.accountChecks, now.shareChecks))
    }

    @Test
    fun `turning the account off keeps it, and turning it on tests again`() = run {
        confirmed.signedIn(mapOf("NetflixId" to "pg%3DA", "SecureNetflixId" to "x"), "Ann")
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        controller.useAccount(false)
        assertFalse(controller.screen.value.testing)
        assertEquals("Ann", controller.screen.value.account?.profile)
        assertEquals(null, confirmed.usable)
        controller.useAccount(true)
        see("tested again") { tests == 2 && !it.testing }
        assertEquals("Ann", confirmed.usable?.profile)
    }

    @Test
    fun `another choice of profiles tests again, and the screen says which of them work`() = run {
        fun session(number: String) = mapOf("NetflixId" to "pg%3D$number", "SecureNetflixId" to "x")
        confirmed.signedIn(session("A"), "Ann", mapOf("A" to "Ann", "B" to "Bob"))
        confirmed.useProfiles(listOf("A", "B"), true) { _, number -> session(number) }
        started()
        see("tested") { it.choices.size >= 3 && !it.testing }
        assertEquals(emptyMap<String, Any>(), controller.screen.value.seen)
        controller.useProfiles(listOf("B", "A"), true) // The same ones.
        assertFalse(controller.screen.value.entering)
        val address = servers.first { it.hostname == "one" }.ip
        confirmed.learn(address, true, "B")
        controller.useProfiles(listOf("B"), false) // Its session is known, so Netflix is not asked.
        see("tested again") { tests == 2 && !it.testing && !it.entering && it.account?.names == listOf("Bob") }
        controller.useProfiles(listOf("A", "B"), true)
        val screen = see("both") { tests == 3 && !it.testing && it.account?.cycling == true && it.seen.isNotEmpty() }
        assertEquals(mapOf(address to listOf("Bob" to true, "Ann" to null)), screen.seen)
        assertTrue(screen.notOpened.isEmpty())
    }
}
