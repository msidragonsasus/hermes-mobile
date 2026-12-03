package com.m57.hermescontrol.career

import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Loopback HTTP exercises Chromium navigation and DOM behavior without real portals. */
class CareerBrowserRenderingTest {
    @get:Rule val activityRule = ActivityScenarioRule(ComponentActivity::class.java)
    private lateinit var activity: ComponentActivity

    @Before
    fun attachActivity() {
        activityRule.scenario.onActivity { activity = it }
    }

    private fun onMain(action: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    }

    private fun waitUntil(
        timeoutMillis: Long,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue("Synthetic WebView condition did not complete", condition())
    }

    @Test
    fun chromiumFollowsRedirectsAppliesStylesPreservesCookiesAndShowsHttpErrors() {
        MockWebServer().use { server ->
            val address = server.url("/home").toString()
            val finished = AtomicInteger()
            val blocked = AtomicInteger()
            val homeRequests = AtomicInteger()
            val cookie = AtomicReference<String?>()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/login" -> {
                                MockResponse()
                                    .setResponseCode(302)
                                    .setHeader("Location", "/home")
                                    .setHeader("Set-Cookie", "fixture=session; Path=/; HttpOnly")
                            }

                            "/home" -> {
                                homeRequests.incrementAndGet()
                                cookie.set(request.getHeader("Cookie"))
                                html("""<link rel="stylesheet" href="/style"><div id="fixture">Styled page</div>""")
                            }

                            "/style" -> {
                                MockResponse()
                                    .setHeader("Content-Type", "text/css")
                                    .setBody("#fixture { font-size: 31px; }")
                            }

                            "/server-error" -> {
                                html("<p>Portal maintenance message</p>").setResponseCode(503)
                            }

                            "/missing" -> {
                                html("<p>Portal missing page</p>").setResponseCode(404)
                            }

                            else -> {
                                MockResponse().setResponseCode(404)
                            }
                        }
                }
            val browser = launchBrowser(server.url("/login").toString(), finished, blocked)
            try {
                waitUntil(15_000) { finished.get() == 1 }
                assertEquals(
                    "\"31px\"",
                    evaluate(browser, "getComputedStyle(document.getElementById('fixture')).fontSize"),
                )
                assertTrue(checkNotNull(cookie.get()).contains("fixture=session"))
                var sequence = 0L
                onMain {
                    sequence = browser.documentSequence
                    assertTrue(CookieManager.getInstance().getCookie(address).contains("fixture=session"))
                    browser.reloadCurrentPage()
                    assertFalse(browser.pageReady)
                }
                waitUntil(15_000) { finished.get() == 2 }
                assertEquals(2, homeRequests.get())
                assertTrue(checkNotNull(cookie.get()).contains("fixture=session"))
                onMain {
                    assertEquals(address, browser.url)
                    assertTrue(browser.documentSequence > sequence)
                }
                assertEquals(
                    "\"31px\"",
                    evaluate(browser, "getComputedStyle(document.getElementById('fixture')).fontSize"),
                )
                onMain { browser.loadUrl(server.url("/server-error").toString()) }
                waitUntil(15_000) { finished.get() == 3 }
                assertEquals("\"Portal maintenance message\"", evaluate(browser, "document.body.innerText.trim()"))
                onMain { browser.loadUrl(server.url("/missing").toString()) }
                waitUntil(15_000) { finished.get() == 4 }
                assertEquals("\"Portal missing page\"", evaluate(browser, "document.body.innerText.trim()"))
                assertEquals(0, blocked.get())
            } finally {
                onMain { browser.dispose() }
            }
        }
    }

    @Test
    fun localScriptsFillSameOriginFramesWithoutSubmittingAndShareSelectionWithoutInputs() {
        MockWebServer().use { server ->
            val address = server.url("/login").toString()
            val finished = AtomicInteger()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/login" -> {
                                html("""<p id="selected">Application information</p><iframe src="/frame"></iframe>""")
                            }

                            "/frame" -> {
                                html(
                                    """
                                    <form onsubmit="window.submitted = true; return false">
                                      <input id="foreign" disabled><input id="login" type="email">
                                      <input id="password" type="password">
                                    </form>
                                    <script>
                                      window.events = [];
                                      document.addEventListener('input', event => events.push(event.target.id + '-input'));
                                      document.addEventListener('change', event => events.push(event.target.id + '-change'));
                                    </script>
                                    """.trimIndent(),
                                )
                            }

                            else -> {
                                MockResponse().setResponseCode(404)
                            }
                        }
                }
            val browser = launchBrowser(address, finished, AtomicInteger())
            try {
                waitUntil(15_000) { finished.get() == 1 }
                val origin = checkNotNull(careerBrowserDisplayOrigin(address))
                CareerBrowserCredentials(
                    "localhost",
                    1,
                    "fixture@example.test".toCharArray(),
                    "fixture-password".toCharArray(),
                ).use {
                    assertEquals(
                        "false",
                        evaluate(browser, careerBrowserFillScript("https://other.example.test", it, false)),
                    )
                    assertEquals("true", evaluate(browser, careerBrowserFillScript(origin, it, false)))
                }
                assertEquals(
                    "[true,true,true,false,[\"login-input\",\"login-change\",\"password-input\",\"password-change\"]]",
                    evaluate(
                        browser,
                        """
                        (() => {
                            const frame = document.querySelector('iframe');
                            const doc = frame.contentDocument;
                            return [
                                doc.getElementById('login').value === 'fixture@example.test',
                                doc.getElementById('password').value === 'fixture-password',
                                doc.getElementById('foreign').value === '',
                                !!frame.contentWindow.submitted,
                                frame.contentWindow.events
                            ];
                        })()
                        """.trimIndent(),
                    ),
                )
                evaluate(
                    browser,
                    """
                    document.body.insertAdjacentHTML('beforeend', `
                        <h2>Apply now</h2><p>Top<br>Bottom</p>
                        <ul><li>Documents<ol><li>CV</li></ol></li><li>Interview</li></ul>
                        <table><tr><th>Stage</th><th>Details</th></tr><tr><td>A | B</td><td>Bring ID</td></tr></table>
                        <p><a href="/company?token=fixture#private">Open company</a>
                        <a href="javascript:void(0)">Ignored format</a>
                        <a href="https://portal.test/item?token=fixture">https://portal.test/item?token=fixture</a></p>
                        <nav>private-nav</nav><footer>private-footer</footer><textarea>private-text</textarea>
                        <form><p>private-form</p><input type="password" value="private-password"></form>
                        <p hidden>private-hidden</p><p aria-hidden="true">private-aria</p>
                        <p style="visibility:hidden">private-css</p><p style="height:0">private-rect</p>
                        <p contenteditable>private-editor</p><button>private-button</button>
                    `);
                    window.getSelection().selectAllChildren(document.getElementById('selected'));
                    """.trimIndent(),
                )
                val pageUrl = "https://portal.test/company?token=secret#private"
                assertEquals(
                    "Application information",
                    careerCapturedPage(evaluate(browser, CAPTURE_PAGE), pageUrl)?.body,
                )
                evaluate(browser, "window.getSelection().removeAllRanges()")
                val draft = checkNotNull(careerCapturedPage(evaluate(browser, CAPTURE_PAGE), pageUrl))
                assertEquals("https://portal.test/company", draft.sourceUrl)
                assertTrue(draft.body.contains("## Apply now\n\nTop\nBottom"))
                assertTrue(draft.body.contains("- Documents\n    1. CV\n- Interview"))
                assertTrue(draft.body.contains("| Stage | Details |\n| --- | --- |\n| A \\| B | Bring ID |"))
                assertTrue(draft.body.contains("[Open company]($origin/company)"))
                assertTrue(draft.body.contains("Ignored format https://portal.test/item"))
                assertFalse(draft.body.contains("javascript:"))
                assertFalse(draft.body.contains("token="))
                assertFalse(draft.body.contains("private-"))
                evaluate(browser, "window.getSelection().selectAllChildren(document.querySelector('form'))")
                assertNull(careerCapturedPage(evaluate(browser, CAPTURE_PAGE), pageUrl))
            } finally {
                onMain { browser.dispose() }
            }
        }
    }

    private fun html(body: String): MockResponse =
        MockResponse()
            .setHeader(
                "Content-Type",
                "text/html; charset=utf-8",
            ).setBody("<!doctype html><html>$body</html>")

    private fun launchBrowser(
        address: String,
        finished: AtomicInteger,
        blocked: AtomicInteger,
    ): CareerBrowserWebView {
        lateinit var browser: CareerBrowserWebView
        onMain {
            browser =
                CareerBrowserWebView(
                    activity,
                    checkNotNull(CareerBrowserPolicy.create(address)),
                    onStarted = {},
                    onFinished = { _, _ -> finished.incrementAndGet() },
                    onBlocked = { blocked.incrementAndGet() },
                    onGone = {},
                )
            activity.setContentView(browser)
            browser.start()
        }
        return browser
    }

    @Test
    fun captureIncludesSameOriginIframeContentAndStillFiltersSecrets() {
        MockWebServer().use { server ->
            val address = server.url("/popup").toString()
            val finished = AtomicInteger()
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.path) {
                            "/popup" -> {
                                html(
                                    """<title>Popup Notice</title>""" +
                                        """<body><iframe src="/inner" style="width:100%;height:400px"></iframe></body>""",
                                )
                            }

                            "/inner" -> {
                                html(
                                    """
                                    <body>
                                      <h2>Interview Guide</h2>
                                      <p>Bring student ID.</p>
                                      <form><p>secret-form</p><input type="password" value="pw"></form>
                                      <a href="/next?token=secret">Schedule</a>
                                    </body>
                                    """.trimIndent(),
                                )
                            }

                            else -> {
                                MockResponse().setResponseCode(404)
                            }
                        }
                }
            val browser = launchBrowser(address, finished, AtomicInteger())
            try {
                waitUntil(15_000) { finished.get() == 1 }
                val draft =
                    checkNotNull(
                        careerCapturedPage(
                            evaluate(browser, CAPTURE_PAGE),
                            "https://portal.test/popup?token=secret",
                        ),
                    )
                assertEquals("Popup Notice", draft.title)
                assertTrue(draft.body.contains("## Interview Guide"))
                assertTrue(draft.body.contains("Bring student ID."))
                assertFalse(draft.body.contains("secret-form"))
                assertFalse(draft.body.contains("token="))
            } finally {
                onMain { browser.dispose() }
            }
        }
    }

    @Test
    fun formResubmissionIsCancelled() {
        val dontResend = AtomicInteger()
        val resend = AtomicInteger()
        val notices = AtomicInteger()
        onMain {
            val policy = checkNotNull(CareerBrowserPolicy.create("https://portal.example.test/company/login"))
            val browser =
                CareerBrowserWebView(activity, policy, {}, { _, _ -> }, {}, {}, onResubmissionRequired = {
                    notices.incrementAndGet()
                })
            try {
                val handler =
                    Handler(Looper.getMainLooper()) { message ->
                        if (message.what == 1) dontResend.incrementAndGet() else resend.incrementAndGet()
                        true
                    }
                browser.webViewClient.onFormResubmission(
                    browser,
                    Message.obtain(handler, 1),
                    Message.obtain(handler, 2),
                )
            } finally {
                browser.dispose()
            }
        }
        waitUntil(5_000) { dontResend.get() == 1 }
        assertEquals(0, resend.get())
        assertEquals(1, notices.get())
    }

    private fun evaluate(
        browser: CareerBrowserWebView,
        script: String,
    ): String {
        val result = AtomicReference<String?>(null)
        onMain { browser.evaluateJavascript(script) { result.set(it) } }
        waitUntil(5_000) { result.get() != null }
        return checkNotNull(result.get())
    }
}
