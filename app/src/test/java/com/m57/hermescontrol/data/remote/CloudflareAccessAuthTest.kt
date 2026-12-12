package com.m57.hermescontrol.data.remote

import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudflareAccessAuthTest {
    private val creds = CloudflareAccessCredentials("test-client-id.access", "test-client-secret-value")
    private val httpsBase = "https://hermes.example.test/".toHttpUrl()
    private val prefixedBase = "https://hermes.example.test/hermes/".toHttpUrl()

    private fun runInterceptor(
        interceptor: CloudflareAccessInterceptor,
        request: Request,
    ): Request {
        val captured = slot<Request>()
        val chain = mockk<Interceptor.Chain>()
        every { chain.request() } returns request
        every { chain.proceed(capture(captured)) } answers {
            Response
                .Builder()
                .request(captured.captured)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .build()
        }
        interceptor.intercept(chain)
        return captured.captured
    }

    @Test
    fun credentialsRedactValuesAndDetectPartialInput() {
        assertFalse(creds.toString().contains(creds.clientId))
        assertFalse(creds.toString().contains(creds.clientSecret))
        assertNull(CloudflareAccessCredentials.ofOrNull("id-only", ""))
        assertNull(CloudflareAccessCredentials.ofOrNull("", "secret-only"))
        assertTrue(CloudflareAccessCredentials.isPartial("id-only", ""))
        assertTrue(CloudflareAccessCredentials.isPartial("", "secret-only"))
        assertFalse(CloudflareAccessCredentials.isPartial("", ""))
        assertFalse(CloudflareAccessCredentials.isPartial("id", "secret"))
    }

    @Test
    fun matchesSecureHermesOriginEnforcesHttpsHostPortAndPrefix() {
        assertTrue("https://hermes.example.test/api/status".toHttpUrl().matchesSecureHermesOrigin(httpsBase))
        assertTrue("https://hermes.example.test/hermes/api/ws".toHttpUrl().matchesSecureHermesOrigin(prefixedBase))
        assertFalse("https://hermes.example.test/other/api/ws".toHttpUrl().matchesSecureHermesOrigin(prefixedBase))
        assertFalse("http://hermes.example.test/api/status".toHttpUrl().matchesSecureHermesOrigin(httpsBase))
        assertFalse(
            "http://hermes.example.test/api/status"
                .toHttpUrl()
                .matchesSecureHermesOrigin("http://hermes.example.test/".toHttpUrl()),
        )
        assertFalse("https://hermes.example.test:8443/api/status".toHttpUrl().matchesSecureHermesOrigin(httpsBase))
        assertFalse("https://other.example.test/api/status".toHttpUrl().matchesSecureHermesOrigin(httpsBase))
    }

    @Test
    fun interceptorAttachesHeadersOnlyOnMatchingHttpsHermesOrigin() {
        val interceptor = CloudflareAccessInterceptor({ httpsBase }, { creds })

        val matching =
            runInterceptor(
                interceptor,
                Request.Builder().url("https://hermes.example.test/api/sessions").build(),
            )
        assertEquals(creds.clientId, matching.header(CloudflareAccessCredentials.HEADER_CLIENT_ID))
        assertEquals(creds.clientSecret, matching.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET))

        val wsMatching =
            runInterceptor(
                interceptor,
                Request.Builder().url("wss://hermes.example.test/api/ws?ticket=abc").build(),
            )
        assertEquals(creds.clientId, wsMatching.header(CloudflareAccessCredentials.HEADER_CLIENT_ID))
        assertEquals(creds.clientSecret, wsMatching.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET))

        val thirdParty =
            runInterceptor(
                interceptor,
                Request
                    .Builder()
                    .url("https://cdn.other.example.test/image.png")
                    .header(CloudflareAccessCredentials.HEADER_CLIENT_ID, "stale")
                    .header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET, "stale")
                    .build(),
            )
        assertNull(thirdParty.header(CloudflareAccessCredentials.HEADER_CLIENT_ID))
        assertNull(thirdParty.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET))
    }

    @Test
    fun interceptorNeverSendsHeadersOverCleartextHttp() {
        val httpBase = "http://100.64.10.20:9119/".toHttpUrl()
        val interceptor = CloudflareAccessInterceptor({ httpBase }, { creds })

        val cleartext =
            runInterceptor(
                interceptor,
                Request.Builder().url("http://100.64.10.20:9119/api/status").build(),
            )
        assertNull(cleartext.header(CloudflareAccessCredentials.HEADER_CLIENT_ID))
        assertNull(cleartext.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET))
    }

    @Test
    fun interceptorUsesExplicitRequestTagOnlyForTaggedOrigin() {
        val interceptor = CloudflareAccessInterceptor({ null }, { null })
        val candidateBase = "https://new.example.test/".toHttpUrl()

        val taggedMatching =
            runInterceptor(
                interceptor,
                Request
                    .Builder()
                    .url("https://new.example.test/api/status")
                    .tagCloudflareAccess(candidateBase, creds)
                    .build(),
            )
        assertEquals(creds.clientId, taggedMatching.header(CloudflareAccessCredentials.HEADER_CLIENT_ID))
        assertEquals(creds.clientSecret, taggedMatching.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET))

        val taggedRedirected =
            runInterceptor(
                interceptor,
                Request
                    .Builder()
                    .url("https://redirected.example.test/api/status")
                    .tagCloudflareAccess(candidateBase, creds)
                    .build(),
            )
        assertNull(taggedRedirected.header(CloudflareAccessCredentials.HEADER_CLIENT_ID))
        assertNull(taggedRedirected.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET))
    }

    @Test
    fun videoHeaderHelperRespectsHttpsOriginScope() {
        val allowed = cloudflareAccessHeadersFor("https://hermes.example.test/media/1.mp4", { httpsBase }, { creds })
        assertEquals(
            mapOf(
                CloudflareAccessCredentials.HEADER_CLIENT_ID to creds.clientId,
                CloudflareAccessCredentials.HEADER_CLIENT_SECRET to creds.clientSecret,
            ),
            allowed,
        )
        assertTrue(
            cloudflareAccessHeadersFor("https://foreign.example.test/media/1.mp4", { httpsBase }, { creds }).isEmpty(),
        )
        assertTrue(
            cloudflareAccessHeadersFor("http://hermes.example.test/media/1.mp4", { httpsBase }, { creds }).isEmpty(),
        )
    }

    @Test
    fun webSocketClientRegistersCloudflareAccessAsApplicationInterceptor() {
        val wsClient = OkHttpProvider.configureWebSocket(okhttp3.OkHttpClient.Builder()).build()
        assertTrue(wsClient.interceptors.any { it is CloudflareAccessInterceptor })
    }
}
