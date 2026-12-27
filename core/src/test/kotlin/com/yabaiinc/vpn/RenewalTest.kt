package com.yabaiinc.vpn

import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.engine.getShort
import com.yabaiinc.vpn.engine.putShort
import com.yabaiinc.vpn.finding.Services
import com.yabaiinc.vpn.finding.Settings
import com.yabaiinc.vpn.finding.Sources
import com.yabaiinc.vpn.finding.Server
import com.yabaiinc.vpn.finding.Storage
import com.yabaiinc.vpn.finding.TestResult
import com.yabaiinc.vpn.finding.Judge
import com.yabaiinc.vpn.finding.Tester
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Collections

/**
 * Keys are renewed about once an hour, and nothing may be lost then. This tries it every few seconds:
 * with OpenVPN's own server (tools/openvpn_server.py) and with a real one of VPN Gate.
 */
class RenewalTest {
    /** Pings [target] through the tunnel, and returns how many of how many pings were answered. */
    private suspend fun ping(profile: Profile, target: String, seconds: Int, renewAfter: Long): Pair<Int, Int> = coroutineScope {
        val answered = Collections.synchronizedSet(HashSet<Int>())
        val tunnel = Tunnel(profile, renewAfter = renewAfter)
        tunnel.open()
        tunnel.sink = { if (it[9].toInt() == 1 && it[20].toInt() == 0) answered += it.getShort(26) }
        val end = async { runCatching { tunnel.stay() }.exceptionOrNull() }
        val count = seconds * 10
        for (number in 1..count) {
            val packet = ByteArray(84)
            packet[0] = 0x45; packet.putShort(2, 84); packet[8] = 64; packet[9] = 1
            Tunnel.ipv4(tunnel.address).copyInto(packet, 12); Tunnel.ipv4(target).copyInto(packet, 16)
            packet.putShort(10, Tunnel.checksum(packet.copyOf(20)))
            packet[20] = 8; packet.putShort(26, number)
            packet.putShort(22, Tunnel.checksum(packet.copyOfRange(20, 84)))
            tunnel.send(packet, 84)
            delay(100)
            check(!end.isCompleted) { "ended after $number pings: ${tunnel.error}" }
        }
        delay(1500)
        end.cancel()
        tunnel.close()
        answered.size to count
    }

    @Test
    fun `keys are renewed without losing anything`() = runBlocking {
        val authority = System.getProperty("vpnca").orEmpty()
        assumeTrue(authority.isNotEmpty())
        // The first server asks for new keys itself, and the second never does.
        val runs = listOf(Triple(11951, "AES-256-GCM", 3600L), Triple(11952, "AES-128-CBC", 7L)).map { (port, cipher, renewAfter) ->
            async {
                val profile = Profile.parse("remote 127.0.0.1 $port tcp\ncipher $cipher\nauth SHA1\nauth-user-pass\n<ca>\n${File(authority).readText().trim()}\n</ca>\n", true)
                    .withLogin("me", "secret")
                ping(profile, "10.8.0.1", 40, renewAfter).also { println("$cipher: ${it.first} of ${it.second} answered") }
            }
        }
        for (run in runs) run.await().let { (answered, sent) -> assertTrue("$answered of $sent", answered >= sent - 1) }
    }

    @Test
    fun `a server of VPN Gate accepts new keys`() = runBlocking {
        assumeTrue(System.getProperty("live") == "true")
        val lists = ArrayList<Server>()
        Sources(Storage(Files.createTempDirectory("live").toFile())).collect { source, servers -> if (source == "vpngate") lists += servers }
        val results = HashMap<String, TestResult>()
        val servers = lists.distinctBy { it.key }.filter { it.code == "JP" }.take(40)
        Tester(Services.wanted(Settings())) { server, result -> results[server.key] = result }.run(servers)
        val seen = Judge.rank(servers, results, emptyList()).take(4).map { server ->
            async { runCatching { ping(server.profile, "1.1.1.1", 30, 7) }.also { println("${server.hostname} tcp=${server.profile.tcp}: $it") }.getOrNull() }
        }.map { it.await() }
        assertTrue("$seen", seen.any { it != null && it.first > it.second * 0.95 })
    }
}
