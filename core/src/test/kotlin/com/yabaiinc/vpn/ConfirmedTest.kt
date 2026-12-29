package com.yabaiinc.vpn

import com.sun.net.httpserver.HttpServer
import com.yabaiinc.vpn.finding.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/** Checks with the user's own account, and what is remembered and shared of them. */
class ConfirmedTest {
    private val cookies = mapOf("NetflixId" to "secret-one", "SecureNetflixId" to "secret-two")
    private val folder = Files.createTempDirectory("confirmed").toFile()

    /** Only turns it around, but nothing can be read in the file. */
    private object Turned : Vault {
        override fun lock(open: ByteArray) = open.reversedArray()
        override fun unlock(locked: ByteArray) = locked.reversedArray()
    }

    private val storage = Storage(folder, Turned)
    private val here = "198.51.100.7"
    private var answer = """{"checks": []}"""
    private var status = 200
    private val posts = CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/v1/checks") { exchange ->
            if (exchange.requestMethod == "POST") posts += exchange.requestBody.readBytes().decodeToString()
            val body = answer.toByteArray()
            exchange.sendResponseHeaders(status, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        start()
    }
    private val list = "http://127.0.0.1:${server.address.port}"
    private val known = Confirmed(storage, list)

    @After
    fun stop() = server.stop(0)

    // -- the question itself ------------------------------------------------

    @Test
    fun `answers to a member are understood`() {
        val yes = """{"version": "1", "video": {"id": 1}}"""
        val no = """{"name": "PathBoundError", "message": "x"}"""
        for ((status, body, sees) in listOf(Triple(200, yes, true), Triple(200, no, false), Triple(200, "{}", null), Triple(200, "<html>", null),
            Triple(200, """{"video": null}""", null), Triple(200, "[]", null), Triple(500, yes, null), Triple(302, "", null))) {
            assertEquals("$status $body", sees, Netflix.readMember(status, body))
        }
        assertThrows(Netflix.SignedOut::class.java) { Netflix.readMember(401, "") }
    }

    @Test
    fun `no more is asked than necessary`() = runBlocking {
        for ((answers, sees) in listOf(listOf(true, true) to true, listOf(false, true, true) to true, listOf(false, false, true) to false,
            listOf(true, false, false, true) to false, listOf(false, false, false) to null, listOf(null, false) to null, listOf(null, true, true) to true)) {
            val left = ArrayDeque(answers)
            assertEquals("$answers", sees, Netflix.memberSees(settle = 0) { left.removeFirst() })
            assertTrue("$answers", left.isEmpty())
        }
    }

    @Test
    fun `sessions, profiles and pages are recognised`() {
        assertEquals(cookies, Netflix.session("a=1; NetflixId=secret-one; SecureNetflixId=secret-two; b"))
        assertEquals(emptyMap<String, String>(), Netflix.session("NetflixId=secret-one"))
        for (page in listOf("https://www.netflix.com/browse", "https://www.netflix.com/browse?x=1", "https://www.netflix.com/ProfilesGate")) assertTrue(page, Netflix.isInside(page))
        for (page in listOf("https://www.netflix.com/login", "https://www.netflix.com/jp/login?next=/browse", "https://evil.test/browse", "about:blank", "not a page")) assertFalse(page, Netflix.isInside(page))
        val first = "A".repeat(26)
        val second = "B".repeat(26)
        val page = """"profileName":"Jos\u00e9 \x26 \"Co\"","guid":"$first","x":1,"profileName":"進撃","guid":"$second""""
        assertEquals(mapOf(first to "José & \"Co\"", second to "進撃"), Netflix.readProfiles(page))
        assertEquals(first, Netflix.profileOf(mapOf("NetflixId" to "v%3D3%26pg%3D$first%26ch%3Dx")))
        assertEquals("", Netflix.profileOf(emptyMap()))
    }

    // -- what is known ------------------------------------------------------

    @Test
    fun `what members saw corrects a test without an account`() {
        assertEquals(FULL, known.apply(here, FULL))
        known.learn(here, true)
        assertEquals(CONFIRMED, known.apply(here, FULL))
        assertEquals(ERROR, known.apply(here, ERROR))
        known.learn(here, false)
        assertEquals(ORIGINALS, known.apply(here, FULL))
        assertEquals(FULL, known.apply("", FULL))
    }

    @Test
    fun `a server that refuses everybody leaves the list, and others hear of it`() = runBlocking {
        answer = """{"checks": [["netflix", "$here", 1, 60]]}"""
        known.fetch()
        assertEquals(CONFIRMED, known.apply(here, FULL))
        assertEquals(ORIGINALS, known.apply(here, ORIGINALS))
        assertEquals(FULL, known.apply(here, FULL)) // Not known any more.
        known.finish(share = true)
        assertEquals("""{"checks":[{"service":"netflix","ip":"$here","works":false}]}""", posts.single())
    }

    @Test
    fun `answers expire, those that work sooner`() = runBlocking {
        val hour = 3600
        answer = """{"checks": [["netflix","198.51.100.1",1,${23 * hour}], ["netflix","198.51.100.2",1,${25 * hour}],
            ["netflix","198.51.100.3",0,${71 * hour}], ["netflix","198.51.100.4",0,${73 * hour}]]}"""
        known.fetch()
        assertEquals(listOf(true, null, false, null), (1..4).map { known.look("198.51.100.$it") })
    }

    @Test
    fun `the user's own account counts more than what others say`() = runBlocking {
        known.learn(here, false)
        answer = """{"checks": [["netflix","$here",1,0]]}"""
        known.fetch()
        assertEquals(false, known.look(here))
    }

    @Test
    fun `a strange list is no danger`() {
        for (text in listOf("", "[]", "{}", "<html>", """{"checks": 5}""", "null")) assertNull(text, Confirmed.read(text))
        val rows = """{"checks": [["netflix","$here",1,5], ["hulu","198.51.100.1",1,5], ["netflix","<b>",1,5], ["netflix","198.51.100.2",7,5],
            ["netflix","198.51.100.3",1,-5], ["netflix"], 5, {}, ["netflix","198.51.100.4","x",5], ["netflix","198.51.100.5",1,[]]]}"""
        assertEquals(setOf(here), Confirmed.read(rows)!!.keys)
    }

    // -- the account --------------------------------------------------------

    @Test
    fun `the session is kept, but not readable, until the user signs out`() = runBlocking {
        known.signedIn(cookies, "Me")
        known.learn(here, true)
        known.finish(share = false)
        assertFalse(folder.walk().filter { it.isFile }.any { "secret-one" in it.readText() })
        val again = Confirmed(storage, "")
        assertEquals(cookies, again.usable!!.cookies)
        assertEquals(true, again.look(here))
        again.ended()
        assertNull(Confirmed(storage, "").usable)
        assertEquals("Me", Confirmed(storage, "").account!!.profile)
        again.signOut()
        assertNull(Confirmed(storage, "").account)
        assertNull(Confirmed(storage, "").look(here))
    }

    @Test
    fun `without a safe place the session is not saved`() {
        val open = Storage(folder)
        Confirmed(open, "").signedIn(cookies, "Me")
        assertNull(Confirmed(open, "").account)
        assertFalse(folder.resolve("account").exists())
    }

    @Test
    fun `only a strict profile tells others that a server works`() = runBlocking {
        known.signedIn(cookies, "Me")
        known.learn(here, true)
        known.finish(share = true)
        assertTrue(posts.isEmpty()) // It may see everything everywhere.
        known.learn("198.51.100.8", false)
        known.learn(here, true)
        known.finish(share = true)
        assertTrue(posts.single().let { "\"ip\":\"$here\",\"works\":true" in it && "\"ip\":\"198.51.100.8\",\"works\":false" in it && "secret" !in it })
        known.learn(here, false)
        known.finish(share = false)
        assertEquals(1, posts.size)
    }

    @Test
    fun `the account is not used without end`() {
        assertEquals(10, known.leftToday(2))
        repeat(7) { known.learn("198.51.100.$it", true) }
        assertEquals(3, known.leftToday(2))
        repeat(20) { known.learn("198.51.100.$it", true) }
        assertEquals(0, known.leftToday(2))
    }

    // -- several profiles ---------------------------------------------------

    private fun session(number: String) = mapOf("NetflixId" to "v%3D3%26pg%3D$number%26ch%3Dx", "SecureNetflixId" to "secret-$number")
    private val names = mapOf("A" to "Ann", "B" to "Bob", "C" to "Cat")
    private val entered = ArrayList<String>()
    private val enter: suspend (Map<String, String>, String) -> Map<String, String>? = { _, number -> entered += number; session(number).takeIf { number != "C" } }

    private fun cycling(vararg chosen: String) = runBlocking {
        known.signedIn(session("A"), "Ann", names)
        known.useProfiles(chosen.toList(), true, enter)
    }

    @Test
    fun `another profile takes the place of the first, and each session is kept`() = runBlocking {
        known.signedIn(session("A"), "Ann", names)
        known.learn(here, false)
        assertEquals(true to emptyList<String>(), known.useProfiles(listOf("B"), false, enter))
        assertEquals("Bob" to listOf("B"), known.usable!!.run { profile to asked })
        assertEquals(session("B"), known.usable!!.cookies)
        assertEquals(0L, known.usable!!.strict) // That was the other profile.
        assertNull(known.look(here)) // What another profile saw says nothing about this one.
        known.useProfiles(listOf("A"), false, enter)
        assertEquals(listOf("B"), entered) // Netflix need not open the first again.
        assertEquals(false, known.look(here))
        val again = Confirmed(storage, "").usable!!
        assertEquals(session("A") to session("B"), again.cookies to again.session("B"))
        assertFalse(folder.walk().filter { it.isFile }.any { "secret-" in it.readText() })
    }

    @Test
    fun `a locked profile is left out and named, and alone changes nothing`() = runBlocking {
        assertEquals(true to listOf("Cat"), cycling("A", "B", "C"))
        assertEquals(listOf("Ann", "Bob"), known.usable!!.names)
        assertEquals(false to listOf("Cat"), known.useProfiles(listOf("C"), false, enter))
        assertEquals(false to listOf("Cat"), known.useProfiles(listOf("A", "B", "C"), true, enter)) // So nothing is tested again.
        assertEquals(listOf("Ann", "Bob"), known.usable!!.names)
    }

    @Test
    fun `whoever signs out meanwhile stays signed out`() = runBlocking {
        known.signedIn(session("A"), "Ann", names)
        assertFalse(known.useProfiles(listOf("B"), false) { _, number -> known.signOut(); session(number) }.first)
        assertFalse(known.refreshProfiles { known.signOut(); names })
        assertNull(known.account)
    }

    @Test
    fun `a server is good if one of the profiles works there`() = runBlocking {
        cycling("A", "B")
        assertEquals(emptyList<Any>(), known.seenBy(here))
        assertEquals(listOf("A", "B"), known.toAsk(here))
        known.learn(here, false, "A")
        assertEquals(FULL, known.apply(here, FULL)) // Not known for all.
        assertFalse(known.settled(here))
        assertEquals(listOf("Ann" to false, "Bob" to null), known.seenBy(here))
        known.learn(here, true, "B")
        assertEquals(CONFIRMED, known.apply(here, FULL))
        assertTrue(known.settled(here))
        known.learn(here, false, "B")
        assertEquals(ORIGINALS, known.apply(here, FULL))
        assertEquals(9, known.leftToday(2)) // One server, however many profiles.
    }

    @Test
    fun `all profiles are asked only if the user wants that`() = runBlocking {
        cycling("A", "B")
        known.learn(here, true, "A")
        assertTrue(known.settled(here))
        storage.settings = storage.settings.copy(firstProfileOnly = false)
        assertFalse(known.settled(here))
        assertEquals(listOf("B"), known.toAsk(here))
    }

    @Test
    fun `with several profiles, what others were refused is no answer`() = runBlocking {
        answer = """{"checks": [["netflix","$here",0,5], ["netflix","198.51.100.8",1,5]]}"""
        known.fetch()
        cycling("A", "B")
        assertEquals(FULL to CONFIRMED, known.apply(here, FULL) to known.apply("198.51.100.8", FULL))
        assertFalse(known.settled("198.51.100.8")) // It does not say with which of them.
    }

    @Test
    fun `only the main profile tells others, but all is remembered`() = runBlocking {
        cycling("A", "B")
        known.learn(here, false, "B")
        known.finish(share = true)
        assertTrue(posts.isEmpty())
        assertEquals(listOf("A"), Confirmed(storage, "").toAsk(here))
    }

    @Test
    fun `after connecting the account is asked only if the user wants that`() = runBlocking {
        cycling("A", "B")
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val ask: suspend (Map<String, String>) -> Boolean? = { cookies -> asked += Netflix.profileOf(cookies); Netflix.profileOf(cookies) == "B" }
        assertEquals(FULL, known.overConnection(here, FULL, ask) { true })
        assertTrue(asked.isEmpty())
        storage.settings = storage.settings.copy(accountOnConnect = true)
        assertEquals(FULL, known.overConnection(here, FULL, ask) { false }) // It was about another connection.
        assertEquals(CONFIRMED, known.overConnection(here, FULL, ask) { true })
        assertEquals(listOf("Ann" to false, "Bob" to true), known.seenBy(here))
        known.overConnection("198.51.100.8", FULL, { throw Netflix.SignedOut() }) { true }
        assertNull(known.usable)
    }

    @Test
    fun `the account can be turned off and stays signed in`() = runBlocking {
        cycling("A", "B")
        known.learn(here, false, "A")
        known.learn(here, true, "B")
        known.finish(share = false)
        storage.settings = storage.settings.copy(useAccount = false, accountOnConnect = true)
        assertNull(known.usable)
        assertEquals(FULL, known.apply(here, FULL))
        assertTrue(known.seenBy(here).isEmpty())
        assertEquals(FULL, known.overConnection(here, FULL, { error("The account was used.") }) { true })
        answer = """{"checks": [["netflix","198.51.100.8",0,5]]}"""
        known.fetch()
        assertEquals(ORIGINALS, known.apply("198.51.100.8", FULL)) // What others found still counts.
        val again = Confirmed(storage, "") // After a restart.
        storage.settings = storage.settings.copy(useAccount = true)
        for (each in listOf(known, again)) {
            assertEquals(listOf("Ann", "Bob"), each.usable!!.names)
            assertEquals(CONFIRMED, each.apply(here, FULL))
        }
    }

    @Test
    fun `an account saved by an earlier version still works`() {
        val old = """{"cookies":{"NetflixId":"v%3D3%26pg%3DA%26ch%3Dx","SecureNetflixId":"s"},"profile":"Ann","strict":5}"""
        folder.resolve("account").writeText(java.util.Base64.getEncoder().encodeToString(Turned.lock(old.toByteArray())))
        folder.resolve("checks.json").writeText("""[{"address":"$here","works":true,"time":${System.currentTimeMillis()}}]""")
        val again = Confirmed(storage, "")
        assertEquals(listOf("Ann"), again.usable!!.names)
        assertEquals(true, again.look(here))
    }

    @Test
    fun `what an offline list did not take is sent once it answers`() = runBlocking {
        status = 503
        answer = "<html>"
        known.learn(here, false)
        known.finish(share = true)
        status = 200
        posts.clear()
        known.finish(share = true)
        known.finish(share = true)
        assertTrue(posts.single().contains(here))
    }
}
