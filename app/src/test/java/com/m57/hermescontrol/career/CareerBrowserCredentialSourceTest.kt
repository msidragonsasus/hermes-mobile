package com.m57.hermescontrol.career

import android.webkit.WebView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.m57.hermescontrol.data.local.AuthManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Executors

@OptIn(ExperimentalCoroutinesApi::class)
class CareerBrowserCredentialSourceTest {
    private val dispatcher = StandardTestDispatcher()
    private val client = mockk<OkHttpClient>(relaxed = true)
    private val call = mockk<Call>(relaxed = true)
    private val callback = slot<Callback>()
    private val request = slot<Request>()
    private val base = MutableStateFlow("https://gateway.example.test/")
    private val profile = MutableStateFlow<String?>("phone")
    private val policy = checkNotNull(CareerBrowserPolicy.create("https://portal.example.test/company/login"))

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
        mockkObject(AuthManager)
        every { AuthManager.getBaseUrl() } answers { base.value }
        every { AuthManager.baseUrlFlow } returns base
        every { AuthManager.activeProfileId } returns profile
        every { AuthManager.selectedProfileFlow } returns profile
        every { AuthManager.isGatedMode() } returns true
        every { AuthManager.getSessionCookie() } returns "fixture-session"
        every { client.newCall(capture(request)) } returns call
        every { call.enqueue(capture(callback)) } returns Unit
    }

    @After
    fun cleanup() {
        unmockkObject(AuthManager)
        Dispatchers.resetMain()
    }

    private fun source() = CareerBrowserCredentialSource(careerScope(), ioDispatcher = dispatcher) { client }

    private fun grant(
        expiresIn: Int = 60,
        requiresConfirmation: Boolean = true,
    ) = respond(
        extra = ",\"approval_id\":\"${"a".repeat(
            64,
        )}\",\"expires_in\":$expiresIn,\"requires_confirmation\":$requiresConfirmation",
    )

    private fun respond(
        company: String = "dummy-company",
        extra: String = "",
        login: String? = "dummy-id",
        versionJson: String = "1",
    ) {
        val id = login?.let { "\"$it\"" } ?: "null"
        val json = """{"company_id":"$company","profile":"default","connection_version":$versionJson,
            "url":"https://portal.example.test/company/login","login_id":$id,"password":"dummy-password"$extra} """
        callback.captured.onResponse(
            call,
            Response
                .Builder()
                .request(request.captured)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(json.toResponseBody())
                .build(),
        )
    }

    private fun respondLogin(
        company: String = "dummy-company",
        returnedProfile: String = "default",
        version: String = "1",
        extra: String = "",
        url: String = "https://portal.example.test/company/login",
        status: Int = 200,
    ) {
        val body = """{"company_id":"$company","profile":"$returnedProfile","connection_version":$version,
            "url":"$url","login_id":"dummy-readable-id"$extra}"""
        callback.captured.onResponse(
            call,
            Response
                .Builder()
                .request(request.captured)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("fixture")
                .body(body.toResponseBody())
                .build(),
        )
    }

    @Test
    fun savedLoginUsesPasswordFreeEndpointAndReturnsPlainId() =
        runTest(dispatcher) {
            val operation = async { source().savedLoginId("dummy-company", 1, policy) }
            advanceUntilIdle()
            assertEquals("/api/plugins/career/mypage/login-id", request.captured.url.encodedPath)
            assertEquals("no-store", request.captured.header("Cache-Control"))
            respondLogin()
            advanceUntilIdle()
            assertEquals("dummy-readable-id", operation.await())
        }

    @Test
    fun savedLoginRejectsWrongCompanyProfileVersionAndPasswordBearingReply() =
        runTest(dispatcher) {
            val replies: List<() -> Unit> =
                listOf(
                    { respondLogin(company = "other") },
                    { respondLogin(returnedProfile = "other") },
                    { respondLogin(version = "2") },
                    { respondLogin(url = "https://other.example.test/login") },
                    { respondLogin(version = "\"1\"") },
                    { respondLogin(extra = ",\"password\":\"must-not-display\"") },
                    { respondLogin(status = 404) },
                    { respondLogin(status = 503) },
                )
            for (reply in replies) {
                val operation = async { source().savedLoginId("dummy-company", 1, policy) }
                advanceUntilIdle()
                reply()
                advanceUntilIdle()
                assertEquals(null, operation.await())
            }
        }

    @Test
    fun savedLoginRejectsConnectionSwitchBeforeReply() =
        runTest(dispatcher) {
            val operation = async { source().savedLoginId("dummy-company", 1, policy) }
            advanceUntilIdle()
            base.value = "https://other-gateway.example.test/"
            respondLogin()
            advanceUntilIdle()
            assertEquals(null, operation.await())
        }

    @Test
    fun savedLoginRejectsAccountSessionSwitchOnSameProfile() =
        runTest(dispatcher) {
            val operation = async { source().savedLoginId("dummy-company", 1, policy) }
            advanceUntilIdle()
            every { AuthManager.getSessionCookie() } returns "different-fixture-session"
            respondLogin()
            advanceUntilIdle()
            assertEquals(null, operation.await())
        }

    @Test
    fun savedLoginCancellationDiscardsLateResponse() =
        runTest(dispatcher) {
            val operation = async { source().savedLoginId("dummy-company", 1, policy) }
            advanceUntilIdle()
            operation.cancel()
            advanceUntilIdle()
            respondLogin()
            advanceUntilIdle()
            assertTrue(operation.isCancelled)
            verify(atLeast = 1) { call.cancel() }
        }

    @Test
    fun validReplyIsUsedTransientlyThenOwnedBuffersAreWiped() =
        runTest(dispatcher) {
            var retained: CareerBrowserCredentials? = null
            val operation =
                async {
                    source().importCredentials("dummy-company", 1, policy) {
                        retained = it
                        true
                    }
                }
            advanceUntilIdle()
            grant()
            advanceUntilIdle()
            respond()
            advanceUntilIdle()
            assertTrue(operation.await())
            assertTrue(checkNotNull(retained).password.all { it == '\u0000' })
            assertFalse(
                request.captured.url
                    .toString()
                    .contains("dummy-password"),
            )
            assertEquals(null, request.captured.header("Authorization"))
        }

    @Test
    fun foreignReplyAndOversizedReplyCannotReachTheBrowser() =
        runTest(dispatcher) {
            var invoked = false
            val foreign =
                async {
                    source().importCredentials("dummy-company", 1, policy) {
                        invoked = true
                        true
                    }
                }
            advanceUntilIdle()
            grant()
            advanceUntilIdle()
            respond(company = "other-company")
            advanceUntilIdle()
            assertFalse(foreign.await())
            val oversized =
                async {
                    source().importCredentials("dummy-company", 1, policy) {
                        invoked = true
                        true
                    }
                }
            advanceUntilIdle()
            grant()
            advanceUntilIdle()
            respond(extra = ",\"padding\":\"${"x".repeat(17_000)}\"")
            advanceUntilIdle()
            assertFalse(oversized.await())
            assertFalse(invoked)
        }

    @Test
    fun leavingCancelsNetworkAndLateReplyCannotFill() =
        runTest(dispatcher) {
            var invoked = false
            val operation =
                async {
                    source().importCredentials("dummy-company", 1, policy) {
                        invoked = true
                        true
                    }
                }
            advanceUntilIdle()
            operation.cancel()
            advanceUntilIdle()
            verify(atLeast = 1) { call.cancel() }
            respond()
            advanceUntilIdle()
            assertFalse(invoked)
        }

    @Test
    fun rejectedActionAndJsonNullAreNotSuccessfulInput() =
        runTest(dispatcher) {
            val rejected = async { source().importCredentials("dummy-company", 1, policy) { false } }
            advanceUntilIdle()
            grant()
            advanceUntilIdle()
            respond()
            advanceUntilIdle()
            assertFalse(rejected.await())
            val nullValue =
                async { source().importCredentials("dummy-company", 1, policy) { error("must not fill null") } }
            advanceUntilIdle()
            grant()
            advanceUntilIdle()
            respond(login = null)
            advanceUntilIdle()
            assertFalse(nullValue.await())
        }

    @Test
    fun quotedNullBooleanAndFractionalConnectionVersionsAreRejected() =
        runTest(dispatcher) {
            for (versionJson in listOf("\"1\"", "null", "true", "1.0")) {
                val operation =
                    async { source().importCredentials("dummy-company", 1, policy) { error("must not fill") } }
                advanceUntilIdle()
                grant()
                advanceUntilIdle()
                respond(versionJson = versionJson)
                advanceUntilIdle()
                assertFalse(operation.await())
            }
        }

    @Test
    fun confirmationPreparationCannotRetrieveCredentialsAndRejectsForeignTarget() =
        runTest(dispatcher) {
            val operation = async { source().prepare("dummy-company", 1, policy) }
            advanceUntilIdle()
            assertTrue(
                request.captured.url.encodedPath
                    .endsWith("/browser-access/prepare"),
            )
            assertEquals("once", request.captured.header("X-Hermes-Browser-Consent"))
            respond(company = "other-company", extra = ",\"approval_id\":\"${"a".repeat(64)}\",\"expires_in\":60")
            advanceUntilIdle()
            assertEquals(null, operation.await())
        }

    @Test
    fun validGrantIsUsedOnceAndAnExpiredGrantCannotStartCredentialRequest() =
        runTest(dispatcher) {
            val expired = async { source().importCredentials("dummy-company", 1, policy) { error("must not save") } }
            advanceUntilIdle()
            grant(expiresIn = 0)
            advanceUntilIdle()
            assertFalse(expired.await())
            verify(exactly = 1) { client.newCall(any()) }

            val operation = async { source().importCredentials("dummy-company", 1, policy) { true } }
            advanceUntilIdle()
            grant(requiresConfirmation = false)
            advanceUntilIdle()
            val body = okio.Buffer()
            request.captured.body?.writeTo(body)
            val payload = body.readUtf8()
            assertTrue(payload.contains("\"approval_id\":\"${"a".repeat(64)}\""))
            assertTrue(payload.contains("\"consent_mode\":\"use_target\""))
            respond()
            advanceUntilIdle()
            assertTrue(operation.await())
            verify(exactly = 3) { client.newCall(any()) }
        }

    @Test
    fun sessionChangeBeforeGrantPreventsCredentialRequest() =
        runTest(dispatcher) {
            val operation = async { source().importCredentials("dummy-company", 1, policy) { error("must not save") } }
            advanceUntilIdle()
            every { AuthManager.getSessionCookie() } returns "different-fixture-session"
            grant()
            advanceUntilIdle()
            assertFalse(operation.await())
            verify(exactly = 1) { client.newCall(any()) }
        }

    @Test
    fun onStopCancelsWithoutDisposalAndDestroyDetachesBeforeDisposal() {
        val browser = mockk<CareerBrowserWebView>(relaxed = true)
        val owner = mockk<LifecycleOwner>()
        var current: CareerBrowserWebView? = browser
        var cancelled = false
        every { browser.dispose() } answers {
            assertTrue(cancelled)
            assertEquals(null, current)
        }
        val observer =
            careerBrowserLifecycleObserver(
                pauseSession = { cancelled = true },
                resumeSession = {},
                disposeSession = {
                    cancelled = true
                    current.also { current = null }?.dispose()
                },
            )
        observer.onStateChanged(owner, Lifecycle.Event.ON_START)
        verify(exactly = 0) { browser.dispose() }
        observer.onStateChanged(owner, Lifecycle.Event.ON_PAUSE)
        assertTrue(cancelled)
        assertEquals(browser, current)
        observer.onStateChanged(owner, Lifecycle.Event.ON_STOP)
        assertEquals(browser, current)
        verify(exactly = 0) { browser.dispose() }
        observer.onStateChanged(owner, Lifecycle.Event.ON_DESTROY)
        assertEquals(null, current)
        verify(exactly = 1) { browser.dispose() }
    }

    @Test
    fun connectionChangeFailsClosed() =
        runTest(dispatcher) {
            var invoked = false
            val operation =
                async {
                    source().importCredentials("dummy-company", 1, policy) {
                        invoked = true
                        true
                    }
                }
            advanceUntilIdle()
            grant()
            advanceUntilIdle()
            base.value = "https://other-gateway.example.test/"
            respond()
            advanceUntilIdle()
            assertFalse(operation.await())
            assertFalse(invoked)
        }

    @Test
    fun rapidReentryWaitsForCookieCleanupAndDisposalRemovesQueuedView() {
        val first = mockk<WebView>()
        val second = mockk<WebView>()
        val cancelled = mockk<WebView>()
        val order = mutableListOf<Int>()
        try {
            CareerBrowserLease.acquire(first) { order += 1 }
            CareerBrowserLease.acquire(cancelled) { order += 99 }
            CareerBrowserLease.acquire(second) { order += 2 }
            assertEquals(listOf(1), order)
            CareerBrowserLease.cancel(cancelled)
            CareerBrowserLease.release(first)
            assertEquals(listOf(1, 2), order)
        } finally {
            CareerBrowserLease.cancel(cancelled)
            CareerBrowserLease.cancel(second)
            CareerBrowserLease.release(first)
            CareerBrowserLease.release(second)
        }
    }

    @Test
    fun httpsRequestAndSocketEvictionRunOnIoDispatcherNotCallerThread() {
        val ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "career-cred-io-test")
            }
        val ioDisp = ioExecutor.asCoroutineDispatcher()
        val evictionThreads = mutableListOf<String>()
        val pool = mockk<ConnectionPool>(relaxed = true)
        every { pool.evictAll() } answers {
            // Strip the " @coroutine#N" suffix added in coroutine debug mode.
            evictionThreads += Thread.currentThread().name.substringBefore(" @")
        }
        val customClient = mockk<OkHttpClient>(relaxed = true)
        val customCall = mockk<Call>(relaxed = true)
        val capturedRequest = slot<Request>()
        every { customClient.connectionPool } returns pool
        every { customClient.newCall(capture(capturedRequest)) } returns customCall
        every { customCall.enqueue(any()) } answers {
            val cb = firstArg<Callback>()
            val body =
                """{"company_id":"dummy-company","profile":"default","connection_version":1,
                "url":"https://portal.example.test/company/login","login_id":"dummy-readable-id"}"""
            cb.onResponse(
                customCall,
                Response
                    .Builder()
                    .request(capturedRequest.captured)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody())
                    .build(),
            )
        }
        try {
            val callerThread = Thread.currentThread().name
            val login =
                kotlinx.coroutines.runBlocking {
                    CareerBrowserCredentialSource(careerScope(), ioDispatcher = ioDisp) { customClient }
                        .savedLoginId("dummy-company", 1, policy)
                }
            assertEquals("dummy-readable-id", login)
            assertEquals(listOf("career-cred-io-test"), evictionThreads)
            assertFalse(evictionThreads.contains(callerThread))
        } finally {
            ioDisp.close()
            ioExecutor.shutdownNow()
        }
    }
}
