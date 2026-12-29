package com.yabaiinc.vpn

import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.finding.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

/** Uses the real servers: `gradlew :core:test -Plive --tests '*LiveTest*'` */
class LiveTest {
    private val storage = Storage(Files.createTempDirectory("live").toFile())

    /** With `NetflixId=...; SecureNetflixId=...` in NETFLIX_SESSION, five servers are checked with that account, too. */
    private val known = Confirmed(storage, "").apply { Netflix.session(System.getenv("NETFLIX_SESSION").orEmpty()).ifEmpty { null }?.let { signedIn(it, "") } }

    @Before
    fun onlyWhenAsked() = assumeTrue(System.getProperty("live") == "true")

    @Test
    fun `real servers are listed, tested and ranked`() = runBlocking {
        val lists = HashMap<String, List<Server>>()
        Sources(storage).collect { source, servers -> lists[source] = servers; println("$source: ${servers.size}") }
        for (code in listOf("JP", "FR")) {
            val servers = lists.values.flatten().distinctBy { it.key }.filter { it.code == code }
            val results = HashMap<String, TestResult>()
            val wanted = Services.wanted(Settings())
            val start = Tunnel.now()
            Tester(wanted, known, 5) { server, result -> results[server.key] = result }.run(servers)
            println("$code: ${servers.size} servers in ${(Tunnel.now() - start) / 1000.0} s: ${results.values.groupingBy { it.status }.eachCount()}")
            for (server in Judge.rank(servers, results, wanted).take(15)) results.getValue(server.key).let {
                println("  ${server.source} ${server.hostname} ${it.ping} ms, ${it.speed} Mbps, sees ${it.address} ${it.country}, " +
                    it.services.map { (key, found) -> "$key=${found.status}/${found.region}" })
            }
            assert(results.values.any { it.status == OK })
        }
    }
}
