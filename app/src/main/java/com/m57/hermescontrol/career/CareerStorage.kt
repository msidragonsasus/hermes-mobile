package com.m57.hermescontrol.career

import android.content.Context
import android.content.SharedPreferences
import androidx.room3.immediateTransaction
import androidx.room3.useWriterConnection
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.google.crypto.tink.DeterministicAead
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.m57.hermescontrol.data.local.HermesDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.util.Base64

/** Process-wide handle for the app's single Career preferences file and encrypted blob table. */
internal class CareerStorage(
    private val app: Context,
    private val preferencesName: String = PREFERENCES_NAME,
    openDatabase: () -> HermesDatabase = { HermesDatabase.get(app) },
) {
    private val masterKey by lazy { MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC) }
    val preferences: SharedPreferences by lazy {
        EncryptedSharedPreferences.create(
            preferencesName,
            masterKey,
            app,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
    private val database by lazy(openDatabase)
    private val dao get() = database.careerBlobDao()
    private val compaction = Mutex()

    @Volatile
    private var prepared = false
    private var needsCompaction: Boolean? = null

    suspend fun prepare(): CareerStorage {
        if (prepared) return this
        compaction.withLock {
            if (!prepared) {
                // A failed commit can still change the in-memory preference map.
                // Remember the original decision until the cleanup is confirmed.
                val migrate = needsCompaction ?: !preferences.getBoolean(COMPACTION_KEY, false)
                needsCompaction = migrate
                if (migrate) compact()
                prepared = true
            }
        }
        return this
    }

    private suspend fun compact() {
        val raw = app.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
        val keys = legacyPreferenceKeys(raw).filter { careerBlobKind(it) != null }
        if (keys.isNotEmpty()) {
            writeDurably {
                importCareerPreferences(
                    keys,
                    // AndroidX EncryptedSharedPreferences stores an encrypted __NULL__ sentinel
                    // for putString(key, null) instead of removing the XML entry, so getString()
                    // legitimately returns null for cleared keys. Real decryption errors throw.
                    read = { key -> preferences.getString(key, null) },
                    write = { dao.importLegacy(it) },
                )
                prune()
            }
        }
        // The database transaction is durable before the XML is compacted. A reboot
        // between commits repeats the import using INSERT OR IGNORE.
        val editor = preferences.edit()
        keys.forEach(editor::remove)
        check(editor.putBoolean(COMPACTION_KEY, true).commit()) { "Career storage compaction could not be saved." }
    }

    // AndroidX Security Crypto 1.0.0 uses a Tink keyset with the preferences filename as AAD.
    // Decode names only: EncryptedSharedPreferences.getAll() also decrypts every large value.
    private fun legacyPreferenceKeys(raw: SharedPreferences): List<String> {
        val encryptedNames = raw.all.keys.filter { it != KEY_KEYSET && it != VALUE_KEYSET }
        if (encryptedNames.isEmpty()) return emptyList()
        val cipher =
            AndroidKeysetManager
                .Builder()
                .withSharedPref(app, KEY_KEYSET, preferencesName)
                .withMasterKeyUri("android-keystore://$masterKey")
                .build()
                .keysetHandle
                .getPrimitive(DeterministicAead::class.java)
        val aad = preferencesName.toByteArray(Charsets.UTF_8)
        val base64 = Base64.getMimeDecoder()
        return encryptedNames.map { cipher.decryptDeterministically(base64.decode(it), aad).toString(Charsets.UTF_8) }
    }

    suspend fun read(key: String): String? = dao.read(key)

    suspend fun coachKeys(prefix: String): List<String> = dao.coachKeys(prefix)

    suspend fun readCoach(key: String): Pair<String, String?>? =
        database.withReadTransaction {
            val state = dao.read(key) ?: return@withReadTransaction null
            state to dao.read("$key-snapshot")
        }

    suspend fun saveCoach(
        key: String,
        state: String,
        snapshot: String?,
    ) = writeDurably {
        dao.write(key, state, cacheBytes = null, writtenAt = 0)
        // Draft-only saves reuse the last server snapshot without reading its payload.
        if (snapshot != null) writeCache("$key-snapshot", snapshot)
    }

    suspend fun saveDurableEntries(entries: List<Pair<String, String>>) =
        writeDurably {
            entries.forEach { (key, value) ->
                dao.write(key, value, cacheBytes = null, writtenAt = 0)
            }
        }

    suspend fun save(
        key: String,
        value: String?,
    ) {
        if (careerBlobKind(key) == CareerBlobKind.CACHE) {
            database.withWriteTransaction {
                if (value == null) dao.remove(listOf(key)) else writeCache(key, value)
            }
        } else {
            writeDurably {
                if (value == null) dao.remove(listOf(key)) else dao.write(key, value, cacheBytes = null, writtenAt = 0)
            }
        }
    }

    suspend fun remove(keys: List<String>) = dao.remove(keys)

    suspend fun saveNoticeRoute(
        key: String,
        newToken: () -> String,
        route: String,
    ): String =
        writeDurably {
            val token = dao.read(key) ?: newToken()
            dao.write(key, token, cacheBytes = null, writtenAt = 0)
            dao.write("notice-route:$token", route, cacheBytes = null, writtenAt = 0)
            token
        }

    /** Sync user state before acknowledging a save, sending an operation, or removing its legacy copy. */
    private suspend fun <T> writeDurably(write: suspend () -> T): T =
        database.useWriterConnection { connection ->
            val synchronous =
                connection.usePrepared("PRAGMA synchronous") {
                    check(it.step())
                    it.getLong(0)
                }
            val needsFullSync = synchronous < 2
            if (needsFullSync) connection.usePrepared("PRAGMA synchronous = FULL") { it.step() }
            try {
                connection.immediateTransaction { write() }
            } finally {
                if (needsFullSync) connection.usePrepared("PRAGMA synchronous = $synchronous") { it.step() }
            }
        }

    private suspend fun writeCache(
        key: String,
        value: String,
    ) {
        val row = cacheRow(key, value, System.currentTimeMillis())
        if (row == null) {
            dao.remove(listOf(key))
        } else {
            dao.write(row.key, row.payload, row.cacheBytes, row.writtenAt)
            prune()
        }
    }

    private suspend fun prune() {
        careerCacheEvictions(dao.cacheEntries()).chunked(256).forEach { dao.remove(it) }
    }

    companion object {
        internal const val PREFERENCES_NAME = "hermes_career_private"
        private const val COMPACTION_KEY = "career_blob_compaction_v1"
        private const val KEY_KEYSET = "__androidx_security_crypto_encrypted_prefs_key_keyset__"
        private const val VALUE_KEYSET = "__androidx_security_crypto_encrypted_prefs_value_keyset__"
        private var instance: CareerStorage? = null

        @Synchronized
        fun get(context: Context): CareerStorage =
            instance ?: CareerStorage(context.applicationContext).also { instance = it }
    }
}

internal enum class CareerBlobKind { CACHE, COACH, DURABLE }

internal fun careerBlobKind(key: String): CareerBlobKind? {
    if (key.startsWith("notice-route:")) return CareerBlobKind.DURABLE
    // A Career connection scope is URL, connection ID, and profile joined with LF.
    val suffix = key.substringAfter('\n', "").substringAfter('\n', "").substringAfter('/', "")
    return when {
        suffix == "cache" || suffix == "ui/threads" || suffix.startsWith("company/") -> {
            CareerBlobKind.CACHE
        }

        suffix == "coach" ||
            ((suffix.startsWith("thread/") || suffix.startsWith("es-conversation:")) && suffix.endsWith("/coach")) -> {
            CareerBlobKind.COACH
        }

        suffix == "pending" || suffix == "imported-login-accounts" ||
            suffix.startsWith("es/") || suffix.startsWith("notice-group/") ||
            suffix.startsWith("notice-route/company/") || suffix.startsWith("gmail-checkpoint/") ||
            (suffix.startsWith("thread/") && suffix.endsWith("/ui/new-conversation-receipt")) ||
            (suffix.startsWith("ui/") && suffix != "ui/area" && suffix != "ui/threads-supported") -> {
            CareerBlobKind.DURABLE
        }

        else -> {
            null
        }
    }
}

private const val MAX_CACHE_ENTRY_BYTES = 4 * 1024 * 1024
private const val MAX_CACHE_BYTES = 16 * 1024 * 1024
private const val MAX_CACHE_ENTRIES = 256

private fun cacheRow(
    key: String,
    payload: String,
    writtenAt: Long,
): CareerBlob? {
    if (payload.length > MAX_CACHE_ENTRY_BYTES) return null
    val bytes = payload.toByteArray(Charsets.UTF_8).size
    return CareerBlob(key, payload, bytes, writtenAt).takeIf { bytes <= MAX_CACHE_ENTRY_BYTES }
}

/** Entries are ordered most recently written first. Only cache metadata is read into memory. */
internal fun careerCacheEvictions(
    entries: List<CareerCacheEntry>,
    maxBytes: Int = MAX_CACHE_BYTES,
    maxEntries: Int = MAX_CACHE_ENTRIES,
): List<String> {
    val budget = CareerCacheBudget(maxBytes, maxEntries)
    return entries.filterNot { budget.keep(it.cacheBytes) }.map { it.key }
}

private class CareerCacheBudget(
    private var bytesLeft: Int = MAX_CACHE_BYTES,
    private var entriesLeft: Int = MAX_CACHE_ENTRIES,
) {
    fun keep(size: Int): Boolean {
        if (entriesLeft == 0 || size > bytesLeft) return false
        bytesLeft -= size
        entriesLeft--
        return true
    }
}

internal suspend fun importCareerPreferences(
    keys: List<String>,
    read: (String) -> String?,
    write: suspend (CareerBlob) -> Unit,
) {
    val budget = CareerCacheBudget()
    // Legacy preferences have no per-entry recency. Retain overviews before individual details.
    val ordered =
        keys.sortedWith(
            compareBy({
                !it.endsWith("/cache") && !it.endsWith("/company/list") &&
                    !it.endsWith("/ui/threads")
            }, { it }),
        )

    suspend fun writeCache(
        key: String,
        value: String,
        order: Long,
    ) {
        val row = cacheRow(key, value, order) ?: return
        if (budget.keep(checkNotNull(row.cacheBytes))) write(row)
    }
    for ((index, key) in ordered.withIndex()) {
        val order = (ordered.size - index).toLong()
        val kind = careerBlobKind(key) ?: continue
        val raw = read(key) ?: continue
        when (kind) {
            CareerBlobKind.CACHE -> {
                writeCache(key, raw, order)
            }

            CareerBlobKind.DURABLE -> {
                write(CareerBlob(key, raw))
            }

            CareerBlobKind.COACH -> {
                // Keep unknown fields and malformed records intact for recovery.
                val state =
                    try {
                        Json.parseToJsonElement(raw) as? JsonObject
                    } catch (_: SerializationException) {
                        null
                    }
                val snapshot = state?.get("snapshot")
                if (state == null || snapshot !is JsonObject) {
                    write(CareerBlob(key, raw))
                } else {
                    write(CareerBlob(key, JsonObject(state - "snapshot").toString()))
                    writeCache("$key-snapshot", snapshot.toString(), order)
                }
            }
        }
    }
}
