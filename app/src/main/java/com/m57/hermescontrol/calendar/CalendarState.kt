package com.m57.hermescontrol.calendar

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.HomeRepository
import com.m57.hermescontrol.home.homeFailureOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

internal const val HOME_CALENDAR_PROVIDER = "hermes_calendar"
internal const val HOME_TODAY_HUB_PROVIDER = "hermes_today_hub"

internal class CalendarController(
    private val scope: String,
    private val repository: HomeRepository,
    private val appContext: Context? = null,
) {
    private val profile = AppScope.PROFILE
    private val api get() = ApiClient.hermesApi
    private val mutex = Mutex()

    private val monthCache = mutableStateMapOf<String, CalendarMonthResponse>()
    private val deviceMonthCache = mutableStateMapOf<String, List<CalendarEntry>>()

    var activeMonth by mutableStateOf(YearMonth.from(currentJstDate()))
        private set
    var selectedDate by mutableStateOf(currentJstDate())
        private set
    var loading by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var syncing by mutableStateOf(false)
        private set
    var failure by mutableStateOf<HomeFailure?>(null)
        private set
    var statusNotice by mutableStateOf<String?>(null)
        private set

    var workplaces by mutableStateOf<List<Workplace>>(emptyList())
        private set
    var settings by mutableStateOf(CalendarSettings())
        private set
    var googleCalendars by mutableStateOf<List<GoogleCalendarInfo>>(emptyList())
        private set
    var googleStatus by mutableStateOf(GoogleCalendarStatus())
        private set

    val activeResponse: CalendarMonthResponse?
        get() = monthCache[activeMonth.toApiMonth()]

    val activeEntries: List<CalendarEntry>
        get() {
            val key = activeMonth.toApiMonth()
            val serverEntries = monthCache[key]?.entries.orEmpty()
            val devEntries = deviceMonthCache[key].orEmpty()
            return mergeDeviceCalendarEntries(serverEntries, devEntries)
        }

    val activeSummary: CalendarSummary
        get() = activeResponse?.summary ?: summarizeEntriesForMonth(activeMonth, activeEntries)

    private fun current() = scope == AppScope.connectionKey()

    private fun current(epoch: Long) = current() && epoch % 2L == 0L && epoch == AuthManager.connectionEpoch.value

    fun clearStatusNotice() {
        statusNotice = null
    }

    suspend fun restoreCachedCurrentMonth() {
        try {
            val payload = repository.dao.provider(scope, HOME_CALENDAR_PROVIDER)?.metadata
            if (!payload.isNullOrBlank() && current()) {
                val decoded = repository.json.decodeFromString<CalendarMonthResponse>(payload)
                if (decoded.month !in monthCache) {
                    monthCache[decoded.month] = decoded
                    googleStatus = decoded.googleStatus
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
        reloadDeviceCalendar(activeMonth)
    }

    suspend fun reloadDeviceCalendar(month: YearMonth = activeMonth) {
        val ctx = appContext ?: return
        val key = month.toApiMonth()
        val items =
            withContext(Dispatchers.IO) {
                DeviceCalendarBridge.queryMonthEvents(ctx, month)
            }
        if (current()) {
            deviceMonthCache[key] = items
        }
    }

    fun selectDate(date: LocalDate) {
        selectedDate = date
        val targetMonth = YearMonth.from(date)
        if (targetMonth != activeMonth) {
            activeMonth = targetMonth
        }
    }

    fun shiftMonth(deltaMonths: Long) {
        val next = activeMonth.plusMonths(deltaMonths)
        activeMonth = next
        val today = currentJstDate()
        selectedDate =
            if (YearMonth.from(today) == next) {
                today
            } else {
                next.atDay(selectedDate.dayOfMonth.coerceAtMost(next.lengthOfMonth()))
            }
    }

    fun jumpToToday() {
        val today = currentJstDate()
        activeMonth = YearMonth.from(today)
        selectedDate = today
    }

    suspend fun loadMonth(
        month: YearMonth = activeMonth,
        userInitiated: Boolean = false,
    ): HomeFailure? {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch)) return HomeFailure.Generic
        val monthKey = month.toApiMonth()
        reloadDeviceCalendar(month)
        return mutex.withLock {
            if (!current(epoch)) return@withLock HomeFailure.Generic
            if (!AuthManager.isGatedMode()) {
                failure = HomeFailure.NotGated
                return@withLock HomeFailure.NotGated
            }
            if (userInitiated) {
                refreshing = true
            } else if (monthKey !in monthCache) {
                loading = true
            }
            try {
                val response = api.calendarMonth(profile, monthKey)
                if (!current(epoch)) return@withLock HomeFailure.Generic
                acceptMonth(response)
                googleStatus = response.googleStatus
                failure = null
                null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val result = homeFailureOf(error)
                if (current(epoch)) failure = result
                result
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    suspend fun loadWorkplaces() {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) return
        try {
            val response = api.calendarWorkplaces(profile)
            if (current(epoch)) {
                workplaces = response.workplaces
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
    }

    suspend fun loadSyncConfig() {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) return
        try {
            val res = api.calendarGoogleCalendars(profile)
            if (current(epoch)) {
                googleCalendars = res.calendars
                googleStatus = res.status
                settings = res.settings
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            runCatching { api.calendarSettings(profile) }.onSuccess {
                if (current(epoch)) settings = it.settings
            }
        }
    }

    suspend fun updateSettings(patch: CalendarSettingsPatch): Result<CalendarSettings> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("この接続方式では設定を保存できません"))
        }
        return mutex.withLock {
            saving = true
            try {
                val updated = api.updateCalendarSettings(profile, patch).settings
                if (current(epoch)) {
                    settings = updated
                    refreshAffectedMonthsLocked(activeMonth.toApiMonth(), activeMonth.toApiMonth())
                }
                Result.success(updated)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }

    suspend fun triggerSync(pushDeadlines: Boolean = false): Result<CalendarSyncResponse> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("同期できません"))
        }
        reloadDeviceCalendar(activeMonth)
        return mutex.withLock {
            syncing = true
            try {
                val res = api.syncCalendar(profile, activeMonth.toApiMonth(), pushDeadlines = pushDeadlines)
                if (current(epoch)) {
                    refreshAffectedMonthsLocked(activeMonth.toApiMonth(), activeMonth.toApiMonth())
                    statusNotice =
                        if (res.pushErrors.isNotEmpty()) {
                            "同期完了（Google書込エラー ${res.pushErrors.size}件）"
                        } else if (res.pushedToGoogle > 0) {
                            "同期完了（Googleへ${res.pushedToGoogle}件反映）"
                        } else {
                            "カレンダーと締切を最新にしました"
                        }
                }
                Result.success(res)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                syncing = false
            }
        }
    }

    suspend fun pushEntryToGoogle(
        entryId: String,
        calendarId: String? = null,
    ): Result<CalendarEntry> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("Googleカレンダーへ送信できません"))
        }
        return mutex.withLock {
            saving = true
            try {
                val res = api.pushCalendarEntryToGoogle(profile, entryId, CalendarPushGoogleRequest(calendarId))
                if (current(epoch)) {
                    refreshAffectedMonthsLocked(res.entry.start.take(7), res.entry.end.take(7))
                    statusNotice = "Googleカレンダーに反映しました"
                }
                Result.success(res.entry)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }

    suspend fun saveEntry(
        existingId: String?,
        request: CalendarEntryRequest,
    ): Result<CalendarEntry> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch)) return Result.failure(IllegalStateException("接続状態が変更されました"))
        if (!AuthManager.isGatedMode()) return Result.failure(IllegalStateException("この接続方式では保存できません"))
        return mutex.withLock {
            if (!current(epoch)) return@withLock Result.failure(IllegalStateException("接続状態が変更されました"))
            saving = true
            try {
                val response =
                    if (existingId == null) {
                        val id = request.id ?: "mob-${UUID.randomUUID().toString().replace("-", "").take(12)}"
                        api.addCalendarEntry(profile, request.copy(id = id))
                    } else {
                        api.editCalendarEntry(profile, existingId, request.copy(id = null))
                    }
                val saved = response.entry
                if (current(epoch)) {
                    refreshAffectedMonthsLocked(saved.start.take(7), saved.end.take(7))
                    failure = null
                    response.googlePushError?.let {
                        statusNotice = "保存しました（Google同期失敗: $it）"
                    }
                }
                Result.success(saved)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }

    suspend fun deleteEntry(entry: CalendarEntry): Result<Unit> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch)) return Result.failure(IllegalStateException("接続状態が変更されました"))
        if (!AuthManager.isGatedMode()) return Result.failure(IllegalStateException("この接続方式では削除できません"))
        return mutex.withLock {
            if (!current(epoch)) return@withLock Result.failure(IllegalStateException("接続状態が変更されました"))
            saving = true
            try {
                api.deleteCalendarEntry(profile, entry.id)
                if (current(epoch)) {
                    refreshAffectedMonthsLocked(entry.start.take(7), entry.end.take(7))
                    failure = null
                }
                Result.success(Unit)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }

    private suspend fun refreshAffectedMonthsLocked(
        startMonth: String,
        endMonth: String,
    ) {
        val currentMonthKey = YearMonth.from(currentJstDate()).toApiMonth()
        val activeKey = activeMonth.toApiMonth()
        val monthsToRefresh =
            linkedSetOf(activeKey).apply {
                if (startMonth == currentMonthKey || endMonth == currentMonthKey) add(currentMonthKey)
            }
        for (monthKey in monthsToRefresh) {
            runCatching { api.calendarMonth(profile, monthKey) }
                .onSuccess {
                    acceptMonth(it)
                    if (monthKey == activeKey) googleStatus = it.googleStatus
                }
        }
    }

    private suspend fun acceptMonth(response: CalendarMonthResponse) {
        monthCache[response.month] = response
        if (response.month == YearMonth.from(currentJstDate()).toApiMonth()) {
            runCatching {
                repository.dao.cacheCalendar(scope, repository.json.encodeToString(response))
            }
        }
    }
}

internal class PayrollController(
    private val scope: String,
) {
    private val profile = AppScope.PROFILE
    private val api get() = ApiClient.hermesApi
    private val mutex = Mutex()

    var activeMonth by mutableStateOf(YearMonth.from(currentJstDate()))
        private set
    var mode by mutableStateOf("calendar")
        private set
    var payroll by mutableStateOf<PayrollResponse?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var failure by mutableStateOf<HomeFailure?>(null)
        private set

    private fun current(epoch: Long) =
        epoch % 2L == 0L && epoch == AuthManager.connectionEpoch.value && scope == AppScope.connectionKey()

    fun shiftMonth(deltaMonths: Long) {
        activeMonth = activeMonth.plusMonths(deltaMonths)
    }

    fun jumpToToday() {
        activeMonth = YearMonth.from(currentJstDate())
    }

    fun selectMode(newMode: String) {
        if (newMode == "calendar" || newMode == "cutoff") {
            mode = newMode
        }
    }

    suspend fun load(userInitiated: Boolean = false): HomeFailure? {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch)) return HomeFailure.Generic
        return mutex.withLock {
            if (!current(epoch)) return@withLock HomeFailure.Generic
            if (!AuthManager.isGatedMode()) {
                failure = HomeFailure.NotGated
                return@withLock HomeFailure.NotGated
            }
            if (userInitiated) {
                refreshing = true
            } else if (payroll == null) {
                loading = true
            }
            try {
                val res =
                    api.calendarPayroll(
                        profile = profile,
                        month = activeMonth.toApiMonth(),
                        year = activeMonth.year.toString(),
                        mode = mode,
                    )
                if (!current(epoch)) return@withLock HomeFailure.Generic
                payroll = res
                failure = null
                null
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val result = homeFailureOf(error)
                if (current(epoch)) failure = result
                result
            } finally {
                loading = false
                refreshing = false
            }
        }
    }

    suspend fun saveWorkplace(
        existingId: String?,
        request: WorkplaceRequest,
    ): Result<Workplace> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("保存できません"))
        }
        return mutex.withLock {
            saving = true
            try {
                val saved =
                    if (existingId == null) {
                        api.createCalendarWorkplace(profile, request).workplace
                    } else {
                        api.updateCalendarWorkplace(profile, existingId, request).workplace
                    }
                if (current(epoch)) {
                    runCatching {
                        api.calendarPayroll(
                            profile = profile,
                            month = activeMonth.toApiMonth(),
                            year = activeMonth.year.toString(),
                            mode = mode,
                        )
                    }.onSuccess { payroll = it }
                }
                Result.success(saved)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }

    suspend fun deleteWorkplace(id: String): Result<Unit> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("削除できません"))
        }
        return mutex.withLock {
            saving = true
            try {
                api.deleteCalendarWorkplace(profile, id)
                if (current(epoch)) {
                    runCatching {
                        api.calendarPayroll(
                            profile = profile,
                            month = activeMonth.toApiMonth(),
                            year = activeMonth.year.toString(),
                            mode = mode,
                        )
                    }.onSuccess { payroll = it }
                }
                Result.success(Unit)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }

    suspend fun updateAnnualCap(capYen: Int): Result<Unit> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("更新できません"))
        }
        return mutex.withLock {
            saving = true
            try {
                api.updateCalendarSettings(profile, CalendarSettingsPatch(annualIncomeCapYen = capYen))
                if (current(epoch)) {
                    runCatching {
                        api.calendarPayroll(
                            profile = profile,
                            month = activeMonth.toApiMonth(),
                            year = activeMonth.year.toString(),
                            mode = mode,
                        )
                    }.onSuccess { payroll = it }
                }
                Result.success(Unit)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Result.failure(error)
            } finally {
                saving = false
            }
        }
    }
}

internal class TodayHubSource(
    private val scope: String,
    private val repository: HomeRepository,
    private val appContext: Context? = null,
) {
    private val profile = AppScope.PROFILE
    private val api get() = ApiClient.hermesApi

    var hub by mutableStateOf<TodayHubResponse?>(null)
        private set
    var deviceTodayEntries by mutableStateOf<List<CalendarEntry>>(emptyList())
        private set
    var failure by mutableStateOf<HomeFailure?>(null)
        private set
    var saving by mutableStateOf(false)
        private set

    val mergedSchedule: List<CalendarEntry>
        get() = mergeDeviceCalendarEntries(hub?.schedule.orEmpty(), deviceTodayEntries)

    private fun current(epoch: Long) =
        epoch % 2L == 0L && epoch == AuthManager.connectionEpoch.value && scope == AppScope.connectionKey()

    suspend fun restore() {
        try {
            val payload = repository.dao.provider(scope, HOME_TODAY_HUB_PROVIDER)?.metadata
            if (!payload.isNullOrBlank() && scope == AppScope.connectionKey()) {
                hub = repository.json.decodeFromString<TodayHubResponse>(payload)
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
        refreshDeviceToday()
    }

    suspend fun refreshDeviceToday() {
        val ctx = appContext ?: return
        val items =
            withContext(Dispatchers.IO) {
                DeviceCalendarBridge.queryDayEvents(ctx, currentJstDate())
            }
        if (scope == AppScope.connectionKey()) {
            deviceTodayEntries = items
        }
    }

    suspend fun load(visible: Boolean = true) {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch)) return
        refreshDeviceToday()
        if (!visible) {
            failure = null
            return
        }
        if (!AuthManager.isGatedMode()) {
            failure = HomeFailure.NotGated
            return
        }
        try {
            val response = api.calendarTodayHub(profile, includeGoogle = true)
            if (!current(epoch)) return
            hub = response
            failure = null
            runCatching {
                repository.dao.cacheTodayHub(scope, repository.json.encodeToString(response))
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (current(epoch)) failure = homeFailureOf(error)
        }
    }

    suspend fun addTodo(request: TodoCreateRequest): Result<ManualTodo> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("保存できません"))
        }
        saving = true
        return try {
            val created = api.addCalendarTodo(profile, request).todo
            load(true)
            Result.success(created)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Result.failure(error)
        } finally {
            saving = false
        }
    }

    suspend fun toggleTodoDone(
        todoId: String,
        done: Boolean,
    ): Result<ManualTodo> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("更新できません"))
        }
        saving = true
        return try {
            val updated = api.updateCalendarTodo(profile, todoId, TodoPatchRequest(done = done)).todo
            load(true)
            Result.success(updated)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Result.failure(error)
        } finally {
            saving = false
        }
    }

    suspend fun deleteTodo(todoId: String): Result<Unit> {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch) || !AuthManager.isGatedMode()) {
            return Result.failure(IllegalStateException("削除できません"))
        }
        saving = true
        return try {
            api.deleteCalendarTodo(profile, todoId)
            load(true)
            Result.success(Unit)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Result.failure(error)
        } finally {
            saving = false
        }
    }
}

@Composable
internal fun rememberTodayHubSource(
    scope: String,
    repository: HomeRepository,
): TodayHubSource {
    val ctx = LocalContext.current.applicationContext
    val source = remember(scope, repository, ctx) { TodayHubSource(scope, repository, ctx) }
    LaunchedEffect(source) { source.restore() }
    return source
}

internal class HomeCalendarSource(
    private val scope: String,
    private val repository: HomeRepository,
    private val appContext: Context? = null,
) {
    private val profile = AppScope.PROFILE
    private val api get() = ApiClient.hermesApi

    var month by mutableStateOf<CalendarMonthResponse?>(null)
        private set
    var failure by mutableStateOf<HomeFailure?>(null)
        private set

    private fun current(epoch: Long) =
        epoch % 2L == 0L && epoch == AuthManager.connectionEpoch.value && scope == AppScope.connectionKey()

    suspend fun restore() {
        try {
            val payload = repository.dao.provider(scope, HOME_CALENDAR_PROVIDER)?.metadata
            if (!payload.isNullOrBlank() && scope == AppScope.connectionKey()) {
                month = repository.json.decodeFromString<CalendarMonthResponse>(payload)
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
        }
    }

    suspend fun load(visible: Boolean) {
        val epoch = AuthManager.connectionEpoch.value
        if (!current(epoch)) return
        if (!visible) {
            failure = null
            return
        }
        if (!AuthManager.isGatedMode()) {
            failure = HomeFailure.NotGated
            return
        }
        try {
            val currentMonth = YearMonth.from(currentJstDate())
            val response = api.calendarMonth(profile, currentMonth.toApiMonth())
            if (!current(epoch)) return
            val deviceEvents =
                appContext?.let { ctx ->
                    withContext(Dispatchers.IO) { DeviceCalendarBridge.queryMonthEvents(ctx, currentMonth) }
                }.orEmpty()
            month =
                if (deviceEvents.isEmpty()) {
                    response
                } else {
                    response.copy(entries = mergeDeviceCalendarEntries(response.entries, deviceEvents))
                }
            failure = null
            runCatching {
                repository.dao.cacheCalendar(scope, repository.json.encodeToString(response))
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (current(epoch)) failure = homeFailureOf(error)
        }
    }
}

@Composable
internal fun rememberHomeCalendarSource(
    scope: String,
    repository: HomeRepository,
): HomeCalendarSource {
    val ctx = LocalContext.current.applicationContext
    val source = remember(scope, repository, ctx) { HomeCalendarSource(scope, repository, ctx) }
    LaunchedEffect(source) { source.restore() }
    return source
}
