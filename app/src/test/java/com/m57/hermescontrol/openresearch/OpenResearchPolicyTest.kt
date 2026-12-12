package com.m57.hermescontrol.openresearch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenResearchPolicyTest {
    @Test
    fun prependsHttpsWhenSchemeOmittedAndStripsFragment() {
        val result = OpenResearchPolicy.validateUrl("  openresearch.example.com/projects#section  ")
        assertTrue(result is OpenResearchUrlResult.Valid)
        val valid = result as OpenResearchUrlResult.Valid
        assertEquals("https://openresearch.example.com/projects", valid.url.toString())
    }

    @Test
    fun rejectsBlankAndPublicHttpAndEmbeddedCredentials() {
        assertEquals(
            OpenResearchUrlResult.Invalid(OpenResearchUrlError.BLANK),
            OpenResearchPolicy.validateUrl("   "),
        )
        assertEquals(
            OpenResearchUrlResult.Invalid(OpenResearchUrlError.HTTPS_REQUIRED),
            OpenResearchPolicy.validateUrl("http://openresearch.example.com"),
        )
        assertEquals(
            OpenResearchUrlResult.Invalid(OpenResearchUrlError.CREDENTIALS_NOT_ALLOWED),
            OpenResearchPolicy.validateUrl("https://user:pass@openresearch.example.com"),
        )
    }

    @Test
    fun allowsPrivateLanAndTailscaleHttpForLocalFallback() {
        assertTrue(OpenResearchPolicy.validateUrl("http://100.92.109.109:4799") is OpenResearchUrlResult.Valid)
        assertTrue(OpenResearchPolicy.validateUrl("http://192.168.0.11:4799") is OpenResearchUrlResult.Valid)
        assertTrue(OpenResearchPolicy.validateUrl("http://127.0.0.1:4799") is OpenResearchUrlResult.Valid)
    }

    @Test
    fun allowsConfiguredOriginAndCloudflareAccessButIsolatesExternalLinks() {
        val policy = OpenResearchPolicy.create("https://openresearch.example.com")
        assertNotNull(policy)
        requireNotNull(policy)

        assertTrue(policy.allowsInWebView("https://openresearch.example.com/"))
        assertTrue(policy.isOpenResearchOrigin("https://openresearch.example.com/projects/123"))
        assertTrue(policy.allowsInWebView("https://openresearch.example.com/projects/123"))
        assertTrue(
            policy.allowsInWebView(
                "https://myteam.cloudflareaccess.com/cdn-cgi/access/login/openresearch.example.com",
            ),
        )
        assertFalse(
            policy.isOpenResearchOrigin(
                "https://myteam.cloudflareaccess.com/cdn-cgi/access/login/openresearch.example.com",
            ),
        )
        assertTrue(policy.isCloudflareAccess("https://myteam.cloudflareaccess.com/cdn-cgi/access/login"))

        assertFalse(policy.allowsInWebView("http://openresearch.example.com/"))
        assertFalse(policy.allowsInWebView("https://openresearch.example.com:8443/"))
        assertFalse(policy.allowsInWebView("https://arxiv.org/abs/2501.00001"))
        assertFalse(policy.allowsInWebView("https://evilcloudflareaccess.com/login"))
        assertFalse(policy.allowsInWebView("file:///etc/hosts"))

        assertTrue(policy.isExternalHttpUrl("https://arxiv.org/abs/2501.00001"))
        assertFalse(policy.isExternalHttpUrl("https://openresearch.example.com/runs"))
        assertFalse(policy.isExternalHttpUrl("javascript:alert(1)"))
    }

    @Test
    fun disablesCloudflareAccessAllowlistWhenBaseIsPrivateHttp() {
        val policy = requireNotNull(OpenResearchPolicy.create("http://100.92.109.109:4799"))
        assertTrue(policy.allowsInWebView("http://100.92.109.109:4799/projects"))
        assertFalse(policy.allowsInWebView("https://myteam.cloudflareaccess.com/login"))
    }
}
