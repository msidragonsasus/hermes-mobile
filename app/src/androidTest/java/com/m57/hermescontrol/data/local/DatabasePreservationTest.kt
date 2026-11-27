package com.m57.hermescontrol.data.local

import android.content.ContextWrapper
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.sqlite.execSQL
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.m57.hermescontrol.MainActivity
import com.m57.hermescontrol.R
import com.m57.hermescontrol.data.model.Attachment
import com.m57.hermescontrol.domain.hermes.ConnectionScope
import com.m57.hermescontrol.domain.hermes.DraftState
import com.m57.hermescontrol.domain.hermes.OutgoingDraft
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.zetetic.database.sqlcipher.driver.SQLCipherDriver
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** PR03: real SQLCipher files + the production Room migration builder, synthetic data only. */
class DatabasePreservationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val key = ByteArray(32) { (it + 1).toByte() }

    private fun fixture(version: Int): File {
        System.loadLibrary("sqlcipher")
        val file = File(context.cacheDir, "preservation-${UUID.randomUUID()}.db")
        val schema =
            Json
                .parseToJsonElement(
                    instrumentation.context.assets
                        .open(
                            "schemas/$version.json",
                        ).bufferedReader(Charsets.UTF_8)
                        .use { it.readText() },
                ).jsonObject
                .getValue("database")
                .jsonObject
        SQLCipherDriver(key, null, null).open(file.path).use { connection ->
            for (entity in schema.getValue("entities").jsonArray) {
                val table = entity.jsonObject
                connection.execSQL(
                    table.getValue("createSql").jsonPrimitive.content.replace(
                        "\${TABLE_NAME}",
                        table.getValue("tableName").jsonPrimitive.content,
                    ),
                )
                // Schema v2 predates the index and omits this optional export field.
                for (index in table["indices"]?.jsonArray.orEmpty()) {
                    connection.execSQL(
                        index.jsonObject.getValue("createSql").jsonPrimitive.content.replace(
                            "\${TABLE_NAME}",
                            table.getValue("tableName").jsonPrimitive.content,
                        ),
                    )
                }
            }
            for (query in schema.getValue("setupQueries").jsonArray) {
                connection.execSQL(query.jsonPrimitive.content)
            }
            connection.execSQL("PRAGMA user_version = $version")
            val extraColumns =
                (if (version >= 4) ",reasoning_text" else "") +
                    (if (version >= 5) ",tool_call_id" else "") +
                    (if (version >= 6) ",display_kind" else "")
            val extraValues =
                (if (version >= 4) ",'SYNTHETIC_PRIVATE_reasoning'" else "") +
                    (if (version >= 5) ",'call_synthetic'" else "") +
                    (if (version >= 6) ",'timeline_marker'" else "")
            connection.execSQL(
                "INSERT INTO chat_messages " +
                    "(id,session_id,role,content,timestamp,tool_name,tool_status,is_streaming$extraColumns) " +
                    "VALUES ('row','session','assistant','SYNTHETIC_PRIVATE_本文',123456,'tool','done',0$extraValues)",
            )
        }
        return file
    }

    @Test
    fun versionsTwoThroughEightPreserveExistingRows() =
        runBlocking {
            for (version in 2..8) {
                val file = fixture(version)
                val database = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
                try {
                    val row = database.chatMessageDao().getMessagesForSession("session").single()
                    assertEquals("row", row.id)
                    assertEquals("SYNTHETIC_PRIVATE_本文", row.content)
                    assertEquals(123456L, row.timestamp)
                    assertEquals("tool", row.toolName)
                    assertEquals("done", row.toolStatus)
                    assertEquals(if (version >= 4) "SYNTHETIC_PRIVATE_reasoning" else "", row.reasoningText)
                    assertEquals(if (version >= 5) "call_synthetic" else "", row.toolCallId)
                    assertEquals(if (version >= 6) "timeline_marker" else null, row.displayKind)
                } finally {
                    database.close()
                }
            }
        }

    @Test
    fun installedVersionNineSchemaAndTranscriptStateRemainReadableAcrossReopen() =
        runBlocking {
            // The fixture is the schema shipped in the previously installed APK, not regenerated here.
            val file = fixture(9)
            SQLCipherDriver(key, null, null).open(file.path).use { connection ->
                connection.execSQL(
                    "INSERT INTO chat_transcript_state " +
                        "(target_key,saved_session_id,write_epoch,revision,payload) " +
                        "VALUES ('target','session',11,17,'SYNTHETIC_PRIVATE_transcript')",
                )
            }
            repeat(2) { reopen ->
                val database = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
                try {
                    assertEquals(
                        "SYNTHETIC_PRIVATE_本文",
                        database
                            .chatMessageDao()
                            .getMessagesForSession("session")
                            .single()
                            .content,
                    )
                    val career = database.careerBlobDao()
                    if (reopen == 0) {
                        assertNull(career.read("fixture-scope/pending"))
                        career.write("fixture-scope/pending", "synthetic-pending", cacheBytes = null, writtenAt = 0)
                    } else {
                        assertEquals("synthetic-pending", career.read("fixture-scope/pending"))
                    }
                } finally {
                    database.close()
                }
            }
            SQLCipherDriver(key, null, null).open(file.path).use { connection ->
                connection.prepare("PRAGMA user_version").use {
                    assertTrue(it.step())
                    assertEquals(HERMES_DATABASE_VERSION.toLong(), it.getLong(0))
                }
                connection.prepare("SELECT write_epoch,revision,payload FROM chat_transcript_state").use {
                    assertTrue(it.step())
                    assertEquals(11L, it.getLong(0))
                    assertEquals(17L, it.getLong(1))
                    assertEquals("SYNTHETIC_PRIVATE_transcript", it.getText(2))
                    assertFalse(it.step())
                }
            }
        }

    @Test
    fun transcriptV9MigrationAndReopenPreserveBodiesOrderProofAndOtherScopes() =
        runBlocking {
            val file = fixture(8)
            SQLCipherDriver(key, null, null).open(file.path).use {
                it.execSQL("INSERT INTO outgoing_drafts VALUES ('old-draft','old-scope',123,'preserved')")
                it.execSQL("INSERT INTO home_items VALUES ('old-scope','chat','item','home-body')")
                it.execSQL("INSERT INTO home_reads VALUES ('old-scope','chat:item','v1')")
            }
            val migrated = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
            val repository =
                com.m57.hermescontrol.ui.chat
                    .ChatPersistenceRepository(migrated.chatMessageDao())
            val (owner, legacy) = repository.openTranscript("target-A", "session")
            assertEquals(
                "unknown",
                legacy.payload.provenance.values
                    .single(),
            )
            assertEquals(emptyList<com.m57.hermescontrol.ui.chat.ResponseRecord>(), legacy.payload.ledger.responses)
            val rows =
                listOf(
                    com.m57.hermescontrol.ui.chat.ChatMessage(
                        id = "same-local-id",
                        role = com.m57.hermescontrol.ui.chat.MessageRole.USER,
                        content = "question",
                        timestamp = 100,
                    ),
                    com.m57.hermescontrol.ui.chat.ChatMessage(
                        id = "answer",
                        role = com.m57.hermescontrol.ui.chat.MessageRole.ASSISTANT,
                        content = "  **answer**\n",
                        timestamp = 100,
                    ),
                    com.m57.hermescontrol.ui.chat.ChatMessage(
                        id = "next",
                        role = com.m57.hermescontrol.ui.chat.MessageRole.USER,
                        content = "next",
                        timestamp = 0,
                    ),
                )
            val ledger =
                com.m57.hermescontrol.ui.chat.ResponseLedger(
                    listOf(
                        com.m57.hermescontrol.ui.chat.ResponseRecord(
                            id = "response",
                            messageIds = listOf("answer"),
                            userIds = listOf("same-local-id"),
                            finishedAt = 77,
                        ),
                    ),
                )
            val oldWrite = repository.prepare(owner, rows.map { it.copy(content = "stale") }, ledger)
            org.junit.Assert.assertTrue(repository.save(repository.prepare(owner, rows, ledger)))
            val (other, _) = repository.openTranscript("target-B", "session")
            org.junit.Assert.assertTrue(
                repository.save(
                    repository.prepare(
                        other,
                        listOf(rows[0].copy(content = "foreign")),
                        com.m57.hermescontrol.ui.chat
                            .ResponseLedger(),
                    ),
                ),
            )
            migrated.close()
            val reopened = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
            try {
                val repo =
                    com.m57.hermescontrol.ui.chat
                        .ChatPersistenceRepository(reopened.chatMessageDao())
                val (_, restored) = repo.openTranscript("target-A", "session")
                assertEquals(rows.map { it.id }, restored.messages.map { it.id })
                assertEquals(rows.map { it.content }, restored.messages.map { it.content })
                assertEquals(ledger, restored.payload.ledger)
                assertFalse(repo.save(oldWrite))
                assertEquals(
                    rows.map { it.content },
                    repo.readTranscript("target-A", "session").messages.map { it.content },
                )
                assertEquals(
                    "foreign",
                    repo
                        .readTranscript("target-B", "session")
                        .messages
                        .single()
                        .content,
                )
                assertEquals(
                    "SYNTHETIC_PRIVATE_本文",
                    reopened
                        .chatMessageDao()
                        .getMessagesForSession("session")
                        .single {
                            it.id ==
                                "row"
                        }.content,
                )
                assertEquals(
                    "preserved",
                    reopened
                        .outgoingDraftDao()
                        .observe("old-scope")
                        .first()
                        .single()
                        .payload,
                )
                assertEquals(
                    "v1",
                    reopened
                        .homeDao()
                        .reads("old-scope")
                        .first()
                        .single()
                        .version,
                )
            } finally {
                reopened.close()
            }
        }

    @Test
    fun homeMigrationPreservesDraftAndIsolatesReadStateAcrossReopen() =
        runBlocking {
            val file = fixture(7)
            SQLCipherDriver(key, null, null).open(file.path).use {
                it.execSQL("INSERT INTO outgoing_drafts VALUES ('old-draft','old-scope',123,'preserved')")
            }
            val migrated = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
            try {
                val dao = migrated.homeDao()
                dao.save(
                    com.m57.hermescontrol.home
                        .HomeRow("profile-a", "chat", "session", "result"),
                )
                dao.saveRead(
                    com.m57.hermescontrol.home
                        .HomeRead("profile-a", "chat:session", "v1"),
                )
                dao.setEnabled("profile-a", "career", false)
            } finally {
                migrated.close()
            }
            val reopened = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
            try {
                assertEquals(
                    "preserved",
                    reopened
                        .outgoingDraftDao()
                        .observe("old-scope")
                        .first()
                        .single()
                        .payload,
                )
                assertEquals(
                    "SYNTHETIC_PRIVATE_本文",
                    reopened
                        .chatMessageDao()
                        .getMessagesForSession("session")
                        .single()
                        .content,
                )
                assertEquals(
                    "v1",
                    reopened
                        .homeDao()
                        .reads("profile-a")
                        .first()
                        .single()
                        .version,
                )
                assertEquals(
                    emptyList<com.m57.hermescontrol.home.HomeRead>(),
                    reopened.homeDao().reads("profile-b").first(),
                )
                assertFalse(reopened.homeDao().provider("profile-a", "career")!!.enabled)
                reopened.homeDao().replace("profile-a", emptyList(), "new-metadata")
                assertFalse(reopened.homeDao().provider("profile-a", "career")!!.enabled)
                assertEquals(
                    "v1",
                    reopened
                        .homeDao()
                        .reads("profile-a")
                        .first()
                        .single()
                        .version,
                )
            } finally {
                reopened.close()
            }
        }

    @Test
    fun migratedDatabasePersistsUncertainDraftAcrossReopen() =
        runBlocking {
            val file = fixture(6)
            val scope = ConnectionScope("synthetic-server", "connection", "profile", "process", 3)
            val draft =
                OutgoingDraft(
                    "draft",
                    scope,
                    "saved",
                    "runtime",
                    "SYNTHETIC_PRIVATE_draft本文",
                    listOf(Attachment("content://synthetic/file", "添付.txt", "text/plain", 12)),
                    123L,
                    DraftState.UNKNOWN,
                )
            val migrated = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
            try {
                OutgoingDraftRepository(migrated.outgoingDraftDao()).save(draft)
                assertEquals(
                    "SYNTHETIC_PRIVATE_本文",
                    migrated
                        .chatMessageDao()
                        .getMessagesForSession("session")
                        .single()
                        .content,
                )
            } finally {
                migrated.close()
            }
            val reopened = HermesDatabase.build(context, file.path, SQLCipherDriver(key, null, null))
            try {
                val repository = OutgoingDraftRepository(reopened.outgoingDraftDao())
                assertEquals(listOf(draft), repository.observe(scope.copy(processId = "new", generation = 8)).first())
                repository.delete(scope.copy(serverProfileId = "other"), draft.id)
                assertEquals(listOf(draft), repository.observe(scope).first())
                repository.delete(scope, draft.id)
                assertEquals(emptyList<OutgoingDraft>(), repository.observe(scope).first())
            } finally {
                reopened.close()
            }
        }

    @Test
    fun wrongKeyAndUnknownVersionStopWithoutReplacingData() {
        for (unknownVersion in listOf(false, true)) {
            val file = fixture(6)
            if (unknownVersion) {
                SQLCipherDriver(key, null, null).open(file.path).use { it.execSQL("PRAGMA user_version = 99") }
            }
            val original = file.readBytes()
            val candidateKey = if (unknownVersion) key else ByteArray(32) { 99 }
            assertThrows(Exception::class.java) {
                val database = HermesDatabase.build(context, file.path, SQLCipherDriver(candidateKey, null, null))
                try {
                    runBlocking { database.chatMessageDao().getMessagesForSession("session") }
                } finally {
                    database.close()
                }
            }
            assertArrayEquals(original, file.readBytes())
            SQLCipherDriver(key, null, null).open(file.path).use { connection ->
                connection.prepare("SELECT content FROM chat_messages WHERE id = 'row'").use {
                    it.step()
                    assertEquals("SYNTHETIC_PRIVATE_本文", it.getText(0))
                }
            }
        }
    }

    @Test
    fun plaintextStorageBlocksStartupAndShowsPreservationMessage() =
        runBlocking {
            withTimeout(10_000) { StorageStartup.state.first { it != StorageStartupState.Loading } }
            val file = File(context.cacheDir, "plaintext-${UUID.randomUUID()}.db")
            val original = "SQLite format 3\u0000SYNTHETIC_PRIVATE_saved_history".toByteArray(Charsets.UTF_8)
            file.writeBytes(original)
            val fixtureContext =
                object : ContextWrapper(context) {
                    override fun getDatabasePath(name: String): File = file
                }
            val started = AtomicBoolean(false)
            try {
                StorageStartup.start(fixtureContext) { started.set(true) }
                val blocked = withTimeout(10_000) { StorageStartup.state.first { it is StorageStartupState.Blocked } }
                assertEquals(StorageFailure.PLAINTEXT_DATABASE, (blocked as StorageStartupState.Blocked).reason)
                ActivityScenario.launch(MainActivity::class.java).use {
                    compose.onNodeWithText(context.getString(R.string.storage_startup_blocked)).assertIsDisplayed()
                }
                assertFalse(started.get())
                assertArrayEquals(original, file.readBytes())
            } finally {
                try {
                    StorageStartup.start(context) {}
                    withTimeout(10_000) { StorageStartup.state.first { it == StorageStartupState.Ready } }
                } finally {
                    file.delete()
                }
            }
        }
}
