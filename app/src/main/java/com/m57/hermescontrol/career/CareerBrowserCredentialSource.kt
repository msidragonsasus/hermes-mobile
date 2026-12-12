package com.m57.hermescontrol.career

import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.remote.CloudflareAccessInterceptor
import com.m57.hermescontrol.data.remote.CookieManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

/** Safe, fixed copy only: never include server bodies, exception messages or credential values. */
internal enum class CareerBrowserCredentialFailure(
    val userMessage: String,
) {
    HTTPS_REQUIRED("保存済みID・パスワードを取得できません。Hermesの接続先URLを確認してください。"),
    TRUSTED_TRANSPORT_REJECTED("HermesサーバーがHTTP接続での自動入力を拒否しました。サーバー側の就活コーチを更新してください。"),
    SERVER_HTTPS_REQUIRED("HermesサーバーがHTTPS接続として確認できないため、自動入力を拒否しました。サーバーのHTTPS・プロキシ設定を確認してください。"),
    TLS_FAILED("Hermesの安全な接続を確認できません。証明書と接続設定を確認してください。"),
    SESSION_REQUIRED("Hermesへのログインを確認できません。接続設定から再ログインしてください。"),
    SCOPE_CHANGED("接続先またはプロフィールが変わりました。マイページを確認してください。"),
    DISABLED("サーバー側の自動入力が無効です。管理者に有効化の状況を確認してください。"),
    UNSUPPORTED_ENDPOINT("接続先が自動入力APIに対応していません。サーバーの対応版と接続先を確認してください。"),
    TARGET_CHANGED("登録済みの接続情報が変わりました。マイページを確認してください。"),
    SAVED_CONNECTION_REQUIRED("保存済みのログイン情報を確認してから、マイページを確認してください。"),
    APPROVAL_REQUIRED("自動入力の許可を確認できません。マイページを開き直して確認してください。"),
    SERVER_UNAVAILABLE("自動入力のサーバー処理を利用できません。少し待ってから確認してください。"),
    REQUEST_REJECTED("自動入力の要求が拒否されました。サーバーの対応版と認証設定を確認してください。"),
    INVALID_RESPONSE("自動入力の応答を確認できません。サーバーの対応版を確認してください。"),
    NETWORK_FAILED("Hermesに接続できません。通信状態を確認してから確認してください。"),
}

/** Opt-in server endpoint. No redirects, logging, disk cache, retries or portal auth headers. */
internal class CareerBrowserCredentialSource(
    private val scope: String = careerScope(),
    trustedTailnetEndpoint: String? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clientFactory: (() -> OkHttpClient)? = null,
) {
    @Volatile
    var lastFailure: CareerBrowserCredentialFailure? = null
        private set

    private fun <T> fail(reason: CareerBrowserCredentialFailure): T? {
        lastFailure = reason
        return null
    }

    private fun ready(version: Int = 1): Boolean {
        lastFailure = null
        val failure =
            when {
                base?.isHttps != true && !tailnetTrust.enabled -> CareerBrowserCredentialFailure.HTTPS_REQUIRED
                tailnetTrust.enabled && !tailnetTrust.hasSession -> CareerBrowserCredentialFailure.SESSION_REQUIRED
                !validScope() -> CareerBrowserCredentialFailure.SCOPE_CHANGED
                version <= 0 -> CareerBrowserCredentialFailure.TARGET_CHANGED
                else -> null
            }
        lastFailure = failure
        return failure == null
    }

    private val base = AuthManager.getBaseUrl().toHttpUrlOrNull()
    private val profile = AppScope.PROFILE

    // Hermes is reached over a trusted LAN/Tailscale; an HTTP base is the operator's chosen transport.
    private val trustedEndpoint =
        (trustedTailnetEndpoint?.toHttpUrlOrNull() ?: base)?.takeIf { base?.isHttps == false && !it.isHttps }
    private val tailnetTrust =
        CareerBrowserTailnetTrust(
            base,
            trustedEndpoint,
            scope,
            if (trustedEndpoint != null) AuthManager.getSessionCookie() else null,
        )

    private fun newClient(): OkHttpClient {
        val builder =
            OkHttpClient
                .Builder()
                .cookieJar(
                    if (tailnetTrust.enabled) {
                        CareerBrowserTailnetCookieJar(CookieManager.cookieJar, tailnetTrust, ::validScope)
                    } else {
                        CookieManager.cookieJar
                    },
                ).followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .callTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .addNetworkInterceptor(CloudflareAccessInterceptor())
        if (tailnetTrust.enabled) {
            // An OS/system HTTP proxy is not part of the approved direct Tailnet route.
            builder.proxy(Proxy.NO_PROXY)
            builder.addNetworkInterceptor { chain ->
                if (!validScope() || !tailnetTrust.allowsRequest(chain.request().url)) {
                    throw IOException("Credential connection scope changed")
                }
                chain.proceed(chain.request())
            }
        }
        return builder.build()
    }

    /** Only used to import a missing or outdated local copy. Never receives a WebView destination. */
    suspend fun importCredentials(
        companyId: String,
        version: Int,
        policy: CareerBrowserPolicy,
        save: suspend (CareerBrowserCredentials) -> Boolean,
    ): Boolean {
        if (!ready(version)) return false
        val session = AuthManager.getSessionCookie()
        if (session.isNullOrBlank()) {
            lastFailure = CareerBrowserCredentialFailure.SESSION_REQUIRED
            return false
        }
        val grant = prepare(companyId, version, policy) ?: return false
        if (!validScope() || session != AuthManager.getSessionCookie()) {
            lastFailure = CareerBrowserCredentialFailure.SCOPE_CHANGED
            return false
        }
        val credentials =
            request(
                "browser-credentials",
                payload(companyId, version, policy, grant.id, grant.requiresConfirmation),
            ) { response ->
                decode(response, companyId, version, policy)
            } ?: return false
        credentials.use {
            currentCoroutineContext().ensureActive()
            if (!validScope() || session != AuthManager.getSessionCookie()) {
                lastFailure = CareerBrowserCredentialFailure.SCOPE_CHANGED
                return false
            }
            return save(it)
        }
    }

    /** Read the registered username only; never request the password-bearing autofill endpoint. */
    suspend fun savedLoginId(
        companyId: String,
        version: Int,
        policy: CareerBrowserPolicy,
    ): String? {
        currentCoroutineContext().ensureActive()
        if (!ready(version)) return null
        val session =
            AuthManager.getSessionCookie()?.takeIf { it.isNotBlank() }
                ?: return fail(CareerBrowserCredentialFailure.SESSION_REQUIRED)
        val login =
            request("login-id", payload(companyId, version, policy)) { response ->
                if (session != AuthManager.getSessionCookie()) {
                    return@request fail<String>(CareerBrowserCredentialFailure.SCOPE_CHANGED)
                }
                val value = readJson(response) ?: return@request null
                if (value.keys != setOf("company_id", "profile", "connection_version", "url", "login_id")) {
                    return@request fail<String>(CareerBrowserCredentialFailure.INVALID_RESPONSE)
                }
                if (!matches(value, companyId, version, policy)) return@request null
                value.string("login_id")?.takeIf { it.isNotBlank() && it.length <= 500 }
            }
        currentCoroutineContext().ensureActive()
        if (!validScope() || session != AuthManager.getSessionCookie()) {
            return fail(CareerBrowserCredentialFailure.SCOPE_CHANGED)
        }
        return login
    }

    internal class ImportGrant(
        val id: String,
        val requiresConfirmation: Boolean,
        val expiresAt: Long,
    )

    internal suspend fun prepare(
        companyId: String,
        version: Int,
        policy: CareerBrowserPolicy,
    ): ImportGrant? {
        if (!ready(version)) return null
        val started = System.nanoTime()
        val result =
            request("browser-access/prepare", payload(companyId, version, policy)) { response ->
                val value = readJson(response) ?: return@request null
                if (!matches(value, companyId, version, policy)) return@request null
                val id = value.string("approval_id") ?: return@request null
                val seconds =
                    (value["expires_in"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull ?: return@request null
                if (!id.matches(Regex("[a-f0-9]{64}")) || seconds !in 1..60) return@request null
                val requiresConfirmation =
                    (value["requires_confirmation"] as? JsonPrimitive)
                        ?.takeIf { !it.isString }
                        ?.booleanOrNull ?: return@request null
                ImportGrant(id, requiresConfirmation, started + seconds * 1_000_000_000L)
            }
        if (!validScope()) return fail(CareerBrowserCredentialFailure.SCOPE_CHANGED)
        if (result != null &&
            System.nanoTime() >= result.expiresAt
        ) {
            return fail(CareerBrowserCredentialFailure.APPROVAL_REQUIRED)
        }
        return result
    }

    private fun payload(
        companyId: String,
        version: Int,
        policy: CareerBrowserPolicy,
        approvalId: String? = null,
        requiresConfirmation: Boolean = true,
    ): JsonObject =
        buildJsonObject {
            put("company_id", companyId)
            put("profile", profile)
            put("expected_version", version)
            put("url", policy.loginUrl.toString())
            if (approvalId != null) {
                put("approval_id", approvalId)
                put("consent_mode", if (requiresConfirmation) "allow_target" else "use_target")
            }
        }

    private suspend fun <T> request(
        path: String,
        body: JsonObject,
        decode: (Response) -> T?,
    ): T? =
        withContext(ioDispatcher) {
            val url = base?.credentialRequestUrl(path) ?: return@withContext null
            if (!validScope()) return@withContext fail(CareerBrowserCredentialFailure.SCOPE_CHANGED)
            if (tailnetTrust.enabled && !tailnetTrust.allowsRequest(url)) {
                return@withContext fail(CareerBrowserCredentialFailure.TRUSTED_TRANSPORT_REJECTED)
            }
            val client = clientFactory?.invoke() ?: newClient()
            if (client.followRedirects || client.followSslRedirects) {
                client.connectionPool.evictAll()
                client.dispatcher.executorService.shutdown()
                return@withContext fail(CareerBrowserCredentialFailure.REQUEST_REJECTED)
            }
            val call =
                client.newCall(
                    Request
                        .Builder()
                        .url(url)
                        .header("Cache-Control", "no-store")
                        .header("X-Hermes-Browser-Consent", "once")
                        .post(body.toString().toRequestBody("application/json".toMediaType()))
                        .build(),
                )
            try {
                suspendCancellableCoroutine<T?> { continuation ->
                    continuation.invokeOnCancellation {
                        // Cancel off the UI thread so closing a TLS socket never throws NetworkOnMainThreadException.
                        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
                            runCatching { call.cancel() }
                        }
                    }
                    call.enqueue(
                        object : Callback {
                            override fun onFailure(
                                call: Call,
                                e: IOException,
                            ) {
                                if (!continuation.isActive) return
                                lastFailure =
                                    if (e is SSLException) {
                                        CareerBrowserCredentialFailure.TLS_FAILED
                                    } else {
                                        CareerBrowserCredentialFailure.NETWORK_FAILED
                                    }
                                continuation.resume(null) { _, _, _ -> }
                            }

                            override fun onResponse(
                                call: Call,
                                response: Response,
                            ) {
                                if (!continuation.isActive) {
                                    response.close()
                                    return
                                }
                                val result =
                                    try {
                                        response.use {
                                            if (it.request.url != url || it.priorResponse != null) {
                                                fail<T>(CareerBrowserCredentialFailure.REQUEST_REJECTED)
                                            } else {
                                                decode(it)
                                            }
                                        }
                                    } catch (_: IOException) {
                                        fail<T>(CareerBrowserCredentialFailure.NETWORK_FAILED)
                                    } catch (_: Exception) {
                                        fail<T>(CareerBrowserCredentialFailure.INVALID_RESPONSE)
                                    }
                                if (result == null && lastFailure == null) {
                                    lastFailure = CareerBrowserCredentialFailure.INVALID_RESPONSE
                                }
                                continuation.resume(result) { _, abandoned, _ ->
                                    (abandoned as? CareerBrowserCredentials)?.close()
                                }
                            }
                        },
                    )
                }
            } finally {
                // Closing idle HTTPS SSLSockets sends TLS close_notify; always run off the Main thread.
                withContext(NonCancellable + ioDispatcher) {
                    runCatching { call.cancel() }
                    runCatching { client.connectionPool.evictAll() }
                    runCatching { client.dispatcher.executorService.shutdown() }
                }
            }
        }

    private fun decode(
        response: Response,
        companyId: String,
        version: Int,
        policy: CareerBrowserPolicy,
    ): CareerBrowserCredentials? {
        val value = readJson(response) ?: return null
        if (!matches(value, companyId, version, policy)) return null
        val id = value.string("login_id") ?: return null
        val pass = value.string("password") ?: return null
        if (id.length !in 1..500 || pass.length !in 1..2000) return null
        return CareerBrowserCredentials(policy.loginUrl.host, version, id.toCharArray(), pass.toCharArray())
    }

    private fun matches(
        value: JsonObject,
        companyId: String,
        version: Int,
        policy: CareerBrowserPolicy,
    ): Boolean {
        if (!validScope()) {
            lastFailure = CareerBrowserCredentialFailure.SCOPE_CHANGED
            return false
        }
        val returnedCompany = value.string("company_id")
        val returnedProfile = value.string("profile")
        val returnedVersion =
            (value["connection_version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        val returnedUrl = value.string("url")
        if (returnedCompany == null || returnedProfile == null || returnedVersion == null || returnedUrl == null) {
            lastFailure = CareerBrowserCredentialFailure.INVALID_RESPONSE
            return false
        }
        val matches =
            returnedCompany == companyId && returnedProfile == profile &&
                returnedVersion == version && returnedUrl == policy.loginUrl.toString()
        if (!matches) lastFailure = CareerBrowserCredentialFailure.TARGET_CHANGED
        return matches
    }

    private fun readJson(response: Response): JsonObject? {
        if (!validScope()) return fail(CareerBrowserCredentialFailure.SCOPE_CHANGED)
        if (!response.isSuccessful) {
            val value =
                try {
                    readBody(response)
                } catch (_: Exception) {
                    null
                }
            val code = (value?.get("detail") as? JsonObject)?.string("code")
            return fail(httpFailure(response.code, code))
        }
        return readBody(response)
    }

    private fun readBody(response: Response): JsonObject? {
        val input = response.body ?: return null
        val buffered = input.source()
        buffered.request(16_385)
        val bytes = buffered.readByteArray(minOf(buffered.buffer.size, 16_385))
        try {
            if (bytes.size > 16_384) return null
            return Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        } finally {
            bytes.fill(0)
        }
    }

    private fun httpFailure(
        status: Int,
        code: String?,
    ): CareerBrowserCredentialFailure =
        when (code) {
            "browser_credentials_disabled" -> {
                CareerBrowserCredentialFailure.DISABLED
            }

            "browser_tailnet_unverified" -> {
                CareerBrowserCredentialFailure.TRUSTED_TRANSPORT_REJECTED
            }

            "browser_tls_required" -> {
                if (tailnetTrust.enabled) {
                    CareerBrowserCredentialFailure.TRUSTED_TRANSPORT_REJECTED
                } else {
                    CareerBrowserCredentialFailure.SERVER_HTTPS_REQUIRED
                }
            }

            "dashboard_session_required" -> {
                CareerBrowserCredentialFailure.SESSION_REQUIRED
            }

            "version_conflict" -> {
                CareerBrowserCredentialFailure.TARGET_CHANGED
            }

            "mypage_not_connected", "authentication_required", "company_missing", "company_closed" -> {
                CareerBrowserCredentialFailure.SAVED_CONNECTION_REQUIRED
            }

            "browser_authorization_required" -> {
                CareerBrowserCredentialFailure.APPROVAL_REQUIRED
            }

            "browser_worker_unavailable", "browser_consent_unavailable" -> {
                CareerBrowserCredentialFailure.SERVER_UNAVAILABLE
            }

            else -> {
                when (status) {
                    401 -> CareerBrowserCredentialFailure.SESSION_REQUIRED
                    404, 405, 501 -> CareerBrowserCredentialFailure.UNSUPPORTED_ENDPOINT
                    in 500..599 -> CareerBrowserCredentialFailure.SERVER_UNAVAILABLE
                    else -> CareerBrowserCredentialFailure.REQUEST_REJECTED
                }
            }
        }

    private fun validScope(): Boolean {
        val currentBase = AuthManager.getBaseUrl().toHttpUrlOrNull()
        val currentScope = careerScope()
        val gated = AuthManager.isGatedMode()
        // Evaluate the trust latch even when the ordinary scope guard also rejects the request.
        val trustedSessionCurrent =
            !tailnetTrust.enabled ||
                tailnetTrust.isCurrent(currentBase, currentScope, gated, AuthManager.getSessionCookie())
        return scope == currentScope && gated && base == currentBase && trustedSessionCurrent
    }

    private fun JsonObject.string(name: String): String? =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}
