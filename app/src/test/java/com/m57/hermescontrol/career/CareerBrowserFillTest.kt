package com.m57.hermescontrol.career

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CareerBrowserFillTest {
    @Test
    fun automaticFillRequiresTheRegisteredHttpsHost() {
        val host = "portal.example.test"
        assertTrue(careerBrowserAllowsAutomaticFill(host, "https://PORTAL.example.test/other/password".toHttpUrl()))
        assertTrue(careerBrowserAllowsAutomaticFill(host, "https://portal.example.test:8443/login".toHttpUrl()))
        listOf(
            "http://portal.example.test/login",
            "https://login.portal.example.test/",
            "https://other.example.test/",
            "https://portal.example.test.attacker.example/",
        ).forEach { assertFalse(it, careerBrowserAllowsAutomaticFill(host, it.toHttpUrl())) }
    }

    @Test
    fun javascriptStringsPreserveQuotesSlashesAndControlCharacters() {
        val synthetic = "\"\\'\n\r\t\b\u0000\u2028\u2029募集😀\"); alert(1); //"
        val quoted = careerBrowserJsString(synthetic)
        assertFalse('\u2028' in quoted || '\u2029' in quoted || '\n' in quoted)
        assertEquals(synthetic, Json.parseToJsonElement(quoted).jsonPrimitive.content)
        CareerBrowserCredentials("portal.example.test", 3, synthetic.toCharArray(), synthetic.toCharArray()).use {
            val script = careerBrowserFillScript("https://portal.example.test", it, overwrite = false)
            assertEquals(2, script.windowed(quoted.length).count { literal -> literal == quoted })
        }
    }
}
