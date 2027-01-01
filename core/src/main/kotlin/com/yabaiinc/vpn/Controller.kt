package com.yabaiinc.vpn

import com.yabaiinc.vpn.engine.Line
import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.Refused
import com.yabaiinc.vpn.engine.TunnelError
import com.yabaiinc.vpn.finding.Confirmed
import com.yabaiinc.vpn.finding.FULL
import com.yabaiinc.vpn.finding.FULL_UP
import com.yabaiinc.vpn.finding.Feed
import com.yabaiinc.vpn.finding.FeedError
import com.yabaiinc.vpn.finding.Found
import com.yabaiinc.vpn.finding.ERROR
import com.yabaiinc.vpn.finding.Judge
import com.yabaiinc.vpn.finding.MINUTE
import com.yabaiinc.vpn.finding.OFFLINE
import com.yabaiinc.vpn.finding.OK
import com.yabaiinc.vpn.finding.PublicAddress
import com.yabaiinc.vpn.finding.Server
import com.yabaiinc.vpn.finding.Service
import com.yabaiinc.vpn.finding.Services
import com.yabaiinc.vpn.finding.Settings
import com.yabaiinc.vpn.finding.Sources
import com.yabaiinc.vpn.finding.Storage
import com.yabaiinc.vpn.finding.TestResult
import com.yabaiinc.vpn.finding.Tester
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What only the phone itself can do. */
interface Device {
    /** The network outside the VPN, by any name that changes with it. Null while there is none. */
    val network: StateFlow<String?>

    /** Get ready to connect. False if Android does not allow it. */
    suspend fun begin(): Boolean

    /** Log in to a server. */
    suspend fun dial(profile: Profile): Line

    /** Send the phone's traffic through this connection, and no longer through an earlier one. */
    suspend fun carry(line: Line)

    /** The connection is over, and the phone's traffic takes its normal way. */
    fun end()

    /** Tell the user even if the app is not on the screen. */
    fun notify(event: Event)
}

enum class Event { CONNECTED, LOST, GIVEN_UP }

/** Everything the controller asks the internet. */
interface World {
    suspend fun collect(report: suspend (String, List<Server>) -> Unit): Boolean
    /** With [hurry], a few good servers are enough. */
    suspend fun test(servers: List<Server>, wanted: List<Service>, hurry: () -> Boolean, report: suspend (Server, TestResult) -> Unit)
    suspend fun address(seconds: Int, attempts: Int): PublicAddress?
    suspend fun ask(services: List<Service>): Map<String, Found>
}

class RealWorld(private val storage: Storage, private val confirmed: Confirmed) : World {
    private val sources = Sources(storage)
    override suspend fun collect(report: suspend (String, List<Server>) -> Unit) = sources.collect(report)
    override suspend fun test(servers: List<Server>, wanted: List<Service>, hurry: () -> Boolean, report: suspend (Server, TestResult) -> Unit) =
        coroutineScope {
            val list = launch { confirmed.fetch() } // The test looks at it again at its end.
            Tester(wanted, confirmed, storage.settings.accountChecks, storage.settings.firstProfileOnly, hurry, report).run(servers)
            list.cancel()
        }
    override suspend fun address(seconds: Int, attempts: Int) = PublicAddress.now(seconds, attempts)
    override suspend fun ask(services: List<Service>) = Services.askAll(services)
}

enum class Phase { CONNECTING, CONNECTED, RECONNECTING }

data class Connection(
    val server: Server,
    val phase: Phase,
    /** What websites see. */
    val address: PublicAddress? = null,
    /** Whether that has been asked, and whether it is not our own address. */
    val checked: Boolean = false,
    val verified: Boolean = false,
    val homeKnown: Boolean = false,
    val checkingServices: Boolean = false,
    val services: Map<String, Found> = emptyMap(),
    /** On the clock of System.nanoTime. */
    val since: Long = 0,
) {
    /** Where we are, as websites see it if that is known. */
    val country: String get() = address?.country?.takeIf { verified && it.isNotEmpty() } ?: server.code
    val problem: Boolean get() = phase == Phase.CONNECTED && checked && !verified
    val busy: Boolean get() = phase != Phase.CONNECTED || !checked || checkingServices
}

data class Country(val code: String, val name: String, val servers: Int)

/** Everything the screen shows. */
data class Screen(
    val settings: Settings,
    val loading: Boolean = true,
    val countries: List<Country> = emptyList(),
    /** Servers in the chosen country. */
    val here: Int = 0,
    /** Working servers, best first. Only a few during a test, while the order still changes. */
    val choices: List<Pair<Server, TestResult>> = emptyList(),
    /** Servers used or marked before, and whether each is a favourite. */
    val known: List<Pair<Server, Boolean>> = emptyList(),
    val testing: Boolean = false,
    val choosing: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val good: Int = 0,
    val attempted: Boolean = false,
    /** The best servers are being checked with the user's account. */
    val checking: Boolean = false,
    val account: Confirmed.Account? = null,
    /** It may not be asked about more servers today. */
    val limited: Boolean = false,
    /** With profile cycling: by address, which profiles work there. */
    val seen: Map<String, List<Pair<String, Boolean?>>> = emptyMap(),
    /** Netflix is asked to open the chosen profiles. */
    val entering: Boolean = false,
    /** Those that it did not open. */
    val notOpened: List<String> = emptyList(),
    val problem: String = "",
    val connection: Connection? = null,
)

/**
 * Decides what happens: which servers there are, testing them, choosing among them, and staying
 * connected. All of it runs on the thread of [scope].
 */
class Controller(
    private val storage: Storage,
    private val device: Device,
    private val scope: CoroutineScope,
    val confirmed: Confirmed = Confirmed(storage),
    private val world: World = RealWorld(storage, confirmed),
) {
    private val shown = MutableStateFlow(Screen(storage.settings))
    val screen: StateFlow<Screen> get() = shown

    private var lists = mapOf<String, List<Server>>()
    private var servers = listOf<Server>()
    private var loading = true
    private var loadedAt = 0L
    private var problem = ""

    private var testJob: Job? = null
    private var testing = listOf<Server>()
    private val tested = HashSet<String>()
    private val attempted = HashSet<String>()
    @Volatile private var choosing = false // The test looks at it, too.
    private var testAgain = false
    private var late = false // Servers were added while others were tested.
    private var soon: Job? = null
    private var tickedJob: Job? = null
    private var entering = false
    private var notOpened = emptyList<String>()

    private var connecting: Job? = null
    private var connection: Connection? = null
    private var home: PublicAddress? = null
    private var homeSince = 0L

    // -- what is known ------------------------------------------------------

    private val settings get() = storage.settings
    private val wanted get() = Services.wanted(settings)

    private fun inCountry(code: String = settings.country) = servers.filter { it.code == code }

    /** Recent results that say everything the user wants to know. */
    private fun fresh(): Map<String, TestResult> {
        val wanted = wanted
        val results = storage.results
        return servers.mapNotNull { server ->
            results[server.key]?.takeIf { it.fresh && Judge.answersAll(server, it, wanted) }?.let { server.key to it }
        }.toMap()
    }

    private fun countGood(fresh: Map<String, TestResult>): Int {
        val wanted = wanted
        return inCountry().count { server -> fresh[server.key]?.let { it.status == OK && Judge.missing(server, it, wanted) == 0 } == true }
    }

    private fun refresh() {
        soon?.cancel()
        soon = null
        val fresh = fresh()
        val here = inCountry()
        val byKey = servers.associateBy { it.key }
        val choices = Judge.rank(here, fresh, wanted).take(if (testJob != null) CHOICES else MOST_CHOICES).map { it to fresh.getValue(it.key) }
        shown.value = Screen(
            settings = settings,
            loading = loading,
            countries = servers.filter { it.code.isNotEmpty() }.groupBy { it.code }
                .map { (code, list) -> Country(code, list.maxOf { it.country }, list.size) }
                .sortedWith(compareBy({ -it.servers }, { it.code })),
            here = here.size,
            choices = choices,
            known = (listOf(settings.lastServer) + settings.favourites).distinct().mapNotNull { byKey[it] }
                .take(KNOWN).map { it to (it.key in settings.favourites) },
            testing = testJob != null,
            choosing = choosing,
            done = tested.size,
            total = maxOf(1, testing.size),
            good = countGood(fresh),
            attempted = here.any { it.key in attempted },
            checking = confirmed.checking,
            account = confirmed.account,
            limited = confirmed.usable != null && confirmed.leftToday(settings.accountChecks) == 0,
            seen = (choices.map { it.second.address } + connection?.takeIf { it.verified }?.address?.ip.orEmpty()).distinct()
                .associateWith(confirmed::seenBy).filterValues { it.isNotEmpty() },
            entering = entering,
            notOpened = notOpened,
            problem = problem,
            connection = connection,
        )
    }

    /** Results arrive in quick succession, and need not all be drawn. */
    private fun refreshSoon() {
        if (soon == null) soon = scope.launch {
            delay(150)
            soon = null
            refresh()
        }
    }

    // -- the server list ----------------------------------------------------

    /** Begin with the remembered list, and fetch a new one meanwhile. */
    fun start() {
        scope.launch {
            val remembered = withContext(Dispatchers.Default) {
                storage.loadListed().ifEmpty { null }?.let { try { Feed.parse(it) } catch (_: FeedError) { null } }
            }
            if (remembered != null) listed(Feed.SOURCE, remembered)
            loading = false
            load()
        }
        scope.launch { // So that "Choose for me" can avoid this country.
            val found = world.address(8, 1)
            if (connecting == null && home == null) learnHome(found)
        }
        scope.launch { // The phone may have been offline at first.
            while (true) {
                device.network.first { it != null }
                if (servers.isEmpty()) load()
                device.network.first { it == null }
            }
        }
    }

    /** The user opens the app, rather than coming back to it: nothing is chosen or tested before they say so. */
    fun opened() {
        if (connecting != null || choosing || settings.country.isEmpty()) return
        abandonTest() // Of the country from the last time.
        chooseCountry("")
    }

    /** The user has come back to the app. */
    fun resumed() {
        if (loadedAt != 0L && now() - loadedAt > 30 * MINUTE) load()
    }

    fun load() {
        if (loading || connecting != null) return
        loading = true
        refresh()
        scope.launch {
            val answered = withContext(Dispatchers.Default) {
                world.collect { source, found -> withContext(scope.coroutineContext) { listed(source, found) } }
            }
            loading = false
            if (answered) loadedAt = now()
            refresh()
        }
    }

    private fun listed(source: String, found: List<Server>) {
        lists = lists + (source to found)
        servers = listOf(Feed.SOURCE, Sources.BOOK, Sources.RISEUP).flatMap { lists[it].orEmpty() }.distinctBy { it.key }
        late = testJob != null
        refresh()
        autoTest()
    }

    // -- the user's wishes --------------------------------------------------

    fun acceptNotice() = change { it.copy(noticeAccepted = true) }

    fun chooseCountry(code: String) {
        change { it.copy(country = code) }
        problem = ""
        choosing = false
        testAnew()
    }

    fun tickService(key: String, on: Boolean) {
        change { it.copy(services = if (on) (it.services + key).distinct() else it.services - key) }
        problem = ""
        if (on) { // Servers already tested may not have been asked about this one.
            attempted.clear()
            choosing = false
            tickedJob?.cancel()
            tickedJob = scope.launch {
                delay(900) // The user may tick several.
                testAnew()
            }
        }
        refresh()
    }

    /** Which services can be ticked on the screen. A new one is ticked at once. */
    fun offerServices(keys: List<String>) {
        val added = keys - settings.offered.toSet()
        change { it.copy(offered = Services.ALL.keys.filter(keys::contains), services = (it.services.filter(keys::contains) + added).distinct()) }
        if (added.isNotEmpty()) {
            attempted.clear()
            testAnew()
        }
        refresh()
    }

    fun star(server: Server) = change {
        it.copy(favourites = if (server.key in it.favourites) it.favourites - server.key else it.favourites + server.key)
    }

    fun chooseLanguage(code: String) = change { it.copy(language = code) }

    fun chooseTheme(name: String) = change { it.copy(theme = name) }

    fun checkWithAccount(servers: Int) = change { it.copy(accountChecks = servers.coerceIn(Settings.ACCOUNT_CHECKS)) }

    fun shareChecks(on: Boolean) = change { it.copy(shareChecks = on) }

    fun stopAtFirstProfile(on: Boolean) = change { it.copy(firstProfileOnly = on) }

    fun lookForUpdates(on: Boolean) = change { it.copy(checkUpdates = on) }

    /** Whether the account is used at all. */
    fun useAccount(on: Boolean) {
        change { it.copy(useAccount = on) }
        accountChanged()
    }

    fun askOnConnect(on: Boolean) = change { it.copy(accountOnConnect = on) }

    /** Check with these profiles from now on. Nothing happens if they are the same as before. */
    fun useProfiles(chosen: List<String>, cycling: Boolean) {
        val account = confirmed.usable ?: return
        if (entering || chosen.isEmpty() || cycling == account.cycling && chosen.toSet() == account.asked.toSet()) return
        entering = true
        refresh()
        scope.launch {
            val (changed, missing) = try {
                withContext(Dispatchers.IO) { confirmed.useProfiles(chosen, cycling) }
            } finally {
                entering = false
            }
            notOpened = missing
            if (changed) accountChanged() else refresh()
        }
    }

    /** The user has read which profiles could not be opened. */
    fun noticedProfiles() {
        notOpened = emptyList()
        refresh()
    }

    /** False if Netflix did not say. */
    suspend fun refreshProfiles(): Boolean = withContext(Dispatchers.IO) { confirmed.refreshProfiles() }.also { refresh() }

    /** The user has signed in or out, or has chosen other profiles. */
    fun accountChanged() {
        refresh()
        if (confirmed.usable == null) return
        if (connection != null) checkServices()
        else {
            abandonTest()
            testAgain() // Also those with a recent result, as it lacks what the account sees.
        }
    }

    private fun change(how: (Settings) -> Settings) {
        storage.settings = how(settings)
        refresh()
    }

    // -- testing ------------------------------------------------------------

    /** Start over because something else is now wanted. */
    private fun testAnew() {
        val running = testJob
        if (running != null) {
            testAgain = true
            running.cancel()
        } else autoTest()
        refresh()
    }

    /** Test the chosen country, unless good answers are already known. */
    private fun autoTest() {
        if (testJob != null || connecting != null) return
        val fresh = fresh()
        val new = inCountry().filter { it.key !in fresh && it.key !in attempted }
        if (countGood(fresh) < CHOICES) test(new)
    }

    fun testAgain() = test(inCountry())

    fun stopTest() {
        choosing = false
        testJob?.cancel()
        refresh()
    }

    private fun test(some: List<Server>) {
        if (testJob != null || connecting != null || some.isEmpty()) return
        problem = ""
        tickedJob?.cancel() // This test already asks for what was just ticked.
        // Those that worked before first, because not all can be tested at the same moment.
        testing = some.sortedBy { when (storage.results[it.key]?.status) { OK -> 0; null, FULL_UP -> 1; else -> 2 } }
        tested.clear()
        attempted += some.map { it.key }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val mine = testJob
            try {
                world.test(testing, wanted, { choosing }) { server, result ->
                    withContext(scope.coroutineContext) {
                        if (testJob === mine) {
                            storage.results += server.key to result
                            tested += server.key
                            refreshSoon()
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) { // What was found until then is still of use.
            }
        }
        testJob = job
        job.invokeOnCompletion { cause -> scope.launch { if (testJob === job) testEnded(cause != null) } }
        job.start()
        refresh()
    }

    private fun testEnded(cancelled: Boolean) {
        testJob = null
        saveResults()
        val wasLate = late
        late = false
        if (testAgain) {
            testAgain = false
            autoTest()
        } else if (choosing) {
            choosing = false
            if (!cancelled) connectBest(chooseFrom())
        } else if (wasLate && !cancelled) autoTest()
        refresh()
    }

    /** Stop listening to a test at once, because the network is about to change. */
    private fun abandonTest() {
        choosing = false
        testAgain = false
        tickedJob?.cancel()
        val running = testJob ?: return
        testJob = null
        running.cancel()
        saveResults()
    }

    private fun saveResults() {
        scope.launch(Dispatchers.IO + NonCancellable) {
            storage.saveResults()
            confirmed.finish(settings.shareChecks)
        }
    }

    // -- choosing for the user ----------------------------------------------

    private fun chooseFrom(): List<Server> {
        if (settings.country.isNotEmpty()) return inCountry()
        // With no country chosen, anywhere but home is worth showing.
        val away = servers.filter { it.code != home?.country }
        // Wanted services that exist only in some countries narrow that down.
        val wanted = wanted
        val most = away.maxOfOrNull { server -> wanted.count { it.offeredIn(server.code) } }
        return away.filter { server -> wanted.count { it.offeredIn(server.code) } == most }
    }

    /** Choose and connect without asking anything else. */
    fun chooseForMe() {
        if (connecting != null || choosing) return
        val from = chooseFrom()
        problem = ""
        if (testJob != null) choosing = true // The running test will end with a connection.
        else if (from.isEmpty() || Judge.rank(from, fresh(), wanted).isNotEmpty()) connectBest(from)
        else {
            choosing = true
            test(from)
        }
        refresh()
    }

    private fun connectBest(from: List<Server>) {
        val best = Judge.rank(from, fresh(), wanted)
        if (best.isNotEmpty()) startConnection(best.take(ATTEMPTS))
        else problem = "No working server was found. Try again soon, or choose another country."
    }

    // -- connecting ---------------------------------------------------------

    /** Connect to exactly this server, as the user asked. */
    fun connectTo(server: Server) {
        if (connecting == null) startConnection(listOf(server))
    }

    /** To the last server if it is still listed, and otherwise to the best one. */
    fun connectAgain() {
        if (connecting != null) return
        val last = servers.firstOrNull { it.key == settings.lastServer } ?: return chooseForMe()
        startConnection((listOf(last) + others(last)).take(ATTEMPTS))
    }

    /** What always-on VPN asks for, perhaps before any server is known. */
    fun connectWhenReady() {
        scope.launch {
            withTimeoutOrNull(MINUTE) { shown.first { it.countries.isNotEmpty() } }
            connectAgain()
        }
    }

    fun disconnect() {
        connecting?.cancel()
    }

    private fun others(server: Server) =
        Judge.rank(inCountry(server.code).filter { it.key != server.key }, storage.results, wanted)

    private fun learnHome(address: PublicAddress?) {
        if (address != null) {
            home = address
            homeSince = now()
        }
    }

    private fun startConnection(some: List<Server>) {
        abandonTest()
        problem = ""
        connection = Connection(some[0], Phase.CONNECTING)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            if (device.begin()) keepConnected(some)
            else problem = "Android did not allow the VPN connection."
        }
        connecting = job
        job.invokeOnCompletion {
            scope.launch {
                connecting = null
                connection = null
                device.end()
                refresh()
            }
        }
        job.start()
        refresh()
    }

    private class Silent : TunnelError("No internet through this server. Try another.")
    private class Moved : TunnelError("") // To another network. Never shown.

    private suspend fun keepConnected(first: List<Server>) {
        var queue = first
        var lost = false
        while (true) {
            val server = queue[0]
            val rest = queue.drop(1)
            try {
                use(server, rest.isNotEmpty(), lost)
            } catch (error: TunnelError) {
                val worked = connection?.checked == true
                if (!worked && error !is Moved && device.network.value != null) failed(server, error)
                if (worked || error is Moved) {
                    lost = true
                    homeSince = 0 // Perhaps the phone is on another network now.
                    if (worked) device.notify(Event.LOST)
                    // The lost one comes last: it is often gone, but perhaps only we were offline.
                    val best = others(server).take(ATTEMPTS - 1)
                    queue = if (error is Moved) listOf(server) + best else best + server
                    delay(500)
                } else if (rest.isEmpty()) {
                    problem = if (error is Refused) {
                        if (server.profile.needsLogin) "The server did not accept the user name or password."
                        else error.message.orEmpty()
                    } else if (lost) LOST else error.message.orEmpty()
                    if (lost) device.notify(Event.GIVEN_UP)
                    return
                } else queue = rest
            }
        }
    }

    /** What a test said about this server is no longer true, so it should not be offered again. */
    private fun failed(server: Server, error: TunnelError) {
        val result = storage.results[server.key] ?: return
        storage.results += server.key to result.copy(status = if (error is Refused) FULL_UP else OFFLINE)
        saveResults()
    }

    private suspend fun use(server: Server, moreWait: Boolean, lost: Boolean): Nothing {
        connection = Connection(server, if (lost) Phase.RECONNECTING else Phase.CONNECTING)
        refresh()
        val network = if (lost) device.network.first { it != null } else device.network.value
        // Learn the normal address first, to prove later that it changed.
        if (!lost && (home == null || now() - homeSince > 5 * MINUTE)) learnHome(world.address(4, 1))
        val line = withTimeoutOrNull((if (moreWait) QUICK else PATIENT) * 1000L) { dial(server, moreWait) }
            ?: throw TunnelError("The server did not respond.")
        try {
            device.carry(line)
            connection = Connection(server, Phase.CONNECTED, homeKnown = home != null, since = System.nanoTime())
            refresh()
            coroutineScope {
                launch { check(server, moreWait) }
                launch {
                    device.network.first { it != null && it != network }
                    throw Moved()
                }
                line.stay()
            }
        } finally {
            line.close()
        }
    }

    private suspend fun dial(server: Server, moreWait: Boolean): Line {
        // With other good servers waiting, do not queue for long at a full one. Asking again does
        // not help if the login is wrong.
        var refusals = if (server.profile.needsLogin) 1 else if (moreWait) 3 else 40
        var failures = 3
        while (true) {
            try {
                return device.dial(server.profile)
            } catch (error: Refused) {
                if (--refusals == 0) throw error
            } catch (error: TunnelError) {
                if (--failures == 0) throw error
            }
            delay(1000)
        }
    }

    /** Confirm that websites really see the VPN's address. */
    private suspend fun check(server: Server, moreWait: Boolean) {
        var address = world.address(if (moreWait) 5 else 8, 2)
        if (address == null && moreWait) throw Silent() // It let us in, but nothing comes through.
        while (address == null) { // Some only need a while, so that is not the last word.
            connection = connection?.copy(checked = true)
            refresh()
            delay(10_000)
            address = world.address(8, 2)
        }
        val own = home
        // If our own address is unknown, the server's may be known.
        val verified = if (own != null) address.ip != own.ip
            else address.ip in listOf(server.ip, storage.results[server.key]?.address)
        connection = connection?.copy(address = address, checked = true, verified = verified)
        refresh()
        if (!verified) return
        if (settings.lastServer != server.key) change { it.copy(lastServer = server.key) }
        device.notify(Event.CONNECTED)
        askServices(server)
    }

    /** Ask over the real connection, as a browser would. */
    fun checkServices() {
        val server = connection?.takeIf { it.verified && !it.checkingServices }?.server ?: return
        scope.launch { askServices(server) }
    }

    private suspend fun askServices(server: Server) {
        val asked = wanted.filter { it.offeredIn(server.code) }
        if (asked.isEmpty()) return
        connection = connection?.copy(checkingServices = true)
        refresh()
        var found = world.ask(asked)
        found[Services.NETFLIX.key]?.let { answer ->
            val address = connection?.address?.ip.orEmpty()
            val netflix = if (answer.status == ERROR) beforeConnecting(server, address) ?: answer else answer
            val status = confirmed.overConnection(address, netflix.status) {
                connection?.run { this.server.key == server.key && phase == Phase.CONNECTED } == true
            }
            found = found + (Services.NETFLIX.key to netflix.copy(status = status))
        }
        val now = connection ?: return
        if (now.server.key != server.key || !now.verified) return
        connection = now.copy(checkingServices = false, services = found)
        storage.results[server.key]?.let { result ->
            storage.results += server.key to result.copy(services = result.services + found.filterValues { it.status != ERROR })
            saveResults()
        }
        refresh()
    }

    /** That Netflix does not answer now takes nothing from what a member has seen at this [address]. */
    private fun beforeConnecting(server: Server, address: String): Found? {
        val region = storage.results[server.key]?.takeIf { it.address == address }?.services?.get(Services.NETFLIX.key)?.region.orEmpty()
        return if (region.isEmpty() || confirmed.look(address) == null) null else Found(FULL, region)
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        const val CHOICES = 3
        private const val MOST_CHOICES = 60
        const val LOST = "The VPN connection was lost. Your traffic is no longer going through the VPN."
        private const val KNOWN = 4
        private const val ATTEMPTS = 4
        private const val QUICK = 20 // Seconds, while other good servers are waiting.
        private const val PATIENT = 40
    }
}
