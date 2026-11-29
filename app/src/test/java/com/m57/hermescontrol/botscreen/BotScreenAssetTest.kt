package com.m57.hermescontrol.botscreen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BotScreenAssetTest {
    @Test
    fun botScreenAssetMimeMatchesExpectedAssetsAndRejectsTraversal() {
        assertEquals("text/html", botScreenAssetMime("index.html"))
        assertEquals("text/css", botScreenAssetMime("viewer.css"))
        assertEquals("application/javascript", botScreenAssetMime("init.js"))
        assertEquals("application/javascript", botScreenAssetMime("viewer.js"))
        assertEquals("application/javascript", botScreenAssetMime("core/rfb.js"))
        assertEquals("application/javascript", botScreenAssetMime("core/util/browser.js"))
        assertEquals("application/javascript", botScreenAssetMime("vendor/pako/lib/zlib/inflate.js"))

        assertNull(botScreenAssetMime("../init.js"))
        assertNull(botScreenAssetMime("other.js"))
        assertNull(botScreenAssetMime(""))
    }

    @Test
    fun indexHtmlLoadsInitJsBeforeModuleViewerJs() {
        val assetsDir =
            listOf(
                File("app/src/main/assets/botscreen"),
                File("src/main/assets/botscreen"),
            ).first { it.isDirectory }
        val initJs = File(assetsDir, "init.js")
        val indexHtml = File(assetsDir, "index.html")

        assertTrue("init.js must exist", initJs.isFile)
        assertTrue("init.js must disable VideoDecoder", initJs.readText().contains("VideoDecoder"))

        val html = indexHtml.readText()
        val initScriptIndex = html.indexOf("""<script src="./init.js"></script>""")
        val viewerScriptIndex = html.indexOf("""<script type="module" src="./viewer.js"></script>""")
        assertNotEquals(-1, initScriptIndex)
        assertNotEquals(-1, viewerScriptIndex)
        assertTrue("init.js must load strictly before viewer.js", initScriptIndex < viewerScriptIndex)
    }

    @Test
    fun viewerJsExposesGuardedTouchpadAndKeyboardBridgeMethods() {
        val assetsDir =
            listOf(
                File("app/src/main/assets/botscreen"),
                File("src/main/assets/botscreen"),
            ).first { it.isDirectory }
        val viewer = File(assetsDir, "viewer.js").readText()

        listOf(
            "pointerMove(",
            "pointerButton(",
            "pointerClick(",
            "pointerScroll(",
            "sendText(",
            "sendCtrlChar(",
            "sendSpecialKey(",
            "showDotCursor",
            "rfb.viewOnly",
        ).forEach { expected ->
            assertTrue("viewer.js must contain $expected", viewer.contains(expected))
        }
    }
}
