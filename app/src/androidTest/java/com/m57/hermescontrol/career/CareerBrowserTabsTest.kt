package com.m57.hermescontrol.career

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.viewinterop.AndroidView
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Synthetic pages only. No real portal, credentials or user files. */
class CareerBrowserTabsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val address = "https://portal.example.test/company/login"
    private val policy = checkNotNull(CareerBrowserPolicy.create(address))

    @Test
    fun realUserPopupKeepsRootFormAndSharesCookieSession() =
        MockWebServer().use { server ->
            val address = server.url("/company/login").toString()
            val policy = checkNotNull(CareerBrowserPolicy.create(address))
            server.enqueue(
                MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(
                    """
                    <html><meta name="viewport" content="width=device-width,initial-scale=1">
                    <body style="margin:0"><input id="draft" value="unsent draft" style="position:absolute;top:0">
                    <button style="width:100%;height:100vh" onclick="window.open('about:blank','_blank')">Open</button>
                    </body></html>
                    """.trimIndent(),
                ),
            )
            lateinit var host: CareerBrowserHost
            lateinit var root: CareerBrowserWebView
            val ready = AtomicBoolean(false)
            compose.setContent {
                AndroidView(
                    modifier = Modifier.fillMaxSize().testTag("popup_fixture"),
                    factory = { context ->
                        host = CareerBrowserHost(context)

                        fun make(): CareerBrowserWebView =
                            CareerBrowserWebView(
                                context,
                                policy,
                                {},
                                { _, _ -> ready.set(true) },
                                {},
                                {},
                                onCreateTab = { opener, result -> host.openPopup(opener, result) { make() } },
                                onCloseTab = { host.closeTab(it) },
                            )
                        root = make()
                        host.attachBrowser(root)
                        root.start()
                        host
                    },
                    onRelease = { it.disposeBrowser() },
                )
            }
            compose.waitUntil(10_000) { ready.get() }
            assertEquals(
                "true",
                evaluate(root, "!!document.querySelector('button') && !!document.getElementById('draft')"),
            )
            compose.runOnIdle {
                CookieManager.getInstance().setCookie(address, "fixture=shared; Path=/")
                CookieManager.getInstance().flush()
            }
            val painted = AtomicBoolean(false)
            compose.runOnIdle {
                root.postVisualStateCallback(
                    1,
                    object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            painted.set(true)
                        }
                    },
                )
            }
            compose.waitUntil(10_000) { painted.get() }
            // AndroidView has no Compose click action: inject a real touch after WebView visual readiness.
            compose.onNodeWithTag("popup_fixture").performTouchInput { click(center) }
            compose.waitUntil(10_000) { host.tabs.size == 2 }
            compose.runOnIdle {
                val child = checkNotNull(host.activeBrowser)
                assertNotSame(root, child)
                assertSame(root, host.browser)
                assertTrue(
                    CookieManager
                        .getInstance()
                        .getCookie(address)
                        .orEmpty()
                        .contains("fixture=shared"),
                )
                assertTrue(host.closeTab(child))
                assertTrue(child.isDisposed)
                assertSame(root, host.activeBrowser)
                assertFalse(root.isDisposed)
                assertTrue(
                    CookieManager
                        .getInstance()
                        .getCookie(address)
                        .orEmpty()
                        .contains("fixture=shared"),
                )
            }
            assertEquals("\"unsent draft\"", evaluate(root, "document.getElementById('draft').value"))
            compose.runOnIdle {
                host.disposeBrowser()
                CookieManager.getInstance().removeAllCookies(null)
            }
        }

    @Test
    fun popupLimitBackgroundAndCloseAreBoundedAndIdempotent() {
        compose.runOnIdle {
            val host = CareerBrowserHost(compose.activity)

            fun make() =
                CareerBrowserWebView(
                    compose.activity,
                    policy,
                    {},
                    { _, _ -> },
                    {},
                    {},
                )
            val root = make()
            host.attachBrowser(root)

            fun message(): Message =
                Message.obtain(Handler(Looper.getMainLooper())).apply {
                    obj = root.WebViewTransport()
                }
            try {
                host.setForeground(false)
                assertFalse(host.openPopup(root, message()) { make() })
                host.setForeground(true)
                repeat(CareerBrowserHost.MAX_TABS - 1) {
                    assertTrue(host.openPopup(checkNotNull(host.activeBrowser), message()) { make() })
                }
                assertEquals(CareerBrowserHost.MAX_TABS, host.tabs.size)
                assertFalse(host.openPopup(checkNotNull(host.activeBrowser), message()) { make() })
                assertFalse(host.closeTab(root))
                val child = checkNotNull(host.activeBrowser)
                assertTrue(host.closeTab(child))
                assertFalse(host.closeTab(child))
                assertFalse(host.openPopup(child, message()) { make() })
                val pages = host.tabs
                host.disposeBrowser()
                assertTrue(pages.all { it.isDisposed })
                assertTrue(host.tabs.isEmpty())
                host.disposeBrowser()
            } finally {
                host.disposeBrowser()
            }
        }
    }

    @Test
    fun popupTabCapturesActiveTabContentAcrossReplaceStateAndTabSwitch() =
        MockWebServer().use { server ->
            val rootUrl = server.url("/company/top").toString()
            val popupUrl = server.url("/company/detail").toString()
            val policy = checkNotNull(CareerBrowserPolicy.create(rootUrl))
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/company/top" -> {
                                MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(
                                    """
                                    <html><meta name="viewport" content="width=device-width,initial-scale=1">
                                    <title>Top Page</title>
                                    <body style="margin:0"><p>Root tab summary</p>
                                    <button style="width:100%;height:100vh" onclick="window.open('$popupUrl','_blank')">Open</button>
                                    </body></html>
                                    """.trimIndent(),
                                )
                            }

                            "/company/detail" -> {
                                MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(
                                    """
                                    <html><meta name="viewport" content="width=device-width,initial-scale=1">
                                    <title>Detail Tab</title>
                                    <script>history.replaceState(null, '', '/company/detail#section-2');</script>
                                    <body><h2>Popup Detail</h2><p>Second tab content</p></body></html>
                                    """.trimIndent(),
                                )
                            }

                            else -> {
                                MockResponse().setResponseCode(404)
                            }
                        }
                }
            lateinit var host: CareerBrowserHost
            lateinit var root: CareerBrowserWebView
            val rootReady = AtomicBoolean(false)
            compose.setContent {
                AndroidView(
                    modifier = Modifier.fillMaxSize().testTag("multi_tab_capture"),
                    factory = { context ->
                        host = CareerBrowserHost(context)

                        fun make(): CareerBrowserWebView =
                            CareerBrowserWebView(
                                context,
                                policy,
                                {},
                                { browser, _ -> if (browser === root) rootReady.set(true) },
                                {},
                                {},
                                onCreateTab = { opener, result -> host.openPopup(opener, result) { make() } },
                                onCloseTab = { host.closeTab(it) },
                            )
                        root = make()
                        host.attachBrowser(root)
                        root.start()
                        host
                    },
                    onRelease = { it.disposeBrowser() },
                )
            }
            compose.waitUntil(10_000) { rootReady.get() }
            val painted = AtomicBoolean(false)
            compose.runOnIdle {
                root.postVisualStateCallback(
                    1,
                    object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            painted.set(true)
                        }
                    },
                )
            }
            compose.waitUntil(10_000) { painted.get() }
            compose.onNodeWithTag("multi_tab_capture").performTouchInput { click(center) }
            compose.waitUntil(10_000) { host.tabs.size == 2 }
            val child = compose.runOnIdle { checkNotNull(host.activeBrowser) }
            assertNotSame(root, child)
            compose.waitUntil(10_000) {
                compose.runOnIdle {
                    child.isCapturablePageReady && child.url?.contains("#section-2") == true
                }
            }
            val childDraft =
                checkNotNull(
                    careerCapturedPage(
                        evaluate(child, CAPTURE_PAGE),
                        "https://portal.example.test/company/detail#section-2",
                    ),
                )
            assertEquals("Detail Tab", childDraft.title)
            assertTrue(childDraft.body.contains("Second tab content"))
            assertFalse(childDraft.body.contains("Root tab summary"))
            compose.runOnIdle { host.select(root) }
            val rootDraft =
                checkNotNull(
                    careerCapturedPage(
                        evaluate(checkNotNull(host.activeBrowser), CAPTURE_PAGE),
                        "https://portal.example.test/company/top",
                    ),
                )
            assertEquals("Top Page", rootDraft.title)
            assertTrue(rootDraft.body.contains("Root tab summary"))
            assertFalse(rootDraft.body.contains("Second tab content"))
            compose.runOnIdle { host.disposeBrowser() }
        }

    @Test
    fun mobileRenderingDefaultsAndPopupGestureGuardRemainSafe() {
        compose.runOnIdle {
            val browser = CareerBrowserWebView(compose.activity, policy, {}, { _, _ -> }, {}, {})
            try {
                assertTrue(browser.settings.javaScriptEnabled)
                assertTrue(browser.settings.domStorageEnabled)
                assertTrue(browser.settings.useWideViewPort)
                assertTrue(browser.settings.loadWithOverviewMode)
                assertTrue(browser.settings.builtInZoomControls)
                assertFalse(browser.settings.displayZoomControls)
                assertTrue(browser.settings.supportMultipleWindows())
                assertFalse(browser.settings.allowFileAccess)
                assertFalse(browser.settings.javaScriptCanOpenWindowsAutomatically)
                assertTrue(browser.settings.safeBrowsingEnabled)
                assertFalse(
                    checkNotNull(browser.webChromeClient).onCreateWindow(browser, false, false, Message.obtain()),
                )
                assertEquals(
                    "https://another.example.test",
                    careerBrowserDisplayOrigin("https://another.example.test/path?token=hidden"),
                )
                assertEquals(null, careerBrowserDisplayOrigin("about:blank"))
            } finally {
                browser.dispose()
            }
        }
    }

    private fun evaluate(
        browser: CareerBrowserWebView,
        script: String,
    ): String {
        val result = AtomicReference<String?>(null)
        compose.runOnIdle { browser.evaluateJavascript(script) { result.set(it) } }
        compose.waitUntil(5_000) { result.get() != null }
        return checkNotNull(result.get())
    }
}
