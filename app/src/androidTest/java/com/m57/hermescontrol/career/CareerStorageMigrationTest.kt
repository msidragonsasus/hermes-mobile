package com.m57.hermescontrol.career

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.m57.hermescontrol.data.local.HermesDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CareerStorageMigrationTest {
    @Test
    fun firstAccessCompactsEncryptedXmlAndRetainsScopedStateAcrossReopen() =
        runBlocking(Dispatchers.IO) {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val name = "career-migration-test-${UUID.randomUUID()}"
            System.loadLibrary("sqlcipher")
            val database =
                HermesDatabase.build(
                    context,
                    "$name.db",
                    SQLCipherDriver(ByteArray(32) { it.toByte() }, null, null),
                )
            try {
                val prefs =
                    EncryptedSharedPreferences.create(
                        name,
                        MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                        context,
                        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                    )
                val scope = "http://fixture.test:7312\naccount-a\ndefault"
                val other = "http://fixture.test:7312\naccount-b\ndefault"
                val coachKey = "$scope/thread/company:fixture/coach"
                val draftKey = "$scope/es/offer"
                val pendingKey = "$other/pending"
                val copiedKey = "$other/es/already-copied"
                val loginKey = "$scope/ui/company-logins/company"
                val cacheKey = "$scope/company/list"
                val oversizedKey = "$scope/company/oversized"
                val cache = "a".repeat(1024 * 1024)
                val draft = """{"drafts":{"q":{"body":"keep"}}}"""
                val pending = """{"action":"save","payload":{"operation_id":"keep"}}"""
                val login = """[{"username":"keep"}]"""
                assertTrue(
                    prefs
                        .edit()
                        .putBoolean("$scope/enabled", true)
                        .putLong("$scope/notice_cursor", 19)
                        .putString(cacheKey, cache)
                        .putString(oversizedKey, cache.repeat(5))
                        .putString(coachKey, """{"draft":"下書き","snapshot":{"cursor":13}}""")
                        .putString(draftKey, draft)
                        .putString(pendingKey, pending)
                        .putString(copiedKey, "legacy value")
                        .putString(loginKey, login)
                        .commit(),
                )
                val xml = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
                val originalBytes = xml.length()
                // A stop after the database commit and before XML cleanup is safe to retry.
                database.careerBlobDao().write(copiedKey, "already committed", cacheBytes = null, writtenAt = 0)
                val storage = CareerStorage(context, name) { database }
                val accessed = List(4) { async { storage.prepare() } }.awaitAll()
                assertTrue(accessed.all { it === storage })
                assertTrue(xml.length() < originalBytes / 10)
                for (key in listOf(cacheKey, oversizedKey, coachKey, draftKey, pendingKey, copiedKey, loginKey)) {
                    assertFalse(prefs.contains(key))
                }
                assertTrue(prefs.getBoolean("$scope/enabled", false))
                assertEquals(19L, prefs.getLong("$scope/notice_cursor", 0))
                assertEquals(cache, storage.read(cacheKey))
                assertNull(storage.read(oversizedKey))
                assertEquals(listOf(coachKey), storage.coachKeys("$scope/thread/"))
                assertEquals("""{"draft":"下書き"}""" to """{"cursor":13}""", storage.readCoach(coachKey))

                storage.saveCoach(coachKey, """{"draft":"new"}""", null)
                val reopened = CareerStorage(context, name) { database }.prepare()
                assertEquals("""{"draft":"new"}""" to """{"cursor":13}""", reopened.readCoach(coachKey))
                assertEquals(draft, reopened.read(draftKey))
                assertEquals(pending, reopened.read(pendingKey))
                assertEquals("already committed", reopened.read(copiedKey))
                assertNull(reopened.read("$scope/pending"))
                assertEquals(login, reopened.read(loginKey))
            } finally {
                database.close()
                context.deleteDatabase("$name.db")
                context.deleteSharedPreferences(name)
            }
        }
}
