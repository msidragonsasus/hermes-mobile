package com.m57.hermescontrol.openresearch

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class OpenResearchUrlError {
    BLANK,
    INVALID_URL,
    CREDENTIALS_NOT_ALLOWED,
    HTTPS_REQUIRED,
}

internal sealed interface OpenResearchUrlResult {
    data class Valid(
        val url: HttpUrl,
    ) : OpenResearchUrlResult

    data class Invalid(
        val reason: OpenResearchUrlError,
    ) : OpenResearchUrlResult
}

/**
 * Isolated WebView navigation policy (MINIAPP_PLATFORM.md Tier C) for the temporary
 * OpenResearch host. Keeps navigation scoped to the configured OpenResearch origin plus
 * Cloudflare Access login pages (`*.cloudflareaccess.com`) when using HTTPS.
 */
internal class OpenResearchPolicy private constructor(
    val baseUrl: HttpUrl,
) {
    val displayOrigin: String =
        baseUrl
            .newBuilder()
            .encodedPath("/")
            .query(null)
            .fragment(null)
            .build()
            .toString()
            .removeSuffix("/")

    fun allowsInWebView(candidate: String?): Boolean {
        val url = parseWithoutCredentials(candidate) ?: return false
        if (matchesOrigin(url, baseUrl)) return true
        if (baseUrl.isHttps && isCloudflareAccessUrl(url)) return true
        return false
    }

    fun isOpenResearchOrigin(candidate: String?): Boolean {
        val url = parseWithoutCredentials(candidate) ?: return false
        return matchesOrigin(url, baseUrl)
    }

    fun isExternalHttpUrl(candidate: String?): Boolean {
        val url = parseWithoutCredentials(candidate) ?: return false
        return !allowsInWebView(url.toString())
    }

    fun isCloudflareAccess(candidate: String?): Boolean {
        val url = parseWithoutCredentials(candidate) ?: return false
        return isCloudflareAccessUrl(url)
    }

    companion object {
        fun create(raw: String?): OpenResearchPolicy? =
            when (val result = validateUrl(raw.orEmpty())) {
                is OpenResearchUrlResult.Valid -> OpenResearchPolicy(result.url)
                is OpenResearchUrlResult.Invalid -> null
            }

        fun validateUrl(raw: String): OpenResearchUrlResult {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return OpenResearchUrlResult.Invalid(OpenResearchUrlError.BLANK)
            val withScheme =
                if (trimmed.contains("://")) {
                    trimmed
                } else {
                    "https://$trimmed"
                }
            val parsed =
                withScheme.toHttpUrlOrNull()
                    ?: return OpenResearchUrlResult.Invalid(OpenResearchUrlError.INVALID_URL)
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
                return OpenResearchUrlResult.Invalid(OpenResearchUrlError.CREDENTIALS_NOT_ALLOWED)
            }
            if (!parsed.isHttps && !isTrustedPrivateHttpHost(parsed.host)) {
                return OpenResearchUrlResult.Invalid(OpenResearchUrlError.HTTPS_REQUIRED)
            }
            val normalized =
                parsed
                    .newBuilder()
                    .fragment(null)
                    .build()
            return OpenResearchUrlResult.Valid(normalized)
        }

        internal fun isCloudflareAccessUrl(url: HttpUrl): Boolean {
            if (!url.isHttps || url.port != 443) return false
            val host = url.host.lowercase()
            return host == "cloudflareaccess.com" || host.endsWith(".cloudflareaccess.com")
        }

        internal fun isTrustedPrivateHttpHost(host: String): Boolean {
            val lower = host.lowercase()
            if (lower == "localhost" || lower == "127.0.0.1" || lower == "::1") return true
            val octets = lower.split(".")
            if (octets.size != 4) return false
            val nums = octets.map { it.toIntOrNull() ?: return false }
            if (nums.any { it !in 0..255 }) return false
            val a = nums[0]
            val b = nums[1]
            return a == 10 ||
                (a == 172 && b in 16..31) ||
                (a == 192 && b == 168) ||
                (a == 100 && b in 64..127)
        }

        private fun matchesOrigin(
            candidate: HttpUrl,
            target: HttpUrl,
        ): Boolean = candidate.scheme == target.scheme && candidate.host == target.host && candidate.port == target.port

        private fun parseWithoutCredentials(candidate: String?): HttpUrl? =
            candidate
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.toHttpUrlOrNull()
                ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    }
}
