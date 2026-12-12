package com.m57.hermescontrol.data.remote

import com.m57.hermescontrol.data.local.AuthManager
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * Per-connection Cloudflare Access Service Token credentials.
 *
 * Security invariants:
 * - Never sent over cleartext HTTP (`https` only).
 * - Never sent to third-party origins: request scheme, host, port, and configured
 *   reverse-proxy path prefix must match the target Hermes endpoint.
 * - Never logged or exposed by [toString].
 */
data class CloudflareAccessCredentials(
    val clientId: String,
    val clientSecret: String,
) {
    val isComplete: Boolean
        get() = clientId.isNotBlank() && clientSecret.isNotBlank()

    override fun toString(): String = "CloudflareAccessCredentials(redacted)"

    companion object {
        const val HEADER_CLIENT_ID = "CF-Access-Client-Id"
        const val HEADER_CLIENT_SECRET = "CF-Access-Client-Secret"

        fun ofOrNull(
            clientId: String?,
            clientSecret: String?,
        ): CloudflareAccessCredentials? {
            val id = clientId?.trim().orEmpty()
            val secret = clientSecret?.trim().orEmpty()
            return if (id.isNotEmpty() && secret.isNotEmpty()) {
                CloudflareAccessCredentials(id, secret)
            } else {
                null
            }
        }

        fun isPartial(
            clientId: String?,
            clientSecret: String?,
        ): Boolean = clientId?.trim().orEmpty().isNotEmpty() != clientSecret?.trim().orEmpty().isNotEmpty()
    }
}

/**
 * Per-request override used while probing or authenticating against a candidate or
 * inactive connection profile before it becomes the active [AuthManager] endpoint.
 */
internal data class CloudflareAccessTarget(
    val endpoint: HttpUrl,
    val credentials: CloudflareAccessCredentials,
)

/**
 * True only when both URLs use HTTPS on the exact same host/port and this request's
 * path stays within [endpoint]'s configured base path prefix.
 */
internal fun HttpUrl.matchesSecureHermesOrigin(endpoint: HttpUrl?): Boolean {
    if (endpoint == null || !endpoint.isHttps || !isHttps) return false
    if (host != endpoint.host || port != endpoint.port) return false
    val prefix = endpoint.encodedPath
    return encodedPath == prefix ||
        encodedPath.startsWith(prefix) ||
        encodedPath == prefix.removeSuffix("/")
}

internal fun Request.Builder.tagCloudflareAccess(
    endpoint: HttpUrl,
    credentials: CloudflareAccessCredentials?,
): Request.Builder =
    if (endpoint.isHttps && credentials?.isComplete == true) {
        tag(CloudflareAccessTarget::class.java, CloudflareAccessTarget(endpoint, credentials))
    } else {
        this
    }

/**
 * Network-layer interceptor that injects Cloudflare Access Service Token headers on
 * verified HTTPS requests targeting the configured Hermes endpoint and strips them on
 * any other origin (including cross-origin redirects).
 */
internal class CloudflareAccessInterceptor(
    private val endpointProvider: () -> HttpUrl? = {
        runCatching { AuthManager.getBaseUrl().toHttpUrlOrNull() }.getOrNull()
    },
    private val credentialsProvider: () -> CloudflareAccessCredentials? = {
        runCatching { AuthManager.getCloudflareAccessCredentials() }.getOrNull()
    },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val explicit = request.tag(CloudflareAccessTarget::class.java)
        val endpoint = explicit?.endpoint ?: endpointProvider()
        val credentials = explicit?.credentials ?: credentialsProvider()
        val updated =
            if (credentials?.isComplete == true && request.url.matchesSecureHermesOrigin(endpoint)) {
                request
                    .newBuilder()
                    .header(CloudflareAccessCredentials.HEADER_CLIENT_ID, credentials.clientId)
                    .header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET, credentials.clientSecret)
                    .build()
            } else if (
                request.header(CloudflareAccessCredentials.HEADER_CLIENT_ID) != null ||
                request.header(CloudflareAccessCredentials.HEADER_CLIENT_SECRET) != null
            ) {
                request
                    .newBuilder()
                    .removeHeader(CloudflareAccessCredentials.HEADER_CLIENT_ID)
                    .removeHeader(CloudflareAccessCredentials.HEADER_CLIENT_SECRET)
                    .build()
            } else {
                request
            }
        return chain.proceed(updated)
    }
}

/**
 * Returns Cloudflare Access headers for non-OkHttp callers (such as Android [android.widget.VideoView])
 * strictly when [urlString] targets the active HTTPS Hermes origin.
 */
internal fun cloudflareAccessHeadersFor(
    urlString: String,
    endpointProvider: () -> HttpUrl? = {
        runCatching { AuthManager.getBaseUrl().toHttpUrlOrNull() }.getOrNull()
    },
    credentialsProvider: () -> CloudflareAccessCredentials? = {
        runCatching { AuthManager.getCloudflareAccessCredentials() }.getOrNull()
    },
): Map<String, String> {
    val requestUrl = urlString.toHttpUrlOrNull() ?: return emptyMap()
    val endpoint = endpointProvider() ?: return emptyMap()
    if (!requestUrl.matchesSecureHermesOrigin(endpoint)) return emptyMap()
    val credentials = credentialsProvider()?.takeIf { it.isComplete } ?: return emptyMap()
    return mapOf(
        CloudflareAccessCredentials.HEADER_CLIENT_ID to credentials.clientId,
        CloudflareAccessCredentials.HEADER_CLIENT_SECRET to credentials.clientSecret,
    )
}
