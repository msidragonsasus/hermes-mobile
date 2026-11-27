package com.m57.hermescontrol.career

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import java.util.UUID

@Serializable
data class CareerPendingOperation(
    val action: String,
    val payload: JsonObject,
)

/** One explicit pending operation per server/profile. Never auto-flushed on reconnect. */
class CareerLocalStore(
    context: Context,
    private val scope: String,
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun storage(): CareerStorage = CareerStorage.get(appContext).prepare()

    private suspend fun preferences() = storage().preferences

    suspend fun uiValue(key: String): String? =
        withContext(Dispatchers.IO) {
            val scopedKey = "$scope/ui/$key"
            val store = storage()
            if (careerBlobKind(scopedKey) ==
                null
            ) {
                store.preferences.getString(scopedKey, null)
            } else {
                store.read(scopedKey)
            }
        }

    suspend fun saveUiValue(
        key: String,
        value: String?,
    ) = withContext(Dispatchers.IO) {
        val scopedKey = "$scope/ui/$key"
        val store = storage()
        if (careerBlobKind(scopedKey) == null) {
            check(
                store.preferences
                    .edit()
                    .putString(scopedKey, value)
                    .commit(),
            ) { "端末に保存できません。入力は保持しています。" }
        } else {
            store.save(scopedKey, value)
        }
    }

    internal suspend fun stageConversationDraft(
        entry: CareerNewConversation,
        draft: String,
        recoveryKey: String,
        recoveryEntries: List<CareerNewConversation>,
    ) = withContext(Dispatchers.IO) {
        val store = storage()
        store.saveCoach(
            "$scope/thread/${entry.threadId}/coach",
            json.encodeToString(CareerCoachCache(draft = draft)),
            snapshot = null,
        )
        check(
            store.preferences
                .edit()
                .putString("$scope/ui/${entry.registryKey}", json.encodeToString(entry))
                .putString("$scope/ui/$recoveryKey", json.encodeToString(recoveryEntries))
                .commit(),
        ) { "相談の下書きを端末に保存できません。" }
    }

    suspend fun hasPendingThread(threadId: String): Boolean =
        withContext(Dispatchers.IO) {
            val mainKey = if (threadId == "global") "$scope/coach" else "$scope/thread/$threadId/coach"
            val legacyPrefix =
                threadId
                    .removePrefix("offer:")
                    .takeIf {
                        threadId.startsWith("offer:")
                    }?.let { "$scope/es-conversation:$it:" }
            val store = storage()

            fun hasPending(raw: String?) =
                raw?.let { json.decodeFromString<CareerCoachCache>(it).pending != null } == true
            hasPending(store.read(mainKey)) ||
                (legacyPrefix != null && store.coachKeys(legacyPrefix).any { hasPending(store.read(it)) })
        }

    suspend fun legacyDraftThreads(): List<String> =
        withContext(Dispatchers.IO) {
            val prefix = "$scope/thread/"
            val store = storage()
            store.coachKeys(prefix).mapNotNull { key ->
                val id = key.removePrefix(prefix).removeSuffix("/coach")
                if (!id.startsWith("company:") && !id.startsWith("offer:")) return@mapNotNull null
                val cache = store.read(key)?.let { json.decodeFromString<CareerCoachCache>(it) }
                id.takeIf {
                    cache?.draft?.isNotBlank() == true || cache?.pending != null ||
                        !cache?.revisionDrafts.isNullOrEmpty()
                }
            }
        }

    suspend fun pending(): CareerPendingOperation? =
        withContext(Dispatchers.IO) {
            storage().read("$scope/pending")?.let { json.decodeFromString<CareerPendingOperation>(it) }
        }

    suspend fun savePending(value: CareerPendingOperation?) =
        withContext(Dispatchers.IO) {
            storage().save("$scope/pending", value?.let { json.encodeToString(it) })
        }

    suspend fun cache(value: CareerSnapshot) =
        withContext(Dispatchers.IO) {
            storage().save("$scope/cache", json.encodeToString(value))
        }

    suspend fun cached(): CareerSnapshot? =
        withContext(Dispatchers.IO) {
            storage().read("$scope/cache")?.let { json.decodeFromString<CareerSnapshot>(it) }
        }

    internal suspend fun importedLoginAccounts(): List<ShukatsuLoginAccount> =
        withContext(Dispatchers.IO) {
            storage()
                .read("$scope/imported-login-accounts")
                ?.let { json.decodeFromString<List<ShukatsuLoginAccount>>(it) }
                .orEmpty()
        }

    internal suspend fun saveImportedLoginAccounts(value: List<ShukatsuLoginAccount>) =
        withContext(Dispatchers.IO) {
            storage().save("$scope/imported-login-accounts", json.encodeToString(value))
        }

    internal suspend fun companyLoginAccounts(companyId: String): List<ShukatsuLoginAccount> =
        uiValue("company-logins/$companyId")?.let { json.decodeFromString<List<ShukatsuLoginAccount>>(it) }
            ?: importedLoginAccounts().filter { companyId == "shukatsu:Company:" + it.companySourceId }

    internal suspend fun saveCompanyLoginAccounts(
        companyId: String,
        accounts: List<ShukatsuLoginAccount>,
    ) {
        saveUiValue("company-logins/$companyId", json.encodeToString(accounts))
    }

    suspend fun enabled(): Boolean = withContext(Dispatchers.IO) { preferences().getBoolean("$scope/enabled", false) }

    suspend fun companyCache(id: String?): String? =
        withContext(Dispatchers.IO) {
            storage().read("$scope/company/${id ?: "list"}")
        }

    suspend fun saveCompanyCache(
        id: String?,
        value: String,
    ) = withContext(Dispatchers.IO) {
        storage().save("$scope/company/${id ?: "list"}", value)
    }

    suspend fun invalidateCompanyCache(id: String) =
        withContext(Dispatchers.IO) {
            storage().remove(listOf("$scope/company/$id", "$scope/company/list"))
        }

    suspend fun noticeCursor(): Long = withContext(Dispatchers.IO) { preferences().getLong("$scope/notice_cursor", 0) }

    suspend fun noticePolicyReady(): Boolean =
        withContext(Dispatchers.IO) {
            preferences().getBoolean("$scope/notice_policy_v2", false)
        }

    suspend fun noticeDeliveredCursor(company: String): Long =
        withContext(Dispatchers.IO) {
            preferences().getLong("$scope/notice-delivered/$company", 0)
        }

    suspend fun saveNoticeDeliveredCursor(
        company: String,
        cursor: Long,
    ) = withContext(Dispatchers.IO) {
        check(preferences().edit().putLong("$scope/notice-delivered/$company", cursor).commit())
    }

    suspend fun initializeNoticePolicy(cursor: Long) =
        withContext(Dispatchers.IO) {
            check(
                preferences()
                    .edit()
                    .putLong("$scope/notice_cursor", cursor)
                    .putBoolean("$scope/notice_policy_v2", true)
                    .commit(),
            )
        }

    suspend fun noticeGroup(company: String): List<CareerNotice> =
        withContext(Dispatchers.IO) {
            storage()
                .read("$scope/notice-group/$company")
                ?.let { json.decodeFromString<List<CareerNotice>>(it) }
                .orEmpty()
        }

    suspend fun saveNoticeGroup(
        company: String,
        notices: List<CareerNotice>,
    ) = withContext(Dispatchers.IO) {
        storage().save(
            "$scope/notice-group/$company",
            notices.takeIf { it.isNotEmpty() }?.let { json.encodeToString(it) },
        )
    }

    suspend fun saveNoticeCursor(value: Long) =
        withContext(Dispatchers.IO) {
            check(preferences().edit().putLong("$scope/notice_cursor", value).commit())
        }

    suspend fun notificationsEnabled(): Boolean =
        withContext(Dispatchers.IO) {
            preferences().getBoolean("$scope/notifications", false)
        }

    suspend fun setNotificationsEnabled(value: Boolean) =
        withContext(Dispatchers.IO) {
            check(preferences().edit().putBoolean("$scope/notifications", value).commit())
        }

    suspend fun gmailAccountEmail(): String? =
        withContext(Dispatchers.IO) {
            preferences().getString("$scope/gmail-account-email", null)?.takeIf { it.isNotBlank() }
        }

    internal suspend fun gmailCheckpoint(key: String): CareerGmailCheckpoint =
        withContext(Dispatchers.IO) {
            storage()
                .read("$scope/gmail-checkpoint/$key")
                ?.let { json.decodeFromString<CareerGmailCheckpoint>(it) } ?: CareerGmailCheckpoint()
        }

    internal suspend fun saveGmailCheckpoint(
        key: String,
        value: CareerGmailCheckpoint,
    ) = withContext(Dispatchers.IO) {
        storage().save("$scope/gmail-checkpoint/$key", json.encodeToString(value))
    }

    suspend fun setGmailAccountEmail(value: String?) =
        withContext(Dispatchers.IO) {
            val editor = preferences().edit()
            if (value.isNullOrBlank()) {
                editor.remove("$scope/gmail-account-email")
            } else {
                editor.putString("$scope/gmail-account-email", value)
            }
            check(editor.commit()) { "Googleアカウント情報を端末内に保存できません。" }
        }

    suspend fun notificationRoute(notice: CareerNotice): String = notificationGroupRoute(listOf(notice))

    suspend fun notificationGroupRoute(notices: List<CareerNotice>): String =
        withContext(Dispatchers.IO) {
            val notice = notices.first()
            val key = "$scope/notice-route/company/${notice.company_id}"
            val route =
                buildJsonObject {
                    put("scope", scope)
                    put("company_id", notice.company_id)
                    put("notices", json.encodeToJsonElement(notices))
                    if (notices.size == 1) {
                        put("notice_id", notice.id)
                        put("kind", notice.source_ref?.kind.orEmpty())
                    }
                }
            storage().saveNoticeRoute(key, { UUID.randomUUID().toString() }, route.toString())
        }

    suspend fun resolveNotificationDestination(token: String): JsonObject? =
        withContext(Dispatchers.IO) {
            if (!Regex("[a-f0-9-]{36}").matches(token)) return@withContext null
            storage()
                .read("notice-route:$token")
                ?.let { json.decodeFromString<JsonObject>(it) }
                ?.takeIf { it.text("scope") == scope }
        }

    suspend fun resolveNotificationRoute(token: String): String? =
        resolveNotificationDestination(token)?.text("company_id")

    suspend fun coach(): CareerCoachCache? =
        withContext(Dispatchers.IO) {
            val (state, snapshot) = storage().readCoach("$scope/coach") ?: return@withContext null
            val cache = json.decodeFromString<CareerCoachCache>(state)
            cache.copy(snapshot = snapshot?.let { json.decodeFromString<CareerCoachSnapshot>(it) } ?: cache.snapshot)
        }

    /** A null snapshot saves the local state while retaining any cached server history. */
    suspend fun saveCoach(value: CareerCoachCache) =
        withContext(Dispatchers.IO) {
            storage().saveCoach(
                "$scope/coach",
                json.encodeToString(value.copy(snapshot = null)),
                value.snapshot?.let { json.encodeToString(it) },
            )
        }

    suspend fun setEnabled(value: Boolean) =
        withContext(Dispatchers.IO) {
            check(preferences().edit().putBoolean("$scope/enabled", value).commit())
        }

    suspend fun esCache(offerId: String): String? =
        withContext(Dispatchers.IO) {
            storage().read("$scope/es/$offerId")
        }

    suspend fun saveEsCache(
        offerId: String,
        value: String,
    ) = withContext(Dispatchers.IO) {
        storage().save("$scope/es/$offerId", value)
    }
}
