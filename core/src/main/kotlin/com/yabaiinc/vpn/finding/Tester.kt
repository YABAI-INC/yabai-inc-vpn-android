package com.yabaiinc.vpn.finding

import com.yabaiinc.vpn.engine.Refused
import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.engine.TunnelError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.Collections
import kotlin.math.roundToInt

/** How servers are judged. */
object Judge {
    /** Above this many users, servers often have no place left. */
    const val CROWDED = 85

    /** Seconds. A very fast server with two services beats a very slow one with three. */
    private const val MISSING_COST = 4

    fun worksWith(server: Server, result: TestResult?, service: Service) =
        result?.status == OK && Services.works(service, result.services[service.key], server.code)

    /** How many of the wanted services were tested and do not work. */
    fun missing(server: Server, result: TestResult, wanted: List<Service>) =
        wanted.count { it.key in result.services && !worksWith(server, result, it) }

    /** Whether nothing more has to be tested to judge a server by these services. */
    fun answersAll(server: Server, result: TestResult, wanted: List<Service>) =
        result.status != OK || wanted.all { !it.offeredIn(server.code) || it.key in result.services }

    /**
     * Roughly how many seconds a page with video takes to start. That needs several round trips and
     * about 2 MB, so it weighs up both a quick answer and real bandwidth.
     */
    fun waitingTime(server: Server, result: TestResult): Double {
        val speed = result.speed.takeIf { it > 0 } ?: 5.0 // Megabits per second; a cautious guess.
        return 8 * (result.ping ?: 1000) / 1000.0 + 16 / speed + if (server.sessions > CROWDED) 1 else 0
    }

    /** Working servers, best first. Each missing service weighs as much as a slow line. */
    fun rank(servers: List<Server>, results: Map<String, TestResult>, wanted: List<Service>): List<Server> =
        servers.filter { results[it.key]?.status == OK }.sortedBy { server ->
            val result = results.getValue(server.key)
            waitingTime(server, result) + MISSING_COST * missing(server, result, wanted)
        }
}

/**
 * Tests many servers at once.
 *
 * Each server is really used: the app logs in, opens web pages from the server's country and, for
 * promising servers, measures how fast data arrives. The phone's own connection is not touched. To stop,
 * cancel [run].
 */
class Tester(
    private val wanted: List<Service>,
    /** Twice if the speed follows later. Called on one thread at a time. */
    private val report: suspend (Server, TestResult) -> Unit,
) {
    private val desk = Dispatchers.Default.limitedParallelism(1) // Everything shared is touched only here.
    private val places = Semaphore(PARALLEL)
    private val results = HashMap<String, TestResult>()
    private val open = HashMap<String, Pair<Server, Tunnel>>() // Kept for a speed test.
    private val clips: MutableMap<String, String> = Collections.synchronizedMap(HashMap())
    private var settling = true

    /**
     * First uses every server, then times the promising ones. The speed tests wait until the first part
     * has settled. Otherwise they would crowd out the other tests and make good servers look slow.
     */
    suspend fun run(servers: List<Server>) = withContext(desk) {
        try {
            coroutineScope {
                val news = Channel<Unit>(Channel.CONFLATED)
                var done = 0
                val tests = servers.map { server ->
                    launch {
                        places.withPermit { one(server) }
                        done++
                        news.trySend(Unit)
                    }
                }
                // Servers that take much longer than the rest are never the best ones.
                val rounds = (servers.size.toDouble() / PARALLEL).coerceIn(1.0, MOST_ROUNDS)
                val enough = Tunnel.now() + (SETTLED * rounds).toLong()
                while (done < servers.size) {
                    // Without a single good server, the slow ones are worth waiting for.
                    val left = enough - Tunnel.now()
                    if (results.values.none { it.status == OK }) news.receive()
                    else if (left <= 0) break
                    else withTimeoutOrNull(left) { news.receive() }
                    if (open.values.count { (server, _) -> Judge.missing(server, results.getValue(server.key), wanted) == 0 } >= PROMISING) break
                }
                settling = false
                tests.forEach { it.cancel() } // The rest would only slow down the measurements.
                timeTheBest()
            }
        } finally {
            open.values.forEach { it.second.close() }
        }
    }

    private suspend fun timeTheBest() = coroutineScope {
        val queue = ArrayDeque(Judge.rank(open.values.map { it.first }, results, wanted).take(TIMED))
        var fast = 0
        val found = CompletableDeferred<Unit>()
        val workers = List(TIMED_AT_ONCE) {
            launch {
                while (true) {
                    val server = queue.removeFirstOrNull() ?: break
                    val tunnel = open.getValue(server.key).second
                    val speed = withContext(tunnel.loop) { measure(tunnel, clips[server.key].orEmpty()) }
                    tunnel.close()
                    if (speed == 0.0) continue
                    val result = results.getValue(server.key).copy(speed = speed)
                    results[server.key] = result
                    report(server, result)
                    if (speed >= FAST && ++fast >= WANTED) found.complete(Unit)
                }
            }
        }
        val everything = launch { workers.joinAll(); found.complete(Unit) }
        found.await()
        workers.forEach { it.cancel() }
        everything.cancel()
    }

    private suspend fun one(server: Server) {
        val result = use(server)
        results[server.key] = result
        report(server, result)
    }

    private suspend fun use(server: Server): TestResult {
        var result = TestResult(time = System.currentTimeMillis(), status = OFFLINE)
        val deadline = Tunnel.now() + SECONDS * 1000
        repeat(1 + RETRIES) { attempt ->
            var ping: Double? = null
            val tunnel = Tunnel(server.profile, onAnswer = { ping = minOf(it, ping ?: it) })
            var keep = false
            try {
                val inside = try {
                    withTimeoutOrNull(maxOf(100, deadline - Tunnel.now())) { tunnel.open(); true } ?: false
                } catch (_: Refused) {
                    null
                } catch (_: TunnelError) {
                    false
                }
                ping?.let { result = result.copy(ping = minOf(it.roundToInt(), result.ping ?: Int.MAX_VALUE).coerceAtLeast(1)) }
                if (inside == null) {
                    if (server.profile.needsLogin) return result.copy(status = REFUSED) // It is the login that is wrong.
                    result = result.copy(status = FULL_UP) // A place often frees up at once.
                    if (deadline - Tunnel.now() < 1000) return result
                    delay(300L + 200 * attempt)
                    return@repeat
                }
                if (!inside) {
                    // It answered, but never let us in.
                    return if (result.ping != null && result.status == OFFLINE) result.copy(status = BROKEN) else result
                }
                result = withContext(tunnel.loop) { lookAround(server, result, tunnel, deadline) }
                if (result.status == OK && settling) {
                    results[server.key] = result
                    open[server.key] = server to tunnel
                    keep = true
                }
                return result
            } finally {
                if (!keep) tunnel.close()
            }
        }
        return result
    }

    private suspend fun lookAround(server: Server, before: TestResult, tunnel: Tunnel, deadline: Long): TestResult {
        val asked = wanted.filter { it.offeredIn(server.code) }
        val answers = HashMap<String, Found>()
        var seen: PublicAddress? = null
        try {
            withTimeoutOrNull(maxOf(3000, deadline - Tunnel.now())) {
                launch { seen = where(tunnel) }
                for (service in asked) launch {
                    answers[service.key] = if (service === Services.NETFLIX) {
                        Netflix.checkThrough(tunnel, server.code).also { clips[server.key] = it.clip }.found
                    } else Services.askThrough(tunnel, service)
                }
            }
        } catch (_: TunnelError) {
        }
        // Being let in is not enough: some servers then carry no traffic.
        val online = seen != null || answers.values.any { it.status != ERROR }
        return before.copy(status = if (online) OK else BROKEN, address = seen?.ip.orEmpty(), country = seen?.country.orEmpty(),
            services = asked.associate { it.key to (answers[it.key] ?: Found(ERROR)) })
    }

    private suspend fun where(tunnel: Tunnel): PublicAddress? {
        repeat(2) {
            try {
                val connection = tunnel.openWebsite(PublicAddress.HOST)
                val page = try { connection.get(PublicAddress.PATH) } finally { connection.close() }
                if (page.status == 200) PublicAddress.parse(page.text)?.let { return it }
            } catch (_: TunnelError) {
            }
        }
        return null
    }

    companion object {
        private const val PARALLEL = 64
        private const val SECONDS = 8
        private const val RETRIES = 4
        private const val SETTLED = 4500 // By then, every server worth choosing has been checked.
        private const val MOST_ROUNDS = 1.4 // Enough to offer three good ones; nobody waits for all.
        private const val PROMISING = 10 // With this many good ones there is no need to wait for more.
        private const val TIMED = 9
        private const val TIMED_AT_ONCE = 3 // More would compete for the user's own bandwidth.
        private const val WANTED = 3
        private const val FAST = 10 // Look for three servers with at least 10 megabits per second.

        // Used if Netflix offered no clip. It refuses larger sizes and frequent use.
        private const val SPEED_URL = "https://speed.cloudflare.com/__down?bytes=10000000"
        private const val MILLIS = 2000
        private const val IGNORED = 800 // Downloads start slowly and accelerate.
        private const val STREAMS = 3

        /** Megabits per second that really arrive through a server. 0 if unknown. Only on its loop. */
        suspend fun measure(tunnel: Tunnel, clip: String): Double {
            for (url in listOf(clip, SPEED_URL)) {
                if (url.isEmpty()) continue
                try {
                    val speed = download(tunnel, URI(url))
                    if (speed > 0) return speed
                } catch (_: TunnelError) {
                } catch (_: java.net.URISyntaxException) {
                }
            }
            return 0.0
        }

        private suspend fun download(tunnel: Tunnel, url: URI): Double {
            val marks = ArrayList<Pair<Long, Long>>()
            var total = 0L
            var refused = false
            val connections = withTimeoutOrNull(4000) {
                coroutineScope { List(STREAMS) { async { tunnel.openWebsite(url.host) } }.awaitAll() }
            } ?: return 0.0
            try {
                withTimeoutOrNull(MILLIS + 1000L) {
                    val first = CompletableDeferred<Unit>()
                    val downloads = connections.map { connection ->
                        launch {
                            var seen = 0
                            try {
                                val page = connection.get(url.rawPath + url.rawQuery?.let { "?$it" }.orEmpty()) { body ->
                                    total += body.size - seen
                                    seen = body.size
                                    marks += Tunnel.now() to total
                                    val elapsed = marks.last().first - marks[0].first
                                    // By the second mark even a distant server has sped up, if it can.
                                    elapsed > MILLIS || elapsed > 1300 && total < 250_000
                                }
                                if (page.status != 200) refused = true
                            } catch (_: TunnelError) {
                            }
                            first.complete(Unit)
                        }
                    }
                    first.await()
                    downloads.forEach { it.cancel() }
                }
            } finally {
                connections.forEach { it.close() }
            }
            if (refused || marks.size < 4) return 0.0
            val (end, size) = marks.last()
            var (start, before) = marks.firstOrNull { it.first >= marks[0].first + IGNORED } ?: marks[0]
            if (end - start < 200) marks[0].let { start = it.first; before = it.second } // A very fast server finished early.
            return maxOf(0.1, (size - before) * 8 / maxOf(50.0, (end - start).toDouble()) / 1000)
        }
    }
}
