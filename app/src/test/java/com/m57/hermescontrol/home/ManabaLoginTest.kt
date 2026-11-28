package com.m57.hermescontrol.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManabaLoginTest {
    private val host = "manaba.hit-u.ac.jp"

    @Test
    fun onlySignedInManabaPagesWithoutPasswordFieldsCount() {
        assertTrue(manabaLooksLoggedIn(host, "https://manaba.hit-u.ac.jp/ct/home", hasPasswordInput = false))
        assertFalse(manabaLooksLoggedIn(host, "https://manaba.hit-u.ac.jp/ct/home", hasPasswordInput = true))
        assertFalse(manabaLooksLoggedIn(host, "https://idp.hit-u.ac.jp/idp/profile/SAML2", hasPasswordInput = false))
        assertFalse(manabaLooksLoggedIn(host, "https://manaba.hit-u.ac.jp/login", hasPasswordInput = false))
        assertFalse(manabaLooksLoggedIn(host, "http://manaba.hit-u.ac.jp/ct/home", hasPasswordInput = false))
        assertFalse(manabaLooksLoggedIn(host, null, hasPasswordInput = false))
    }

    @Test
    fun cookieHeadersBecomeDeduplicatedHostScopedPayloads() {
        val cookies =
            manabaCookiesFromHeaders(
                host,
                listOf("sessionid=abc; lang=ja", null, "sessionid=other; token=a=b", "broken; =x"),
            )
        assertEquals(listOf("sessionid", "lang", "token"), cookies.map { it.name })
        assertEquals("abc", cookies.first().value)
        assertEquals("a=b", cookies.last().value)
        assertTrue(cookies.all { it.domain == host && it.secure && it.path == "/" })
        assertFalse(cookies.toString().contains("abc"))
    }

    @Test
    fun startUrlIsHttpsOnly() {
        assertEquals(MANABA_DEFAULT_URL, manabaStartUrl(null))
        assertEquals(MANABA_DEFAULT_URL, manabaStartUrl("http://manaba.example.ac.jp/ct/home"))
        assertEquals(MANABA_DEFAULT_URL, manabaStartUrl("https://user:pw@manaba.example.ac.jp/ct/home"))
        assertEquals("https://manaba.example.ac.jp/ct/home", manabaStartUrl(" https://manaba.example.ac.jp/ct/home "))
    }
}
