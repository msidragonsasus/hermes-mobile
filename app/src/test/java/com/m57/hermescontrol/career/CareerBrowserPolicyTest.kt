package com.m57.hermescontrol.career

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CareerBrowserPolicyTest {
    @Test
    fun webNavigationAcceptsRedirectTargetsAcrossSchemesHostsAndPorts() {
        listOf(
            "https://recruit.disco.co.jp/mypage/common/information/dpass",
            "https://identity.example.test/sso?return=https%3A%2F%2Fportal.example.test",
            "http://localhost:8080/",
            "https://portal.example.test:8443/login",
            "https://portal.example.test/file%2Fname",
        ).forEach { assertTrue(it, CareerBrowserPolicy.allowsPage(it)) }
    }

    @Test
    fun nonWebTopLevelNavigationsAreIgnoredExceptBlankPopup() {
        listOf(
            "file:///data/local/tmp/page.html",
            "content://com.example/documents/1",
            "javascript:alert(1)",
            "data:text/html,example",
            "blob:https://portal.example.test/1",
            "intent://example/#Intent;scheme=foo;end",
            "tel:1234",
            "mailto:test@example.test",
            "ftp://example.test/",
            "https://username:password@portal.example.test/",
        ).forEach { assertFalse(it, CareerBrowserPolicy.allowsPage(it)) }
        assertTrue(CareerBrowserPolicy.allowsPage("about:blank"))
        assertNull(CareerBrowserPolicy.create("about:blank"))
    }

    @Test
    fun originShowsHttpAndPortsWithoutPageSecrets() {
        assertEquals(
            "http://portal.example.test:8080",
            careerBrowserDisplayOrigin("http://portal.example.test:8080/p?token=x#a"),
        )
        assertEquals("https://portal.example.test", careerBrowserDisplayOrigin("https://portal.example.test:443/p"))
        assertNull(careerBrowserDisplayOrigin("about:blank"))
    }
}
