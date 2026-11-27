package com.m57.hermescontrol.career

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CareerStorageTest {
    private val scope = "http://fixture.test:7312\nprofile-0\ndefault"

    @Test
    fun importsKnownLargeRecordsAndSeparatesOnlyTheServerSnapshot() =
        runTest {
            val coach = "$scope/thread/company:some-company/coach"
            val legacyCoach = "$scope/es-conversation:offer:question/coach"
            val draft = "$scope/es/offer"
            val receipt = "$scope/thread/draft:abc/ui/new-conversation-receipt"
            val pending = "$scope/pending"
            val logins = "$scope/imported-login-accounts"
            val perCompanyLogins = "$scope/ui/company-logins/company"
            val route = "notice-route:00000000-0000-0000-0000-000000000000"
            val detail = "$scope/company/company"
            val coachPayload =
                """{"snapshot":{"cursor":5},"draft":"下書き","pending":{"action":"send","payload":{}},"revisionDrafts":{"doc":"見直し"},"future":17}"""
            val entries =
                mapOf(
                    coach to coachPayload,
                    legacyCoach to "malformed coach record",
                    draft to """{"drafts":{"question":{"body":"下書き"}}}""",
                    receipt to """{"operation":{"text":"未完了"}}""",
                    pending to """{"action":"import","payload":{"items":[]}}""",
                    logins to """[{"username":"saved"}]""",
                    perCompanyLogins to """[{"username":"company-id"}]""",
                    route to """{"company_id":"company"}""",
                    detail to "企業",
                    "$scope/ui/area" to "企業",
                    "$scope/enabled" to "true",
                    "$scope/notice_cursor" to "50",
                    "$scope/future/setting" to "keep",
                )
            val reads = mutableSetOf<String>()
            val rows = mutableMapOf<String, CareerBlob>()
            importCareerPreferences(
                entries.keys.toList(),
                read = {
                    reads += it
                    entries.getValue(it)
                },
                write = { rows[it.key] = it },
            )

            val expectedState =
                JsonObject((Json.parseToJsonElement(coachPayload) as JsonObject) - "snapshot")
            assertEquals(expectedState, Json.parseToJsonElement(rows.getValue(coach).payload))
            assertEquals("""{"cursor":5}""", rows.getValue("$coach-snapshot").payload)
            assertEquals(6, rows.getValue(detail).cacheBytes)
            for (key in listOf(coach, legacyCoach, draft, receipt, pending, logins, perCompanyLogins, route)) {
                assertNull(rows.getValue(key).cacheBytes)
                if (key != coach) assertEquals(entries.getValue(key), rows.getValue(key).payload)
            }
            assertEquals(
                setOf(coach, legacyCoach, draft, receipt, pending, logins, perCompanyLogins, route, detail),
                reads,
            )
        }

    @Test
    fun importPrunesOversizedCachesAndKeepsDurableDataBeyondTheCacheBudget() =
        runTest {
            val threeMiB = "a".repeat(3 * 1024 * 1024)
            val oversizedCoach =
                buildJsonObject {
                    put("draft", "keep")
                    put("snapshot", buildJsonObject { put("unknown_server_field", "a".repeat(4 * 1024 * 1024)) })
                }.toString()
            val details = (1..10).map { "$scope/company/id-$it" }
            val overview = "$scope/company/list"
            val coach = "$scope/thread/offer:legacy/coach"
            val es = "$scope/es/offer"
            val rows = mutableMapOf<String, CareerBlob>()
            importCareerPreferences(
                details + listOf(overview, coach, es),
                read = {
                    when (it) {
                        coach -> oversizedCoach
                        es -> oversizedCoach
                        else -> threeMiB
                    }
                },
                write = { rows[it.key] = it },
            )
            assertTrue(rows.containsKey(overview))
            assertEquals(5, rows.values.count { it.cacheBytes != null })
            assertFalse(rows.containsKey("$coach-snapshot"))
            assertEquals("""{"draft":"keep"}""", rows.getValue(coach).payload)
            assertEquals(oversizedCoach, rows.getValue(es).payload)
        }

    @Test
    fun importSkipsLegacyNullTombstonesWithoutFailing() =
        runTest {
            val clearedUi = "$scope/ui/thread-operation"
            val clearedCache = "$scope/company/stale"
            val kept = "$scope/es/offer"
            val rows = mutableMapOf<String, CareerBlob>()
            importCareerPreferences(
                listOf(clearedUi, clearedCache, kept),
                read = { key -> if (key == kept) """{"drafts":{}}""" else null },
                write = { rows[it.key] = it },
            )
            assertEquals(setOf(kept), rows.keys)
            assertEquals("""{"drafts":{}}""", rows.getValue(kept).payload)
        }

    @Test
    fun runtimeEvictionRespectsByteAndEntryBudgetsInRecencyOrder() {
        val newestFirst =
            listOf(
                CareerCacheEntry("new", 8),
                CareerCacheEntry("too-large-for-remaining-budget", 5),
                CareerCacheEntry("fits", 2),
                CareerCacheEntry("over-entry-limit", 0),
            )
        assertEquals(
            listOf("too-large-for-remaining-budget", "over-entry-limit"),
            careerCacheEvictions(newestFirst, maxBytes = 10, maxEntries = 2),
        )
    }
}
