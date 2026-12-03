package com.m57.hermescontrol.career

import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.data.remote.HermesApiService
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import retrofit2.HttpException
import java.net.URI
import java.util.UUID

@Serializable
data class CareerCompanyDataItem(
    val id: String,
    val company_id: String,
    val title: String,
    val category: String = "",
    val tags: List<String> = emptyList(),
    val source_url: String = "",
    val source: String = "manual",
    val body: String = "",
    val preview: String = "",
    val version: Int,
    val updated_at: String,
)

@Serializable
data class CareerCompanyDataPage(
    val items: List<CareerCompanyDataItem>,
    val next_offset: Int? = null,
)

internal fun careerCompanyDataId(): String = UUID.randomUUID().toString().replace("-", "")

internal data class CareerCompanyDataDraft(
    val id: String = careerCompanyDataId(),
    val title: String = "",
    val category: String = "",
    val tags: String = "",
    val sourceUrl: String = "",
    val body: String = "",
    val excerpt: Boolean = false,
    val version: Int? = null,
) {
    constructor(item: CareerCompanyDataItem) : this(
        id = item.id,
        title = item.title,
        category = item.category,
        tags = item.tags.joinToString("、"),
        sourceUrl = item.source_url,
        body = item.body,
        excerpt = item.source == "mypage",
        version = item.version,
    )

    private fun tagValues(): List<String> =
        tags
            .split(',', '、')
            .map(String::trim)
            .filter(String::isNotBlank)
            .distinct()

    fun validation(): String? =
        when {
            title.isBlank() || title.unicodeLength() > 160 -> {
                "タイトルを1〜160文字で入力してください。"
            }

            category.unicodeLength() > 60 -> {
                "分類は60文字以内で入力してください。"
            }

            tagValues().let { tags -> tags.size > 12 || tags.any { it.unicodeLength() > 40 } } -> {
                "タグは40文字以内で12件まで入力できます。"
            }

            body.isBlank() || body.unicodeLength() > 24_000 -> {
                "本文を1〜24,000文字で入力してください。"
            }

            sourceUrl.isBlank() && excerpt -> {
                "出典URLを入力してください。"
            }

            sourceUrl.isNotBlank() && careerCompanyDataSourceUrl(sourceUrl, excerpt) == null -> {
                "出典URLを確認してください。"
            }

            else -> {
                null
            }
        }

    fun payload(): JsonObject =
        buildJsonObject {
            if (version == null) put("id", id) else put("expected_version", version)
            put("title", title.trim())
            put("category", category.trim())
            put("tags", JsonArray(tagValues().map { JsonPrimitive(it) }))
            put("source_url", careerCompanyDataSourceUrl(sourceUrl, excerpt).orEmpty())
            put("body", body.trim())
        }
}

private fun String.unicodeLength(): Int = codePointCount(0, length)

internal fun careerCompanyDataSourceUrl(
    input: String,
    excerpt: Boolean,
): String? =
    runCatching {
        val value = input.trim()
        require(value.length <= 2048)
        if (excerpt) {
            val parsed = value.toHttpUrlOrNull() ?: return null
            require(
                parsed.isHttps &&
                    parsed.host.isNotBlank() &&
                    parsed.username.isEmpty() &&
                    parsed.password.isEmpty(),
            )
            require(parsed.port in 1..65535)
            val stripped = value.substringBefore('#').substringBefore('?')
            val strippedUri = URI(stripped)
            require(
                strippedUri.scheme.equals("https", true) &&
                    !strippedUri.host.isNullOrBlank() &&
                    strippedUri.rawUserInfo == null &&
                    strippedUri.port <= 65535,
            )
            stripped
        } else {
            val uri = URI(value)
            require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true))
            require(!uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port <= 65535)
            value
        }
    }.getOrNull()

internal class CareerCompanyDataRepository(
    private val scope: String,
    private val api: HermesApiService = ApiClient.hermesApi,
    private val currentScope: () -> String? = { careerScope().takeIf { AuthManager.isGatedMode() } },
) {
    private suspend fun <T> scoped(call: suspend () -> T): T {
        fun checkScope() = check(scope == currentScope()) { "接続先が変わりました。就活Appを開き直してください。" }
        checkScope()
        return call().also { checkScope() }
    }

    suspend fun list(
        companyId: String,
        query: String,
        offset: Int = 0,
    ): CareerCompanyDataPage = scoped { api.careerCompanyData(companyId, query.trim(), offset) }

    suspend fun get(
        companyId: String,
        id: String,
    ): CareerCompanyDataItem = scoped { api.careerCompanyDataItem(companyId, id) }

    suspend fun save(
        companyId: String,
        draft: CareerCompanyDataDraft,
    ): CareerCompanyDataItem =
        scoped {
            check(draft.validation() == null)
            val payload = draft.payload()
            when {
                draft.version != null -> api.careerUpdateCompanyData(companyId, draft.id, payload)
                draft.excerpt -> api.careerSaveCompanyPage(companyId, payload)
                else -> api.careerCreateCompanyData(companyId, payload)
            }
        }

    suspend fun saveExcerpt(
        companyId: String,
        draft: CareerCompanyDataDraft,
    ): CareerCompanyDataItem {
        require(draft.excerpt && draft.version == null)
        return save(companyId, draft)
    }

    suspend fun delete(
        companyId: String,
        item: CareerCompanyDataItem,
    ) = scoped { api.careerDeleteCompanyData(companyId, item.id, item.version) }
}

internal fun careerCompanyDataError(error: Exception): String {
    if (error is HttpException && error.code() == 404) {
        return when (careerErrorCode(error)) {
            "company_data_missing" -> "資料が見つかりません。一覧を更新してください。"
            "company_missing" -> "企業が見つかりません。企業一覧を更新してください。"
            else -> "データ置き場に対応した就活サーバーが必要です。"
        }
    }
    return careerError(error)
}
