package com.m57.hermescontrol.career

import com.m57.hermescontrol.data.remote.HermesApiService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class CareerCompanyDataTest {
    private val item =
        CareerCompanyDataItem(
            id = "a".repeat(32),
            company_id = "company-a",
            title = "企業説明会",
            body = "限定資料",
            version = 2,
            updated_at = "2026-11-27T00:00:00+00:00",
        )

    @Test
    fun draftValidatesUnicodeLimitsTagsAndSource() {
        val draft = CareerCompanyDataDraft(title = " 面接  ", category = " 選考 ", tags = "準備、質問,準備", body = " 本文 \n")
        assertNull(draft.validation())
        val payload = draft.payload()
        assertEquals(draft.id, payload.text("id"))
        assertTrue(Regex("[a-f0-9]{32}").matches(draft.id))
        assertEquals("面接", payload.text("title"))
        assertEquals("本文", payload.text("body"))
        assertEquals(JsonArray(listOf(JsonPrimitive("準備"), JsonPrimitive("質問"))), payload["tags"])
        assertNull(draft.copy(title = "😀".repeat(160), body = "😀".repeat(24_000)).validation())
        assertNotNull(draft.copy(title = "😀".repeat(161)).validation())
        assertNotNull(draft.copy(body = "😀".repeat(24_001)).validation())
        assertNotNull(draft.copy(tags = (1..13).joinToString(",")).validation())
        assertNotNull(draft.copy(sourceUrl = "https://user:secret@portal.test/").validation())
        assertNotNull(draft.copy(sourceUrl = "https://portal.test:99999/").validation())
        assertNotNull(draft.copy(sourceUrl = "http://portal.test/", excerpt = true).validation())
        assertNotNull(draft.copy(body = " ").validation())
    }

    @Test
    fun captureProducesReviewDraftWithSanitizedSourceAndNoActionForInvalidContent() {
        val url = "https://portal.test/notices/%E3%81%82?token=fixture#private"
        val draft = careerCapturedPage("""{"title":"応募案内","body":"1行目\n2行目"}""", url)!!
        assertEquals("応募案内", draft.title)
        assertEquals("1行目\n2行目", draft.body)
        assertEquals("https://portal.test/notices/%E3%81%82", draft.sourceUrl)
        assertTrue(draft.excerpt)
        assertNull(draft.validation())
        assertEquals(draft.sourceUrl, draft.payload().text("source_url"))
        assertEquals("マイページの抜粋", careerCapturedPage("""{"body":"資料"}""", url)?.title)
        assertNull(careerCapturedPage("""{"title":"案内","body":" "}""", url))
        assertNull(careerCapturedPage("null", url))
        assertNull(careerCapturedPage("{".repeat(150_001), url))
        assertNull(careerCapturedPage("""{"body":"資料"}""", "file:///secret"))
        assertEquals(
            "https://portal.test/notices/detail",
            careerCompanyDataSourceUrl("https://portal.test/notices/detail?q=説明会[東京]&id=1#sec", excerpt = true),
        )
        assertNull(careerCompanyDataSourceUrl("https://user:pass@portal.test/notices?q=1", excerpt = true))
        assertNull(careerCompanyDataSourceUrl("http://portal.test/notices?q=1", excerpt = true))
    }

    @Test
    fun serverSummariesAndChatReferencesCarryMetadataWithoutBody() {
        val wire =
            """
            {"items":[{"id":"a","company_id":"company-a","title":"案内","preview":"先頭","version":2,"updated_at":"time"}],
             "total":31,"next_offset":30}
            """.trimIndent()
        val page = Json { ignoreUnknownKeys = true }.decodeFromString<CareerCompanyDataPage>(wire)
        assertEquals("先頭", page.items.single().preview)
        assertEquals("", page.items.single().body)
        assertEquals(30, page.next_offset)
        val ref = item.toChatDataReference(item.company_id, "企業A")
        assertEquals(CareerChatDataReference(item.company_id, "企業A", item.id, item.title), ref)
        assertFalse(Json.encodeToString(ref).contains(item.body))
    }

    @Test
    fun repositoryRoutesCreateReviewEditSearchAndDeleteWithExpectedVersion() =
        runTest {
            val api = mockk<HermesApiService>()
            val repository = CareerCompanyDataRepository("owner", api) { "owner" }
            val note = CareerCompanyDataDraft(title = "面接", body = "本文")
            val captured = note.copy(excerpt = true, sourceUrl = "https://portal.test/path?token=fixture")
            val edited = CareerCompanyDataDraft(item).copy(body = "改訂")
            val page = CareerCompanyDataPage(listOf(item), next_offset = 60)
            coEvery { api.careerCreateCompanyData("company-a", note.payload()) } returns item
            coEvery { api.careerSaveCompanyPage("company-a", captured.payload()) } returns item
            val updated = item.copy(body = "改訂")
            coEvery { api.careerUpdateCompanyData("company-a", item.id, edited.payload()) } returns updated
            coEvery { api.careerCompanyData("company-a", "面接", 30) } returns page
            coEvery { api.careerCompanyDataItem("company-a", item.id) } returns item
            coEvery { api.careerDeleteCompanyData("company-a", item.id, item.version) } returns
                Json.decodeFromString("""{"deleted":true}""")
            assertEquals(item, repository.save("company-a", note))
            assertEquals(item, repository.saveExcerpt("company-a", captured))
            assertTrue(
                runCatching { repository.saveExcerpt("company-a", note) }.exceptionOrNull() is IllegalArgumentException,
            )
            assertEquals("改訂", repository.save("company-a", edited).body)
            assertEquals("2", edited.payload().text("expected_version"))
            assertFalse(edited.payload().containsKey("id"))
            assertEquals(page, repository.list("company-a", " 面接 ", 30))
            assertEquals(item, repository.get("company-a", item.id))
            repository.delete("company-a", item)
            coVerify(exactly = 1) { api.careerDeleteCompanyData("company-a", item.id, 2) }
        }

    @Test
    fun repositoryRejectsSwitchedOrUngatedConnectionBeforeAndAfterNetworkCall() =
        runTest {
            val api = mockk<HermesApiService>()
            var current: String? = "owner"
            val repository = CareerCompanyDataRepository("owner", api) { current }
            coEvery { api.careerCompanyDataItem("company-a", item.id) } coAnswers {
                current = "another-server"
                item
            }
            assertTrue(runCatching { repository.get("company-a", item.id) }.exceptionOrNull() is IllegalStateException)
            current = null
            assertTrue(runCatching { repository.delete("company-a", item) }.exceptionOrNull() is IllegalStateException)
            coVerify(exactly = 0) { api.careerDeleteCompanyData(any(), any(), any()) }
        }

    @Test
    fun oldPluginAndMissingItemHaveDifferentErrorMessages() {
        fun notFound(content: String) = HttpException(Response.error<String>(404, content.toResponseBody()))
        assertEquals(
            "資料が見つかりません。一覧を更新してください。",
            careerCompanyDataError(notFound("""{"detail":{"code":"company_data_missing"}}""")),
        )
        assertEquals("データ置き場に対応した就活サーバーが必要です。", careerCompanyDataError(notFound("""{"detail":"Not Found"}""")))
        assertThrows(IllegalArgumentException::class.java) { Json.decodeFromString<CareerCompanyDataPage>("{}") }
    }

    @Test
    fun onlyGeneralConsultationThreadsAreVisible() {
        assertTrue(CareerThread("global", "全体相談").isGeneralCareerThread())
        assertTrue(CareerThread("thread:g", "新規相談").isGeneralCareerThread())
        assertFalse(CareerThread("thread:c", "企業", company_id = "c").isGeneralCareerThread())
        assertFalse(CareerThread("thread:o", "募集", offer_id = "o").isGeneralCareerThread())
        assertFalse(CareerThread("company:c", "以前の企業").isGeneralCareerThread())
        assertFalse(CareerThread("offer:o", "以前の募集").isGeneralCareerThread())
    }
}
