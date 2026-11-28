package com.m57.hermescontrol.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.m57.hermescontrol.data.local.AppScope
import com.m57.hermescontrol.data.local.AuthManager
import com.m57.hermescontrol.data.remote.ApiClient
import com.m57.hermescontrol.home.HomeFailure
import com.m57.hermescontrol.home.HomeRepository
import com.m57.hermescontrol.home.homeFailureOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

internal const val HOME_CALENDAR_PROVIDER = "hermes_calendar"

internal class CalendarController(
    private val scope: String,
    private val repository: HomeRepository,
) {
    private val profile = AppScope.PROFILE
    private val api get() = ApiClient.hermesApi
    private val mutex = Mutex()

    private val monthCache = mutableStateMapOf<String, CalendarMonthResponse>()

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
    var failure by mutableStateOf<HomeFailure?>(null)
        private set

    val activeResponse: CalendarMonthResponse?
        get() = monthCache[activeMonth.toApiMonth()]

    val activeEntries: List<CalendarEntry>
        get() = activeResponse?.entries.orEmpty()

    val activeSummary: CalendarSummary
        get() = activeResponse?.summary ?: summarizeEntriesForMonth(activeMonth, activeEntries)

    private fun current() = scope == AppScope.connectionKey()

    private fun current(epoch: Long) = current() && epoch % 2L == 0L && epoch == AuthManager.connectionEpoch.value

    suspend fun restoreCachedCurrentMonth() {
        try {
            val payload = repository.dao.provider(scope, HOME_CALENDAR_PROVIDER)?.metadata
            if (!payload.isNullOrBlank() && current()) {
                val decoded = repository.json.decodeFromString<CalendarMonthResponse>(payload)
                if (decoded.month !in monthCache) {
                    monthCache[decoded.month] = decoded
                }
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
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
                val saved =
                    if (existingId == null) {
                        val id = request.id ?: "mob-${UUID.randomUUID().toString().replace("-", "").take(12)}"
                        api.addCalendarEntry(profile, request.copy(id = id)).entry
                    } else {
                        api.editCalendarEntry(profile, existingId, request.copy(id = null)).entry
                    }
                if (current(epoch)) {
                    refreshAffectedMonthsLocked(saved.start.take(7), saved.end.take(7))
                    failure = null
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
                .onSuccess { acceptMonth(it) }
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

internal class HomeCalendarSource(
    private val scope: String,
    private val repository: HomeRepository,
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
            val currentMonth = YearMonth.from(currentJstDate()).toApiMonth()
            val response = api.calendarMonth(profile, currentMonth)
            if (!current(epoch)) return
            month = response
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
    val source = remember(scope, repository) { HomeCalendarSource(scope, repository) }
    LaunchedEffect(source) { source.restore() }
    return source
}
