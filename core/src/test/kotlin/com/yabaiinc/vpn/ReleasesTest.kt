package com.yabaiinc.vpn

import com.yabaiinc.vpn.finding.Release
import com.yabaiinc.vpn.finding.Releases
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest

class ReleasesTest {
    private val sum = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // Of "abc".
    private fun release(version: String, draft: Boolean = false, url: String = "https://github.com/YABAI-INC/app/releases/download/v$version/app.apk", digest: String = "\"sha256:$sum\"", size: Int = 3) =
        """{"tag_name":"v$version","draft":$draft,"prerelease":true,"assets":[{"name":"notes.txt","browser_download_url":"https://github.com/a/b/releases/download/x/notes.txt","size":3,"digest":$digest},
            {"name":"app.apk","browser_download_url":"$url","digest":$digest,"size":$size}]}"""
    private fun read(vararg releases: String) = Releases.read(releases.joinToString(",", "[", "]"), "0.3.0")?.version

    @Test
    fun `the newest version is found, whatever the order`() {
        assertEquals("0.10.0", read(release("0.4.0"), release("0.10.0"), release("0.9.9")))
        assertNull(read(release("0.3.0"), release("0.2.1")))
        assertNull(read(release("0.4.0", draft = true)))
        assertNull(read(release("0.4")))
    }

    @Test
    fun `nothing is offered that cannot be checked`() {
        assertNull(read(release("0.4.0", digest = "null")))
        assertNull(read(release("0.4.0", digest = "\"sha256:12\"")))
        assertNull(read(release("0.4.0", url = "http://github.com/YABAI-INC/app/releases/download/v1/app.apk")))
        assertNull(read(release("0.4.0", url = "https://github.com.example.org/YABAI-INC/app/releases/download/v1/app.apk")))
        assertNull(read(release("0.4.0", size = 900_000_000)))
        for (strange in listOf("", "{}", "[1, null, {}]", "<html>", """[{"tag_name":{},"draft":false,"assets":3}]""")) assertNull(Releases.read(strange, "0.3.0"))
    }

    @Test
    fun `a changed file is recognised`() {
        val release = Release("0.4.0", "", sum, 3)
        assertTrue(Releases.matches(release, "abc".toByteArray()))
        assertFalse(Releases.matches(release, "abd".toByteArray()))
    }

    @Test
    fun `a file is fetched whole, or not at all`() = runBlocking<Unit> {
        val file = ByteArray(2_300_000) { (it * 31 shr 3).toByte() }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { it.sendResponseHeaders(200, file.size.toLong()); it.responseBody.use { out -> out.write(file) } }
        server.start()
        try {
            val sum = MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
            val release = Release("0.4.0", "http://127.0.0.1:${server.address.port}/app.apk", sum, file.size)
            val seen = ArrayList<Float>()
            assertArrayEquals(file, Releases.download(release, seen::add))
            assertEquals(1f, seen.last())
            assertThrows(IOException::class.java) { runBlocking { Releases.download(release.copy(sha256 = sum.reversed())) {} } }
            assertThrows(IOException::class.java) { runBlocking { Releases.download(release.copy(size = 1000)) {} } } // More than announced.
        } finally {
            server.stop(0)
        }
    }
}
