package com.m57.hermescontrol.career

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal class CareerBrowserCredentials(
    val registeredHost: String,
    val version: Int,
    val loginId: CharArray,
    val password: CharArray,
) : AutoCloseable {
    fun matches(
        host: String,
        version: Int,
        authoritative: Boolean,
    ): Boolean = registeredHost == host && (this.version == version || (!authoritative && this.version > version))

    override fun close() {
        loginId.fill('\u0000')
        password.fill('\u0000')
    }

    override fun toString(): String = "CareerBrowserCredentials([REDACTED])"
}

internal object CareerBrowserCredentialRecord {
    const val FORGOTTEN = "forgotten"

    fun key(
        scope: String,
        companyId: String,
    ): String = "${scope.length}:$scope$companyId"

    fun encode(credentials: CareerBrowserCredentials): String =
        buildJsonObject {
            put("host", credentials.registeredHost)
            put("version", credentials.version)
            put("loginId", credentials.loginId.concatToString())
            put("password", credentials.password.concatToString())
        }.toString()

    fun decode(value: String?): CareerBrowserCredentials? {
        if (value == null || value == FORGOTTEN) return null
        val record = Json.parseToJsonElement(value).jsonObject
        val host = record.getValue("host").jsonPrimitive.content
        val version = record.getValue("version").jsonPrimitive.int
        val id = record.getValue("loginId").jsonPrimitive.content
        val password = record.getValue("password").jsonPrimitive.content
        return CareerBrowserCredentials(host, version, id.toCharArray(), password.toCharArray())
    }
}

/** Isolated from Career drafts, sync and company caches. The key includes connection and profile. */
internal class CareerBrowserCredentialStore(
    context: Context,
    private val scope: String,
) {
    private val appContext = context.applicationContext
    private val prefs by lazy {
        EncryptedSharedPreferences.create(
            "hermes_career_browser_credentials",
            MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
            appContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    suspend fun read(companyId: String): CareerBrowserCredentials? =
        CareerBrowserCredentialRecord.decode(withContext(Dispatchers.IO) { stored(companyId) })

    suspend fun wasForgotten(companyId: String): Boolean =
        withContext(Dispatchers.IO) { stored(companyId) == CareerBrowserCredentialRecord.FORGOTTEN }

    suspend fun forget(companyId: String) =
        withContext(Dispatchers.IO) {
            synchronized(writeLock) {
                write(companyId, CareerBrowserCredentialRecord.FORGOTTEN)
            }
        }

    suspend fun saveImported(
        companyId: String,
        credentials: CareerBrowserCredentials,
        restoreForgotten: Boolean,
        authoritative: Boolean = false,
    ): Boolean =
        withContext(Dispatchers.IO) {
            synchronized(writeLock) {
                val current = stored(companyId)
                if (current == CareerBrowserCredentialRecord.FORGOTTEN && !restoreForgotten) return@synchronized false
                if (!authoritative) {
                    CareerBrowserCredentialRecord.decode(current)?.use {
                        if (it.version > credentials.version) return@synchronized false
                    }
                }
                write(companyId, CareerBrowserCredentialRecord.encode(credentials))
                true
            }
        }

    /** A blank field in a successful server save means keep that field's previous value. */
    suspend fun saveSettings(
        companyId: String,
        host: String,
        previousVersion: Int,
        version: Int,
        loginId: String,
        password: String,
    ) = withContext(Dispatchers.IO) {
        synchronized(writeLock) {
            val value = stored(companyId)
            CareerBrowserCredentialRecord.decode(value).use { current ->
                if (current != null && current.version > version) return@synchronized
                val previous = current?.takeIf { it.version == previousVersion && it.registeredHost == host }
                val id = loginId.takeIf { it.isNotEmpty() } ?: previous?.loginId?.concatToString()
                val pass = password.takeIf { it.isNotEmpty() } ?: previous?.password?.concatToString()
                if (id != null && pass != null) {
                    CareerBrowserCredentials(host, version, id.toCharArray(), pass.toCharArray()).use {
                        write(companyId, CareerBrowserCredentialRecord.encode(it))
                    }
                } else if (current != null) {
                    // The missing half has no verified local value. Import the complete new pair on next open.
                    write(companyId, null)
                }
            }
        }
    }

    private fun stored(companyId: String): String? =
        prefs.getString(CareerBrowserCredentialRecord.key(scope, companyId), null)

    private fun write(
        companyId: String,
        value: String?,
    ) {
        check(prefs.edit().putString(CareerBrowserCredentialRecord.key(scope, companyId), value).commit()) {
            "端末にログイン情報を保存できません。"
        }
    }

    companion object {
        private val writeLock = Any()
    }
}
