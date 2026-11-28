package com.m57.hermescontrol.home

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException

class ManabaLoginTest {
    private val host = "manaba.hit-u.ac.jp"

    private fun httpError(
        status: Int,
        code: String,
    ): HttpException =
        HttpException(
            Response.error<Unit>(
                status,
                """{"detail":{"code":"$code"}}""".toResponseBody("application/json".toMediaType()),
            ),
        )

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

    @Test
    fun errorMessagesNeverContradictLoggedInState() {
        val loggedInMsg = manabaErrorMessage(httpError(422, "manaba_login_not_confirmed"), looksLoggedIn = true)
        assertFalse(loggedInMsg.contains("まだ manaba のホームに到達できていません"))
        assertTrue(loggedInMsg.contains("サーバー側でmanabaのログイン状態を確認できませんでした"))
        assertTrue(
            manabaErrorMessage(httpError(422, "manaba_login_not_confirmed"), looksLoggedIn = false)
                .contains("まだ manaba のホームに到達できていません"),
        )

        assertTrue(manabaErrorMessage(httpError(422, "manaba_auto_login_failed"), looksLoggedIn = false).contains("自動ログインに失敗"))
        assertTrue(manabaErrorMessage(httpError(422, "manaba_mfa_required"), looksLoggedIn = false).contains("多要素認証"))
        assertTrue(manabaErrorMessage(httpError(503, "manaba_verify_unavailable"), looksLoggedIn = true).contains("サーバー側で"))
        assertTrue(manabaErrorMessage(httpError(401, "dashboard_session_required"), looksLoggedIn = false).contains("Hermesサーバー"))
        assertTrue(manabaErrorMessage(IOException("timeout"), looksLoggedIn = false).contains("通信状態"))
    }

    @Test
    fun credentialRecordRoundTripsAndRedactsToString() {
        val creds = ManabaCredentials(host, "s12345".toCharArray(), "pw\"'\nsecret".toCharArray())
        assertEquals("ManabaCredentials([REDACTED])", creds.toString())
        val encoded = ManabaCredentialRecord.encode(creds)
        creds.close()
        assertTrue(creds.loginId.all { it == '\u0000' })
        assertTrue(creds.password.all { it == '\u0000' })

        val decoded = ManabaCredentialRecord.decode(encoded)!!
        assertEquals(host, decoded.host)
        assertEquals("s12345", decoded.loginId.concatToString())
        assertEquals("pw\"'\nsecret", decoded.password.concatToString())
        decoded.close()

        assertNull(ManabaCredentialRecord.decode(null))
        assertNull(ManabaCredentialRecord.decode("{not-json"))
        assertEquals("${"scopeA".length}:scopeA$host", ManabaCredentialRecord.key("scopeA", "MANABA.HIT-U.AC.JP"))

        ManabaCredentials(host, "u1".toCharArray(), "p\u2028\u2029x".toCharArray()).use { special ->
            val script = manabaFillScript("https://sso.auth.hit-u.ac.jp", special, autoSubmit = true)
            assertTrue(script.contains("\\u2028"))
            assertTrue(script.contains("\\u2029"))
            assertTrue(script.contains("https://sso.auth.hit-u.ac.jp"))
        }
    }
}
