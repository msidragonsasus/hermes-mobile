package com.m57.hermescontrol.career

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Chromium handles web requests. Other schemes stay outside this browser. */
internal class CareerBrowserPolicy private constructor(
    val loginUrl: HttpUrl,
) {
    fun allowsNavigation(value: String?): Boolean = parse(value) != null

    companion object {
        fun create(value: String?): CareerBrowserPolicy? =
            parse(value)?.let { CareerBrowserPolicy(it.newBuilder().fragment(null).build()) }

        fun parse(value: String?): HttpUrl? =
            value?.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() }

        fun allowsPage(value: String?): Boolean = value == "about:blank" || parse(value) != null
    }
}

internal fun HttpUrl.browserOrigin(): String =
    newBuilder()
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()
        .removeSuffix("/")

internal fun careerBrowserDisplayOrigin(value: String?): String? = CareerBrowserPolicy.parse(value)?.browserOrigin()

internal fun careerBrowserAllowsAutomaticFill(
    registeredHost: String,
    page: HttpUrl,
): Boolean = page.isHttps && page.host == registeredHost
