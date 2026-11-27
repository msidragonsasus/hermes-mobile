package com.m57.hermescontrol.career

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CareerBrowserCredentialStoreTest {
    @Test
    fun recordRoundTripsVersionHostAndCredentialsAndWipesItsBuffers() {
        val id = "応募 id \"試験\"".toCharArray()
        val pass = "fictional\\secret\u2028".toCharArray()
        val original = CareerBrowserCredentials("portal.example.test", 7, id.copyOf(), pass.copyOf())
        val serialized = original.use(CareerBrowserCredentialRecord::encode)
        val restored = checkNotNull(CareerBrowserCredentialRecord.decode(serialized))
        restored.use {
            assertEquals("portal.example.test", it.registeredHost)
            assertEquals(7, it.version)
            assertArrayEquals(id, it.loginId)
            assertArrayEquals(pass, it.password)
            assertFalse(it.toString().contains(pass.concatToString()))
            assertTrue(it.matches("portal.example.test", 6, authoritative = false))
            assertFalse(it.matches("portal.example.test", 6, authoritative = true))
            assertFalse(it.matches("portal.example.test", 8, authoritative = true))
            assertFalse(it.matches("other.example.test", 7, authoritative = false))
        }
        assertTrue(restored.loginId.all { it == '\u0000' } && restored.password.all { it == '\u0000' })
        assertNull(CareerBrowserCredentialRecord.decode(CareerBrowserCredentialRecord.FORGOTTEN))
    }

    @Test
    fun keysSeparateCompanyProfileAndConnection() {
        val first = CareerBrowserCredentialRecord.key("server\nprofile-a", "test")
        assertNotEquals(first, CareerBrowserCredentialRecord.key("server\nprofile-b", "test"))
        assertNotEquals(first, CareerBrowserCredentialRecord.key("other\nprofile-a", "test"))
        assertNotEquals(first, CareerBrowserCredentialRecord.key("server\nprofile-a", "another"))
        assertNotEquals(CareerBrowserCredentialRecord.key("ab", "c"), CareerBrowserCredentialRecord.key("a", "bc"))
    }
}
