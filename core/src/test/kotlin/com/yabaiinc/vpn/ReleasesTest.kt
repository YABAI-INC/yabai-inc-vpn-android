package com.yabaiinc.vpn

import com.yabaiinc.vpn.finding.Releases
import org.junit.Assert.*
import org.junit.Test

class ReleasesTest {
    private fun release(version: String, draft: Boolean = false, page: String = "https://github.com/YABAI-INC/app/releases/tag/v$version", file: String = "app.apk") =
        """{"tag_name":"v$version","draft":$draft,"prerelease":true,"html_url":"$page","assets":[{"name":"notes.txt"},{"name":"$file"}]}"""
    private fun read(vararg releases: String) = Releases.read(releases.joinToString(",", "[", "]"), "0.3.0")

    @Test
    fun `the newest version is found, whatever the order`() {
        val found = read(release("0.4.0"), release("0.10.0"), release("0.9.9"))!!
        assertEquals("0.10.0" to "https://github.com/YABAI-INC/app/releases/tag/v0.10.0", found.version to found.page)
        assertNull(read(release("0.3.0"), release("0.2.1")))
        assertNull(read(release("0.4.0", draft = true)))
        assertNull(read(release("0.4")))
    }

    @Test
    fun `only a page of GitHub with a file for phones is linked`() {
        assertNull(read(release("0.4.0", file = "app.zip")))
        assertNull(read(release("0.4.0", page = "http://github.com/YABAI-INC/app/releases/tag/v0.4.0")))
        assertNull(read(release("0.4.0", page = "https://github.com.example.org/YABAI-INC/app/releases/tag/v0.4.0")))
        assertNull(read(release("0.4.0", page = "intent://github.com/YABAI-INC/app/releases/tag/v0.4.0")))
        for (strange in listOf("", "{}", "[1, null, {}]", "<html>", """[{"tag_name":{},"draft":false,"assets":3}]""")) assertNull(Releases.read(strange, "0.3.0"))
    }
}
