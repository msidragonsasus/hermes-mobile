package com.m57.hermescontrol.data.remote

import com.m57.hermescontrol.data.model.AchievementsResponse
import com.m57.hermescontrol.data.model.ActionResponse
import com.m57.hermescontrol.data.model.ActionStatusResponse
import com.m57.hermescontrol.data.model.ActiveProfileResponse
import com.m57.hermescontrol.data.model.AddMcpServerRequest
import com.m57.hermescontrol.data.model.AgentPluginInstallBody
import com.m57.hermescontrol.data.model.AnalyticsResponse
import com.m57.hermescontrol.data.model.AuxiliaryModelsResponse
import com.m57.hermescontrol.data.model.BackupTriggerRequest
import com.m57.hermescontrol.data.model.BrainstormSnapshot
import com.m57.hermescontrol.data.model.BrainstormsListResponse
import com.m57.hermescontrol.data.model.BulkDeleteRequest
import com.m57.hermescontrol.data.model.BulkDeleteResponse
import com.m57.hermescontrol.data.model.CheckpointsResponse
import com.m57.hermescontrol.data.model.ConfigSchemaResponse
import com.m57.hermescontrol.data.model.ConfigUpdateRequest
import com.m57.hermescontrol.data.model.CreateCronJobRequest
import com.m57.hermescontrol.data.model.CreateProfileRequest
import com.m57.hermescontrol.data.model.CreateSpecialistRequest
import com.m57.hermescontrol.data.model.CreateSpecialistResponse
import com.m57.hermescontrol.data.model.CreateTaskBody
import com.m57.hermescontrol.data.model.CreateWebhookRequest
import com.m57.hermescontrol.data.model.CredentialPoolResponse
import com.m57.hermescontrol.data.model.CronBlueprintListResponse
import com.m57.hermescontrol.data.model.CronJob
import com.m57.hermescontrol.data.model.CuratorResponse
import com.m57.hermescontrol.data.model.DebugShareResponse
import com.m57.hermescontrol.data.model.DeleteWebhookResponse
import com.m57.hermescontrol.data.model.DeliveryTargetsResponse
import com.m57.hermescontrol.data.model.DoctorResponse
import com.m57.hermescontrol.data.model.EmptySessionsCountResponse
import com.m57.hermescontrol.data.model.EmptySessionsDeleteResponse
import com.m57.hermescontrol.data.model.EnvVarConfig
import com.m57.hermescontrol.data.model.EnvVarDeleteRequest
import com.m57.hermescontrol.data.model.EnvVarRevealRequest
import com.m57.hermescontrol.data.model.EnvVarRevealResponse
import com.m57.hermescontrol.data.model.EnvVarUpdate
import com.m57.hermescontrol.data.model.HealthStatus
import com.m57.hermescontrol.data.model.HookResponse
import com.m57.hermescontrol.data.model.InstantiateBlueprintRequest
import com.m57.hermescontrol.data.model.KanbanBoardResponse
import com.m57.hermescontrol.data.model.KanbanBoardsResponse
import com.m57.hermescontrol.data.model.LatestDescendantResponse
import com.m57.hermescontrol.data.model.LearningGraphResponse
import com.m57.hermescontrol.data.model.LogResponse
import com.m57.hermescontrol.data.model.ManagedDirectoryCreate
import com.m57.hermescontrol.data.model.ManagedFileActionResponse
import com.m57.hermescontrol.data.model.ManagedFileDelete
import com.m57.hermescontrol.data.model.ManagedFileRead
import com.m57.hermescontrol.data.model.ManagedFileUpload
import com.m57.hermescontrol.data.model.ManagedFilesListResponse
import com.m57.hermescontrol.data.model.McpCatalogInstallRequest
import com.m57.hermescontrol.data.model.McpCatalogInstallResponse
import com.m57.hermescontrol.data.model.McpCatalogResponse
import com.m57.hermescontrol.data.model.McpOAuthFlowResponse
import com.m57.hermescontrol.data.model.McpServer
import com.m57.hermescontrol.data.model.McpServerTestResponse
import com.m57.hermescontrol.data.model.McpServerToggleRequest
import com.m57.hermescontrol.data.model.McpServersResponse
import com.m57.hermescontrol.data.model.MemoryProviderConfigResponse
import com.m57.hermescontrol.data.model.MemoryProviderConfigUpdateRequest
import com.m57.hermescontrol.data.model.MemoryProviderConfigUpdateResponse
import com.m57.hermescontrol.data.model.MemoryProviderSetupRequest
import com.m57.hermescontrol.data.model.MemoryProviderSetupResponse
import com.m57.hermescontrol.data.model.MemoryResetRequest
import com.m57.hermescontrol.data.model.MemoryResetResponse
import com.m57.hermescontrol.data.model.MemoryResponse
import com.m57.hermescontrol.data.model.MessagingPlatformResponse
import com.m57.hermescontrol.data.model.MessagingPlatformTestResult
import com.m57.hermescontrol.data.model.MessagingPlatformUpdate
import com.m57.hermescontrol.data.model.MoaConfigResponse
import com.m57.hermescontrol.data.model.ModelAssignmentRequest
import com.m57.hermescontrol.data.model.ModelAssignmentResponse
import com.m57.hermescontrol.data.model.ModelInfoResponse
import com.m57.hermescontrol.data.model.ModelOptionsResponse
import com.m57.hermescontrol.data.model.ModelsAnalyticsResponse
import com.m57.hermescontrol.data.model.OAuthCancelResponse
import com.m57.hermescontrol.data.model.OAuthPollResponse
import com.m57.hermescontrol.data.model.OAuthProvidersResponse
import com.m57.hermescontrol.data.model.OAuthStartResponse
import com.m57.hermescontrol.data.model.OAuthSubmitRequest
import com.m57.hermescontrol.data.model.OAuthSubmitResponse
import com.m57.hermescontrol.data.model.PairingApproveRequest
import com.m57.hermescontrol.data.model.PairingResponse
import com.m57.hermescontrol.data.model.PairingRevokeRequest
import com.m57.hermescontrol.data.model.PluginProvidersPutRequest
import com.m57.hermescontrol.data.model.PluginsHubResponse
import com.m57.hermescontrol.data.model.PortalResponse
import com.m57.hermescontrol.data.model.ProfileDescribeAutoRequest
import com.m57.hermescontrol.data.model.ProfileDescribeAutoResponse
import com.m57.hermescontrol.data.model.ProfileSetupCommandResponse
import com.m57.hermescontrol.data.model.ProfileSoulResponse
import com.m57.hermescontrol.data.model.ProfilesResponse
import com.m57.hermescontrol.data.model.PruneRequest
import com.m57.hermescontrol.data.model.RawConfigResponse
import com.m57.hermescontrol.data.model.RecentUnlock
import com.m57.hermescontrol.data.model.RenameProfileRequest
import com.m57.hermescontrol.data.model.SaveSkillContentRequest
import com.m57.hermescontrol.data.model.ScanStatus
import com.m57.hermescontrol.data.model.SessionDetailResponse
import com.m57.hermescontrol.data.model.SessionListResponse
import com.m57.hermescontrol.data.model.SessionMessagesResponse
import com.m57.hermescontrol.data.model.SessionRenameRequest
import com.m57.hermescontrol.data.model.SessionSearchResponse
import com.m57.hermescontrol.data.model.SessionStatsResponse
import com.m57.hermescontrol.data.model.SetActiveProfileRequest
import com.m57.hermescontrol.data.model.Skill
import com.m57.hermescontrol.data.model.SkillContentResponse
import com.m57.hermescontrol.data.model.SkillHubInstallRequest
import com.m57.hermescontrol.data.model.SkillHubSearchResponse
import com.m57.hermescontrol.data.model.SkillHubSourcesResponse
import com.m57.hermescontrol.data.model.SkillHubUninstallRequest
import com.m57.hermescontrol.data.model.SkillScanResponse
import com.m57.hermescontrol.data.model.SpecialistCapabilitiesResponse
import com.m57.hermescontrol.data.model.SpecialistSetupApplyRequest
import com.m57.hermescontrol.data.model.SpecialistSetupApplyResponse
import com.m57.hermescontrol.data.model.SpecialistSetupConfirmRequest
import com.m57.hermescontrol.data.model.SpecialistSetupDraftRequest
import com.m57.hermescontrol.data.model.SpecialistSetupSnapshot
import com.m57.hermescontrol.data.model.SpecialistSetupTurn
import com.m57.hermescontrol.data.model.SpecialistSetupTurnRequest
import com.m57.hermescontrol.data.model.SpecialistTemplatesResponse
import com.m57.hermescontrol.data.model.StatusResponse
import com.m57.hermescontrol.data.model.SystemStatsResponse
import com.m57.hermescontrol.data.model.TelegramOnboardingApplyRequest
import com.m57.hermescontrol.data.model.TelegramOnboardingApplyResponse
import com.m57.hermescontrol.data.model.TelegramOnboardingStartRequest
import com.m57.hermescontrol.data.model.TelegramOnboardingStartResponse
import com.m57.hermescontrol.data.model.TelegramOnboardingStatusResponse
import com.m57.hermescontrol.data.model.ToggleSkillRequest
import com.m57.hermescontrol.data.model.Toolset
import com.m57.hermescontrol.data.model.ToolsetConfigResponse
import com.m57.hermescontrol.data.model.ToolsetEnvUpdateRequest
import com.m57.hermescontrol.data.model.ToolsetEnvUpdateResponse
import com.m57.hermescontrol.data.model.ToolsetPostSetupRequest
import com.m57.hermescontrol.data.model.ToolsetPostSetupResponse
import com.m57.hermescontrol.data.model.ToolsetProviderSelectRequest
import com.m57.hermescontrol.data.model.ToolsetProviderSelectResponse
import com.m57.hermescontrol.data.model.ToolsetToggleRequest
import com.m57.hermescontrol.data.model.UpdateActiveWorkResponse
import com.m57.hermescontrol.data.model.UpdateCancelRequest
import com.m57.hermescontrol.data.model.UpdateCancelResponse
import com.m57.hermescontrol.data.model.UpdateCheckResponse
import com.m57.hermescontrol.data.model.UpdateCronJobRequest
import com.m57.hermescontrol.data.model.UpdateProfileDescriptionRequest
import com.m57.hermescontrol.data.model.UpdateProfileModelRequest
import com.m57.hermescontrol.data.model.UpdateProfileSoulRequest
import com.m57.hermescontrol.data.model.UpdateRawConfigRequest
import com.m57.hermescontrol.data.model.UpdateReceiptResponse
import com.m57.hermescontrol.data.model.WebhookSubscription
import com.m57.hermescontrol.data.model.WebhookToggleSubscriptionRequest
import com.m57.hermescontrol.data.model.WebhooksResponse
import com.m57.hermescontrol.data.model.WebhooksToggleRequest
import kotlinx.serialization.json.JsonElement
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Tag

interface HermesApiService {
    @GET("api/connections/slack/status")
    suspend fun slackConnectionStatus(): Response<com.m57.hermescontrol.ui.connections.SlackConnectionStatus>

    @POST("api/connections/slack/connect")
    suspend fun connectSlack(
        @Body body: com.m57.hermescontrol.ui.connections.SlackConnectRequest,
    ): Response<McpOAuthFlowResponse>

    @GET("api/connections/slack/flows/{id}")
    suspend fun slackConnectionFlow(
        @Path("id") id: String,
    ): Response<McpOAuthFlowResponse>

    @DELETE("api/connections/slack/flows/{id}")
    suspend fun cancelSlackConnectionFlow(
        @Path("id") id: String,
    ): Response<Unit>

    @GET("api/plugins/today_home/plan")
    suspend fun todayPlan(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.TodayPlan

    // Retrofit requires @Path before @Query; the public calls keep the profile-first convention.
    suspend fun todayTaskSource(
        profile: String,
        id: String,
    ): com.m57.hermescontrol.home.TodayTaskSourceResponse = todayTaskSourceById(id, profile)

    @GET("api/plugins/today_home/tasks/{id}/source")
    suspend fun todayTaskSourceById(
        @Path("id") id: String,
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.TodayTaskSourceResponse

    @GET("api/plugins/today_home/manaba/status")
    suspend fun manabaStatus(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.ManabaStatusResponse

    @POST("api/plugins/today_home/manaba/session")
    suspend fun saveManabaSession(
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.home.ManabaSessionRequest,
    ): com.m57.hermescontrol.home.ManabaSessionResponse

    @DELETE("api/plugins/today_home/manaba/session")
    suspend fun deleteManabaSession(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.ManabaSessionResponse

    @POST("api/plugins/today_home/manaba/credentials")
    suspend fun saveManabaCredentials(
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.home.ManabaCredentialsRequest,
    ): com.m57.hermescontrol.home.ManabaSessionResponse

    @POST("api/plugins/today_home/manaba/login")
    suspend fun loginManaba(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.ManabaSessionResponse

    @DELETE("api/plugins/today_home/manaba/credentials")
    suspend fun deleteManabaCredentials(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.ManabaSessionResponse

    @GET("api/plugins/today_home/settings")
    suspend fun todaySettings(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.home.TodaySettings

    @PUT("api/plugins/today_home/settings")
    suspend fun saveTodaySettings(
        @Query("profile") profile: String,
        @Body settings: com.m57.hermescontrol.home.TodaySettings,
    ): com.m57.hermescontrol.home.TodaySettings

    @POST("api/plugins/today_home/refresh")
    suspend fun refreshToday(
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.home.TodayRefresh,
    ): com.m57.hermescontrol.home.TodayPlan

    suspend fun completeTodayTask(
        profile: String,
        id: String,
        request: com.m57.hermescontrol.home.TodayCompletion,
    ): com.m57.hermescontrol.home.TodayPlan = completeTodayTaskById(id, profile, request)

    @PATCH("api/plugins/today_home/tasks/{id}")
    suspend fun completeTodayTaskById(
        @Path("id") id: String,
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.home.TodayCompletion,
    ): com.m57.hermescontrol.home.TodayPlan

    /** Persists 対象外 (false) / やることに追加 (true) by task ID; returns the whole plan. */
    suspend fun setTodayInterest(
        profile: String,
        id: String,
        request: com.m57.hermescontrol.home.TodayInterest,
    ): com.m57.hermescontrol.home.TodayPlan = setTodayInterestById(id, profile, request)

    @PUT("api/plugins/today_home/tasks/{id}/interest")
    suspend fun setTodayInterestById(
        @Path("id") id: String,
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.home.TodayInterest,
    ): com.m57.hermescontrol.home.TodayPlan

    @GET("api/plugins/hermes_calendar/month")
    suspend fun calendarMonth(
        @Query("profile") profile: String,
        @Query("month") month: String,
        @Query("include_google") includeGoogle: Boolean = true,
        @Query("sync_deadlines") syncDeadlines: Boolean = true,
    ): com.m57.hermescontrol.calendar.CalendarMonthResponse

    @POST("api/plugins/hermes_calendar/entries")
    suspend fun addCalendarEntry(
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.calendar.CalendarEntryRequest,
    ): com.m57.hermescontrol.calendar.CalendarEntryResponse

    suspend fun editCalendarEntry(
        profile: String,
        id: String,
        request: com.m57.hermescontrol.calendar.CalendarEntryRequest,
    ): com.m57.hermescontrol.calendar.CalendarEntryResponse = editCalendarEntryById(id, profile, request)

    @PUT("api/plugins/hermes_calendar/entries/{id}")
    suspend fun editCalendarEntryById(
        @Path("id") id: String,
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.calendar.CalendarEntryRequest,
    ): com.m57.hermescontrol.calendar.CalendarEntryResponse

    @DELETE("api/plugins/hermes_calendar/entries/{id}")
    suspend fun deleteCalendarEntry(
        @Query("profile") profile: String,
        @Path("id") id: String,
    ): com.m57.hermescontrol.calendar.CalendarDeleteResponse

    @POST("api/plugins/hermes_calendar/entries/{id}/push-google")
    suspend fun pushCalendarEntryToGoogle(
        @Query("profile") profile: String,
        @Path("id") id: String,
        @Body request: com.m57.hermescontrol.calendar.CalendarPushGoogleRequest =
            com.m57.hermescontrol.calendar
                .CalendarPushGoogleRequest(),
    ): com.m57.hermescontrol.calendar.CalendarPushGoogleResponse

    @GET("api/plugins/hermes_calendar/workplaces")
    suspend fun calendarWorkplaces(
        @Query("profile") profile: String,
        @Query("include_archived") includeArchived: Boolean = false,
    ): com.m57.hermescontrol.calendar.WorkplacesResponse

    suspend fun createCalendarWorkplace(
        profile: String,
        request: com.m57.hermescontrol.calendar.WorkplaceRequest,
    ): com.m57.hermescontrol.calendar.WorkplaceResponse =
        createCalendarWorkplacePayload(profile, request.wirePayload(OkHttpProvider.json))

    @POST("api/plugins/hermes_calendar/workplaces")
    suspend fun createCalendarWorkplacePayload(
        @Query("profile") profile: String,
        @Body request: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.calendar.WorkplaceResponse

    suspend fun updateCalendarWorkplace(
        profile: String,
        id: String,
        request: com.m57.hermescontrol.calendar.WorkplaceRequest,
    ): com.m57.hermescontrol.calendar.WorkplaceResponse =
        updateCalendarWorkplaceById(id, profile, request.wirePayload(OkHttpProvider.json))

    @PUT("api/plugins/hermes_calendar/workplaces/{id}")
    suspend fun updateCalendarWorkplaceById(
        @Path("id") id: String,
        @Query("profile") profile: String,
        @Body request: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.calendar.WorkplaceResponse

    @DELETE("api/plugins/hermes_calendar/workplaces/{id}")
    suspend fun deleteCalendarWorkplace(
        @Query("profile") profile: String,
        @Path("id") id: String,
    ): com.m57.hermescontrol.calendar.WorkplaceDeleteResponse

    @GET("api/plugins/hermes_calendar/payroll")
    suspend fun calendarPayroll(
        @Query("profile") profile: String,
        @Query("month") month: String,
        @Query("year") year: String? = null,
        @Query("mode") mode: String = "calendar",
    ): com.m57.hermescontrol.calendar.PayrollResponse

    @GET("api/plugins/hermes_calendar/settings")
    suspend fun calendarSettings(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.calendar.CalendarSettingsResponse

    @PUT("api/plugins/hermes_calendar/settings")
    suspend fun updateCalendarSettings(
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.calendar.CalendarSettingsPatch,
    ): com.m57.hermescontrol.calendar.CalendarSettingsResponse

    @GET("api/plugins/hermes_calendar/google/calendars")
    suspend fun calendarGoogleCalendars(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.calendar.GoogleCalendarsResponse

    @POST("api/plugins/hermes_calendar/sync")
    suspend fun syncCalendar(
        @Query("profile") profile: String,
        @Query("month") month: String? = null,
        @Query("push_deadlines") pushDeadlines: Boolean = false,
    ): com.m57.hermescontrol.calendar.CalendarSyncResponse

    @GET("api/plugins/hermes_calendar/today-hub")
    suspend fun calendarTodayHub(
        @Query("profile") profile: String,
        @Query("include_google") includeGoogle: Boolean = true,
    ): com.m57.hermescontrol.calendar.TodayHubResponse

    @POST("api/plugins/hermes_calendar/todos")
    suspend fun addCalendarTodo(
        @Query("profile") profile: String,
        @Body request: com.m57.hermescontrol.calendar.TodoCreateRequest,
    ): com.m57.hermescontrol.calendar.TodoResponse

    @PATCH("api/plugins/hermes_calendar/todos/{id}")
    suspend fun updateCalendarTodo(
        @Query("profile") profile: String,
        @Path("id") id: String,
        @Body request: com.m57.hermescontrol.calendar.TodoPatchRequest,
    ): com.m57.hermescontrol.calendar.TodoResponse

    @DELETE("api/plugins/hermes_calendar/todos/{id}")
    suspend fun deleteCalendarTodo(
        @Query("profile") profile: String,
        @Path("id") id: String,
    ): com.m57.hermescontrol.calendar.CalendarDeleteResponse

    @GET("api/plugins/career/home")
    suspend fun careerHome(
        @Query("profile") profile: String,
        @Query("cursor") cursor: String? = null,
    ): com.m57.hermescontrol.home.HomePage

    @GET("api/plugins/career/home/content")
    suspend fun careerHomeContent(
        @Query("profile") profile: String,
        @Query("id") id: String,
        @Query("version") version: String,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/pc-power/status")
    suspend fun pcPowerStatus(): com.m57.hermescontrol.pcpower.PcPowerStatus

    @POST("api/plugins/pc-power/wake")
    suspend fun pcPowerWake(): com.m57.hermescontrol.pcpower.PcPowerActionResponse

    @POST("api/plugins/pc-power/sleep")
    suspend fun pcPowerSleep(
        @Body request: com.m57.hermescontrol.pcpower.PcPowerSleepRequest,
    ): com.m57.hermescontrol.pcpower.PcPowerActionResponse

    @POST("api/plugins/pc-power/display-off")
    suspend fun pcPowerDisplayOff(
        @Body request: com.m57.hermescontrol.pcpower.PcPowerDisplayOffRequest,
    ): com.m57.hermescontrol.pcpower.PcPowerActionResponse

    @GET("api/plugins/career/coach/threads")
    suspend fun careerThreads(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.career.CareerThreads

    @POST("api/plugins/career/coach/threads")
    suspend fun careerCreateThread(
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.career.CareerThread

    @PATCH("api/plugins/career/coach/threads/{id}")
    suspend fun careerUpdateThread(
        @Path("id") id: String,
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.career.CareerThread

    @GET("api/plugins/career/coach/conversation")
    suspend fun careerCoachConversation(
        @Query("profile") profile: String,
        @Query("before") before: Long? = null,
        @Query("thread_id") threadId: String = "global",
    ): com.m57.hermescontrol.career.CareerCoachSnapshot

    @GET("api/plugins/career/coach/capabilities")
    suspend fun careerCoachCapabilities(
        @Query("profile") profile: String,
        @Query("refresh") refresh: Boolean = false,
    ): com.m57.hermescontrol.career.CareerCapabilities

    @GET("api/plugins/career/coach/daily-settings")
    suspend fun careerCoachDailySettings(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.career.CareerDailySettings

    @GET("api/plugins/career/coach/events")
    suspend fun careerCoachEvents(
        @Query("profile") profile: String,
        @Query("after") after: Long,
        @Query("thread_id") threadId: String = "global",
    ): com.m57.hermescontrol.career.CareerCoachEvents

    @POST("api/plugins/career/coach/{action}")
    suspend fun careerCoachMutation(
        @Path("action") action: String,
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/career/snapshot")
    suspend fun careerSnapshot(): com.m57.hermescontrol.career.CareerSnapshot

    @POST("api/plugins/career/coach/thread/{action}")
    suspend fun careerThreadMutation(
        @Path("action") action: String,
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/career/mypage/capabilities")
    suspend fun careerMyPageCapabilities(
        @Query("profile") profile: String,
        @Query("refresh") refresh: Boolean = false,
    ): com.m57.hermescontrol.career.CareerMyPageCapabilities

    @GET("api/plugins/career/mypage/execution-settings")
    suspend fun careerMyPageExecutionSettings(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.career.CareerMyPageExecutionSettings

    @PUT("api/plugins/career/mypage/execution-settings")
    suspend fun careerMyPageSaveExecutionSettings(
        @Query("profile") profile: String,
        @Body payload: com.m57.hermescontrol.career.CareerMyPageExecutionUpdate,
    ): com.m57.hermescontrol.career.CareerMyPageExecutionSettings

    @POST("api/plugins/career/mypage/runs/{id}/resume-analysis")
    suspend fun careerMyPageResumeAnalysis(
        @Path("id") id: String,
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/career/companies")
    suspend fun careerCompanies(
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.career.CareerCompanies

    @GET("api/plugins/career/companies/{companyId}")
    suspend fun careerCompany(
        @Path("companyId") companyId: String,
        @Query("profile") profile: String,
    ): com.m57.hermescontrol.career.CareerCompanyDetail

    @GET("api/plugins/career/companies/{companyId}/data")
    suspend fun careerCompanyData(
        @Path("companyId") companyId: String,
        @Query("query") query: String,
        @Query("offset") offset: Int,
    ): com.m57.hermescontrol.career.CareerCompanyDataPage

    @GET("api/plugins/career/companies/{companyId}/data/{id}")
    suspend fun careerCompanyDataItem(
        @Path("companyId") companyId: String,
        @Path("id") id: String,
    ): com.m57.hermescontrol.career.CareerCompanyDataItem

    @POST("api/plugins/career/companies/{companyId}/data")
    suspend fun careerCreateCompanyData(
        @Path("companyId") companyId: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.career.CareerCompanyDataItem

    @POST("api/plugins/career/companies/{companyId}/data/page-excerpts")
    suspend fun careerSaveCompanyPage(
        @Path("companyId") companyId: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.career.CareerCompanyDataItem

    @PUT("api/plugins/career/companies/{companyId}/data/{id}")
    suspend fun careerUpdateCompanyData(
        @Path("companyId") companyId: String,
        @Path("id") id: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.career.CareerCompanyDataItem

    @DELETE("api/plugins/career/companies/{companyId}/data/{id}")
    suspend fun careerDeleteCompanyData(
        @Path("companyId") companyId: String,
        @Path("id") id: String,
        @Query("expected_version") version: Int,
    ): kotlinx.serialization.json.JsonObject

    // Server-described MyPage status. Raw bodies on purpose: the host parses them strictly and bounded.
    @Streaming
    @GET("api/plugins/career/mobile/manifest")
    suspend fun careerMobileManifest(
        @Query("profile") profile: String,
        @Query("company_id") companyId: String? = null,
    ): Response<okhttp3.ResponseBody>

    @Streaming
    @GET("api/plugins/career/mobile/sdui/company/{companyId}")
    suspend fun careerMobileSduiCompany(
        @Path("companyId") companyId: String,
        @Query("profile") profile: String,
    ): Response<okhttp3.ResponseBody>

    @Streaming
    @POST("api/plugins/career/mobile/actions/mypage.check")
    suspend fun careerMobileMyPageCheck(
        @Query("profile") profile: String,
        @Body payload: com.m57.hermescontrol.miniapp.sdui.SduiMyPageCheckRequest,
    ): Response<okhttp3.ResponseBody>

    @Streaming
    @GET("api/plugins/career/mobile/workbench/{companyId}")
    suspend fun careerWorkbench(
        @Path("companyId") companyId: String,
        @Query("profile") profile: String,
    ): Response<okhttp3.ResponseBody>

    @Streaming
    @GET("api/plugins/career/mobile/workbench/{companyId}/operations/{operationId}")
    suspend fun careerWorkbenchReceipt(
        @Path("companyId") companyId: String,
        @Path("operationId") operationId: String,
        @Query("profile") profile: String,
    ): Response<okhttp3.ResponseBody>

    @Streaming
    @retrofit2.http.Headers("X-Hermes-App-Workbench: once")
    @POST("api/plugins/career/mobile/workbench/{companyId}")
    suspend fun careerWorkbenchWrite(
        @Path("companyId") companyId: String,
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): Response<okhttp3.ResponseBody>

    @Streaming
    @GET("api/plugins/career/mobile/workbench/{companyId}/editor-job")
    suspend fun careerWorkbenchEditor(
        @Path("companyId") companyId: String,
        @Query("profile") profile: String,
    ): Response<okhttp3.ResponseBody>

    @retrofit2.http.Headers("X-Hermes-Google-Consent: once")
    @POST("api/plugins/career/connections/google/{action}")
    suspend fun googleConnectionManage(
        @Path("action") action: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.ui.connections.GoogleConnectionStatus

    @GET("api/plugins/career/collection/connections")
    suspend fun careerConnections(): com.m57.hermescontrol.career.CareerConnections

    @GET("api/plugins/career/connections/google")
    suspend fun googleConnectionStatus(): com.m57.hermescontrol.ui.connections.GoogleConnectionStatus

    @GET("api/connections/google-workspace")
    suspend fun googleWorkspaceStatus(): com.m57.hermescontrol.ui.connections.GoogleConnectionStatus

    @retrofit2.http.Headers("X-Hermes-Google-Consent: once")
    @POST("api/connections/google-workspace/begin")
    suspend fun googleWorkspaceBegin(
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.ui.connections.GoogleWorkspaceFlow

    @retrofit2.http.Headers("X-Hermes-Google-Consent: once")
    @POST("api/connections/google-workspace/complete")
    suspend fun googleWorkspaceComplete(
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.ui.connections.GoogleConnectionStatus

    @retrofit2.http.Headers("X-Hermes-Google-Consent: once")
    @POST("api/connections/google-workspace/disconnect")
    suspend fun googleWorkspaceDisconnect(
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.ui.connections.GoogleConnectionStatus

    @retrofit2.http.Headers("X-Hermes-Google-Consent: once")
    @POST("api/plugins/career/connections/google/begin")
    suspend fun googleConnectionBegin(
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.ui.connections.GoogleConnectionFlow

    @retrofit2.http.Headers("X-Hermes-Google-Consent: once")
    @POST("api/plugins/career/connections/google/complete")
    suspend fun googleConnectionComplete(
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): com.m57.hermescontrol.ui.connections.GoogleConnectionStatus

    @GET("api/plugins/career/collection/mail-status")
    suspend fun careerMailStatus(): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/career/collection/notices")
    suspend fun careerNotices(
        @Query("after") after: Long,
        @Query("profile") profile: String = "default",
        @Query("baseline") baseline: Boolean = false,
    ): com.m57.hermescontrol.career.CareerNoticeFeed

    @GET("api/plugins/career/collection/notices/{id}")
    suspend fun careerNoticeContent(
        @Path("id") id: String,
        @Query("profile") profile: String = "default",
    ): kotlinx.serialization.json.JsonObject

    @POST("api/plugins/career/collection/client-mail")
    suspend fun careerClientMail(
        @Query("profile") profile: String,
        @Body payload: com.m57.hermescontrol.career.CareerClientMailImport,
    ): kotlinx.serialization.json.JsonObject

    @POST("api/plugins/career/collection/client-mail-cache")
    suspend fun careerMailCache(
        @Body payload: com.m57.hermescontrol.career.CareerMailCacheRequest,
    ): com.m57.hermescontrol.career.CareerMailCacheResult

    @GET("api/plugins/career/companies/{companyId}/mail")
    suspend fun careerMailPage(
        @Path("companyId") companyId: String,
        @Query("cursor") cursor: String,
    ): com.m57.hermescontrol.career.CareerMailPage

    @POST("api/plugins/career/collection/{action}")
    suspend fun careerCollection(
        @Path("action") action: String,
        @Query("profile") profile: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/career/document/{documentId}/{version}")
    suspend fun careerDocument(
        @Path("documentId") documentId: String,
        @Path("version") version: Int,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/plugins/career/migration-preview")
    suspend fun careerMigrationPreview(): kotlinx.serialization.json.JsonObject

    @POST("api/plugins/career/{action}")
    suspend fun careerMutation(
        @Path("action") action: String,
        @Body payload: kotlinx.serialization.json.JsonObject,
    ): kotlinx.serialization.json.JsonObject

    @GET("api/skills/content")
    suspend fun getSkillContent(
        @Query("name") name: String,
    ): Response<SkillContentResponse>

    @PUT("api/skills/content")
    suspend fun saveSkillContent(
        @Body body: SaveSkillContentRequest,
    ): Response<Unit>

    @GET("api/mobile-settings/account-limits")
    suspend fun getAccountLimits(
        @Query("profile") profile: String? = null,
    ): Response<com.m57.hermescontrol.data.model.AccountLimitsResponse>

    @GET("api/status")
    suspend fun getStatus(): Response<StatusResponse>

    @GET("api/health")
    suspend fun getHealth(): Response<HealthStatus>

    @GET("api/sessions")
    suspend fun getSessions(
        @Query("limit") limit: Int = 20,
        @Query("offset") offset: Int = 0,
        @Query("order") order: String = "recent",
    ): Response<SessionListResponse>

    @GET("api/sessions/search")
    suspend fun searchSessions(
        @Query("q") q: String,
        @Query("profile") profile: String? = null,
    ): Response<SessionSearchResponse>

    @GET("api/sessions/{id}/messages")
    suspend fun getSessionMessages(
        // Preserve slashes in session IDs — backend generates IDs containing '/' characters (issue #468).
        // Contract: The server-generated sessionId must only contain URL-safe characters (no ?, #, or spaces).
        @Path("id", encoded = true) sessionId: String,
        @Query("limit") limit: Int? = null,
        @Query("offset") offset: Int = 0,
        // Issue #859: order=latest pages back from the newest message (offset
        // measured from the end, page returned chronologically). Omitted on
        // legacy backends that don't know the param — they ignore it.
        @Query("order") order: String? = null,
        @Query("include_compacted") includeCompacted: Boolean? = true,
        @Query("profile") profile: String? = null,
    ): Response<SessionMessagesResponse>

    @GET("api/sessions/stats")
    suspend fun getSessionStats(): Response<SessionStatsResponse>

    // Rename is PATCH /api/sessions/{id} with {title} — the backend never
    // registered PUT .../rename (404; issue #785). Desktop uses the same PATCH.
    @PATCH("api/sessions/{id}")
    suspend fun renameSession(
        // Preserve slashes in session IDs — backend generates IDs containing '/' characters (issue #468).
        // Contract: The server-generated sessionId must only contain URL-safe characters (no ?, #, or spaces).
        @Path("id", encoded = true) sessionId: String,
        @Body body: SessionRenameRequest,
    ): Response<Unit>

    // Pin/unpin rides the same PATCH /api/sessions/{id} — body carries only
    // {pinned} (backend SessionRename model, any subset accepted).
    @PATCH("api/sessions/{id}")
    suspend fun setSessionPinned(
        @Path("id", encoded = true) sessionId: String,
        @Body body: SessionRenameRequest,
    ): Response<Unit>

    // Hide/unhide rides the same PATCH /api/sessions/{id} — body carries only
    // {hidden} (backend SessionRename model, any subset accepted; issue #1019).
    @PATCH("api/sessions/{id}")
    suspend fun setSessionHidden(
        @Path("id", encoded = true) sessionId: String,
        @Body body: SessionRenameRequest,
    ): Response<Unit>

    @POST("api/sessions/bulk-delete")
    suspend fun bulkDeleteSessions(
        @Body body: BulkDeleteRequest,
    ): Response<BulkDeleteResponse>

    @DELETE("api/sessions/{id}")
    suspend fun deleteSession(
        // Preserve slashes in session IDs — backend generates IDs containing '/' characters (issue #468).
        // Contract: The server-generated sessionId must only contain URL-safe characters (no ?, #, or spaces).
        @Path("id", encoded = true) sessionId: String,
    ): Response<Unit>

    @POST("api/sessions/prune")
    suspend fun pruneSessions(
        @Body body: PruneRequest,
    ): Response<Unit>

    // ── Admin: Empty-session cleanup + branch resolution (issue #787) ──
    @GET("api/sessions/empty/count")
    suspend fun getEmptySessionCount(): Response<EmptySessionsCountResponse>

    @DELETE("api/sessions/empty")
    suspend fun deleteEmptySessions(): Response<EmptySessionsDeleteResponse>

    @GET("api/sessions/{id}/latest-descendant")
    suspend fun getLatestDescendant(
        @Path("id", encoded = true) sessionId: String,
    ): Response<LatestDescendantResponse>

    @GET("api/sessions/{id}")
    suspend fun getSessionDetail(
        // Preserve slashes in session IDs — backend generates IDs containing '/' characters (issue #468).
        // Contract: The server-generated sessionId must only contain URL-safe characters (no ?, #, or spaces).
        @Path("id", encoded = true) sessionId: String,
        @Query("profile") profile: String? = null,
    ): Response<SessionDetailResponse>

    @GET("api/model/info")
    suspend fun getModelInfo(): Response<ModelInfoResponse>

    @GET("api/system/stats")
    suspend fun getSystemStats(): Response<SystemStatsResponse>

    @GET("api/analytics/usage")
    suspend fun getAnalytics(
        @Query("days") days: Int,
        @Query("profile") profile: String? = null,
    ): Response<AnalyticsResponse>

    @GET("api/analytics/models")
    suspend fun getModelsAnalytics(
        @Query("days") days: Int,
        @Query("profile") profile: String? = null,
    ): Response<ModelsAnalyticsResponse>

    @GET("api/skills")
    suspend fun getSkills(): Response<List<Skill>>

    @GET("api/skills")
    suspend fun getSkillsForProfile(
        @Query("profile") profile: String,
    ): Response<List<Skill>>

    @GET("api/skills/hub/search")
    suspend fun searchSkillsHub(
        @Query("q") q: String,
        @Query("source") source: String? = null,
        @Query("limit") limit: Int? = null,
    ): Response<SkillHubSearchResponse>

    @GET("api/skills/hub/preview")
    suspend fun previewHubSkill(
        @Query("identifier") identifier: String,
    ): Response<SkillContentResponse>

    @GET("api/skills/hub/scan")
    suspend fun scanHubSkill(
        @Query("identifier") identifier: String,
    ): Response<SkillScanResponse>

    @POST("api/skills/hub/install")
    suspend fun installHubSkill(
        @Body body: SkillHubInstallRequest,
    ): Response<ActionResponse>

    @POST("api/skills/hub/uninstall")
    suspend fun uninstallHubSkill(
        @Body body: SkillHubUninstallRequest,
    ): Response<ActionResponse>

    @GET("api/skills/hub/sources")
    suspend fun getSkillHubSources(): Response<SkillHubSourcesResponse>

    @PUT("api/skills/toggle")
    suspend fun toggleSkill(
        @Body body: ToggleSkillRequest,
    ): Response<Unit>

    @PUT("api/skills/toggle")
    suspend fun toggleSkillForProfile(
        @Body body: ToggleSkillRequest,
        @Query("profile") profile: String,
    ): Response<Unit>

    @GET("api/cron/jobs")
    suspend fun getCronJobs(): Response<List<CronJob>>

    @GET("api/cron/jobs")
    suspend fun getCronJobsForProfile(
        @Query("profile") profile: String,
    ): Response<List<CronJob>>

    @POST("api/cron/jobs/{id}/pause")
    suspend fun pauseCronJob(
        @Path("id") id: String,
    ): Response<Unit>

    @POST("api/cron/jobs/{id}/pause")
    suspend fun pauseCronJobForProfile(
        @Path("id") id: String,
        @Query("profile") profile: String,
    ): Response<Unit>

    @POST("api/cron/jobs/{id}/resume")
    suspend fun resumeCronJob(
        @Path("id") id: String,
    ): Response<Unit>

    @POST("api/cron/jobs/{id}/resume")
    suspend fun resumeCronJobForProfile(
        @Path("id") id: String,
        @Query("profile") profile: String,
    ): Response<Unit>

    @GET("api/cron/jobs/{id}")
    suspend fun getCronJob(
        @Path("id") id: String,
    ): Response<CronJob>

    @POST("api/cron/jobs")
    suspend fun createCronJob(
        @Body body: CreateCronJobRequest,
    ): Response<CronJob>

    @PUT("api/cron/jobs/{id}")
    suspend fun updateCronJob(
        @Path("id") id: String,
        @Body body: UpdateCronJobRequest,
    ): Response<CronJob>

    @POST("api/cron/jobs/{id}/trigger")
    suspend fun triggerCronJob(
        @Path("id") id: String,
    ): Response<Unit>

    @DELETE("api/cron/jobs/{id}")
    suspend fun deleteCronJob(
        @Path("id") id: String,
    ): Response<Unit>

    @GET("api/cron/blueprints")
    suspend fun getCronBlueprints(): Response<CronBlueprintListResponse>

    @POST("api/cron/blueprints/instantiate")
    suspend fun instantiateBlueprint(
        @Body body: InstantiateBlueprintRequest,
    ): Response<CronJob>

    @GET("api/cron/delivery-targets")
    suspend fun getCronDeliveryTargets(): Response<DeliveryTargetsResponse>

    @POST("api/gateway/start")
    suspend fun startGateway(): Response<Unit>

    @POST("api/gateway/stop")
    suspend fun stopGateway(): Response<Unit>

    @POST("api/gateway/restart")
    suspend fun restartGateway(): Response<Unit>

    @GET("api/profiles")
    suspend fun getProfiles(): Response<ProfilesResponse>

    @POST("api/profiles")
    suspend fun createProfile(
        @Body body: CreateProfileRequest,
    ): Response<Unit>

    @GET("api/profiles/active")
    suspend fun getActiveProfile(): Response<ActiveProfileResponse>

    @POST("api/profiles/active")
    suspend fun setActiveProfile(
        @Body body: SetActiveProfileRequest,
    ): Response<Unit>

    @GET("api/profiles/{name}/soul")
    suspend fun getProfileSoul(
        @Path("name") name: String,
    ): Response<ProfileSoulResponse>

    @PUT("api/profiles/{name}/soul")
    suspend fun updateProfileSoul(
        @Path("name") name: String,
        @Body body: UpdateProfileSoulRequest,
    ): Response<Unit>

    @PUT("api/profiles/{name}/model")
    suspend fun updateProfileModel(
        @Path("name") name: String,
        @Body body: UpdateProfileModelRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<Unit>

    @PUT("api/profiles/{name}/description")
    suspend fun updateProfileDescription(
        @Path("name") name: String,
        @Body body: UpdateProfileDescriptionRequest,
    ): Response<Unit>

    @PATCH("api/profiles/{name}")
    suspend fun renameProfile(
        @Path("name") name: String,
        @Body body: RenameProfileRequest,
    ): Response<Unit>

    @DELETE("api/profiles/{name}")
    suspend fun deleteProfile(
        @Path("name") name: String,
    ): Response<Unit>

    @POST("api/profiles/{name}/describe-auto")
    suspend fun describeProfileAuto(
        @Path("name") name: String,
        @Body body: ProfileDescribeAutoRequest,
    ): Response<ProfileDescribeAutoResponse>

    @GET("api/profiles/{name}/setup-command")
    suspend fun getProfileSetupCommand(
        @Path("name") name: String,
    ): Response<ProfileSetupCommandResponse>

    // ── Specialists Setup & Parallel Brainstorms (M5 Step 3–4) ────────
    @GET("api/specialists/capabilities")
    suspend fun getSpecialistCapabilities(
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<SpecialistCapabilitiesResponse>

    @GET("api/specialists/templates")
    suspend fun getSpecialistTemplates(): Response<SpecialistTemplatesResponse>

    @POST("api/specialists")
    suspend fun createSpecialist(
        @Body body: CreateSpecialistRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<CreateSpecialistResponse>

    @GET("api/specialists/{name}/setup")
    suspend fun getSpecialistSetup(
        @Path("name") name: String,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<SpecialistSetupSnapshot>

    @POST("api/specialists/{name}/setup/draft")
    suspend fun generateSpecialistSetupDraft(
        @Path("name") name: String,
        @Body body: SpecialistSetupDraftRequest,
    ): Response<SpecialistSetupSnapshot>

    @POST("api/specialists/{name}/setup/turns")
    suspend fun sendSpecialistSetupTurn(
        @Path("name") name: String,
        @Body body: SpecialistSetupTurnRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<SpecialistSetupTurn>

    @POST("api/specialists/{name}/setup/edit-confirm")
    suspend fun confirmSpecialistEdit(
        @Path("name") name: String,
        @Body body: SpecialistSetupConfirmRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<SpecialistSetupSnapshot>

    @POST("api/specialists/{name}/setup/apply")
    suspend fun applySpecialistSetup(
        @Path("name") name: String,
        @Body body: SpecialistSetupApplyRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<SpecialistSetupApplyResponse>

    @POST("api/specialists/{name}/setup/confirm")
    suspend fun confirmSpecialistSetup(
        @Path("name") name: String,
        @Body body: SpecialistSetupConfirmRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<SpecialistSetupSnapshot>

    @GET("api/specialists/brainstorms")
    suspend fun getBrainstorms(
        @Query("profile") profile: String = "default",
        @Query("session_id") sessionId: String,
    ): Response<BrainstormsListResponse>

    @GET("api/specialists/brainstorms/{id}")
    suspend fun getBrainstorm(
        @Path("id") id: String,
        @Query("profile") profile: String = "default",
        @Query("session_id") sessionId: String,
    ): Response<BrainstormSnapshot>

    @GET("api/tools/toolsets")
    suspend fun getToolsets(): Response<List<Toolset>>

    @PUT("api/tools/toolsets/{name}")
    suspend fun toggleToolset(
        @Path("name") name: String,
        @Body body: ToolsetToggleRequest,
    ): Response<Unit>

    // ── Per-toolset management (issue #782) ────────────────────────────
    @GET("api/tools/toolsets/{name}/config")
    suspend fun getToolsetConfig(
        @Path("name") name: String,
    ): Response<ToolsetConfigResponse>

    @PUT("api/tools/toolsets/{name}/provider")
    suspend fun selectToolsetProvider(
        @Path("name") name: String,
        @Body body: ToolsetProviderSelectRequest,
    ): Response<ToolsetProviderSelectResponse>

    @PUT("api/tools/toolsets/{name}/env")
    suspend fun saveToolsetEnv(
        @Path("name") name: String,
        @Body body: ToolsetEnvUpdateRequest,
    ): Response<ToolsetEnvUpdateResponse>

    @POST("api/tools/toolsets/{name}/post-setup")
    suspend fun runToolsetPostSetup(
        @Path("name") name: String,
        @Body body: ToolsetPostSetupRequest,
    ): Response<ToolsetPostSetupResponse>

    @GET("api/plugins/hermes-achievements/achievements")
    suspend fun getAchievements(): Response<AchievementsResponse>

    @GET("api/plugins/hermes-achievements/scan-status")
    suspend fun getAchievementScanStatus(): Response<ScanStatus>

    @POST("api/plugins/hermes-achievements/rescan")
    suspend fun rescanAchievements(): Response<AchievementsResponse>

    @POST("api/plugins/hermes-achievements/reset-state")
    suspend fun resetAchievementState(): Response<Unit>

    @GET("api/plugins/hermes-achievements/recent-unlocks")
    suspend fun getRecentUnlocks(): Response<List<RecentUnlock>>

    @GET("api/config/raw")
    suspend fun getRawConfig(): Response<RawConfigResponse>

    @PUT("api/config/raw")
    suspend fun updateRawConfig(
        @Body body: UpdateRawConfigRequest,
    ): Response<Unit>

    @GET("api/config")
    suspend fun getConfig(
        @Query("profile") profile: String? = null,
    ): Response<Map<String, JsonElement>>

    @GET("api/config/schema")
    suspend fun getConfigSchema(
        @Query("profile") profile: String? = null,
    ): Response<ConfigSchemaResponse>

    @GET("api/config/defaults")
    suspend fun getConfigDefaults(): Response<Map<String, JsonElement>>

    @PUT("api/config")
    suspend fun updateConfig(
        @Body body: ConfigUpdateRequest,
        @Tag scope: SpecialistRequestScope? = null,
    ): Response<Unit>

    @GET("api/mcp/servers")
    suspend fun getMcpServers(
        @Query("profile") profile: String? = null,
    ): Response<McpServersResponse>

    @PUT("api/mcp/servers/{name}/enabled")
    suspend fun toggleMcpServer(
        @Path("name") name: String,
        @Body body: McpServerToggleRequest,
        @Query("profile") profile: String? = null,
    ): Response<Unit>

    @POST("api/mcp/servers/{name}/test")
    suspend fun testMcpServer(
        @Path("name") name: String,
        @Query("profile") profile: String? = null,
    ): Response<McpServerTestResponse>

    @DELETE("api/mcp/servers/{name}")
    suspend fun deleteMcpServer(
        @Path("name") name: String,
        @Query("profile") profile: String? = null,
    ): Response<Unit>

    @POST("api/mcp/servers")
    suspend fun addMcpServer(
        @Body body: AddMcpServerRequest,
        @Query("profile") profile: String? = null,
    ): Response<McpServer>

    @PUT("api/mcp/servers/{name}")
    suspend fun updateMcpServer(
        @Path("name") name: String,
        @Body body: Map<String, Any>,
        @Query("profile") profile: String? = null,
    ): Response<McpServer>

    @POST("api/mcp/servers/{name}/auth")
    suspend fun authMcpServer(
        @Path("name") name: String,
        @Query("profile") profile: String? = null,
    ): Response<McpOAuthFlowResponse>

    @GET("api/mcp/oauth/flows/{flow_id}")
    suspend fun getMcpOAuthFlowStatus(
        @Path("flow_id") flowId: String,
        @Query("profile") profile: String? = null,
    ): Response<McpOAuthFlowResponse>

    @GET("api/mcp/catalog")
    suspend fun getMcpCatalog(
        @Query("profile") profile: String? = null,
    ): Response<McpCatalogResponse>

    @POST("api/mcp/catalog/install")
    suspend fun installMcpCatalogEntry(
        @Body body: McpCatalogInstallRequest,
        @Query("profile") profile: String? = null,
    ): Response<McpCatalogInstallResponse>

    @GET("api/webhooks")
    suspend fun getWebhooks(): Response<WebhooksResponse>

    @POST("api/webhooks/enable")
    suspend fun toggleWebhooks(
        @Body body: WebhooksToggleRequest,
    ): Response<Unit>

    @POST("api/webhooks")
    suspend fun createWebhook(
        @Body body: CreateWebhookRequest,
    ): Response<WebhookSubscription>

    @DELETE("api/webhooks/{name}")
    suspend fun deleteWebhook(
        @Path("name") name: String,
    ): Response<DeleteWebhookResponse>

    @PUT("api/webhooks/{name}/enabled")
    suspend fun setWebhookEnabled(
        @Path("name") name: String,
        @Body body: WebhookToggleSubscriptionRequest,
    ): Response<Unit>

    @GET("api/model/options")
    suspend fun getModelOptions(
        @Query("refresh") refresh: Boolean = false,
        @Query("include_unconfigured") includeUnconfigured: Boolean = false,
        @Query("profile") profile: String? = null,
    ): Response<ModelOptionsResponse>

    @GET("api/model/auxiliary")
    suspend fun getAuxiliaryModels(): Response<AuxiliaryModelsResponse>

    @GET("api/model/moa")
    suspend fun getMoaModels(): Response<MoaConfigResponse>

    @PUT("api/model/moa")
    suspend fun saveMoaModels(
        @Body body: MoaConfigResponse,
    ): Response<MoaConfigResponse>

    @POST("api/model/set")
    suspend fun setModelAssignment(
        @Body body: ModelAssignmentRequest,
    ): Response<ModelAssignmentResponse>

    @GET("api/logs")
    suspend fun getLogs(
        @Query("file") file: String = "agent",
        @Query("lines") lines: Int = 100,
        @Query("level") level: String = "ALL",
        @Query("component") component: String = "all",
    ): Response<LogResponse>

    @GET("api/dashboard/plugins/hub")
    suspend fun getPlugins(): Response<PluginsHubResponse>

    @GET("api/dashboard/plugins/catalog")
    suspend fun getPluginCatalog(): Response<com.m57.hermescontrol.data.model.PluginCatalogResponse>

    @POST("api/dashboard/agent-plugins/install")
    suspend fun installPlugin(
        @Body body: AgentPluginInstallBody,
    ): Response<Unit>

    @DELETE("api/dashboard/agent-plugins/{name}")
    suspend fun uninstallPlugin(
        @Path("name", encoded = true) name: String,
    ): Response<Unit>

    @POST("api/dashboard/agent-plugins/{name}/update")
    suspend fun updatePlugin(
        @Path("name", encoded = true) name: String,
    ): Response<Unit>

    @POST("api/dashboard/agent-plugins/{name}/enable")
    suspend fun enablePlugin(
        @Path("name", encoded = true) name: String,
    ): Response<Unit>

    @POST("api/dashboard/agent-plugins/{name}/disable")
    suspend fun disablePlugin(
        @Path("name", encoded = true) name: String,
    ): Response<Unit>

    @GET("api/dashboard/plugins/rescan")
    suspend fun rescanPlugins(): Response<Unit>

    @PUT("api/dashboard/plugin-providers")
    suspend fun savePluginProviders(
        @Body body: PluginProvidersPutRequest,
    ): Response<Unit>

    @POST("api/dashboard/plugins/{name}/visibility")
    suspend fun setPluginVisibility(
        @Path("name", encoded = true) name: String,
        @Body body: Map<String, Boolean>,
    ): Response<Unit>

    @GET("api/messaging/platforms")
    suspend fun getMessagingPlatforms(
        @Query("profile") profile: String? = null,
    ): Response<MessagingPlatformResponse>

    @PUT("api/messaging/platforms/{platform_id}")
    suspend fun configurePlatform(
        @Path("platform_id") platformId: String,
        @Body config: MessagingPlatformUpdate,
    ): Response<Unit>

    @POST("api/messaging/platforms/{platform_id}/test")
    suspend fun testMessagingPlatform(
        @Path("platform_id") platformId: String,
    ): Response<MessagingPlatformTestResult>

    @DELETE("api/messaging/platforms/{platform_id}")
    suspend fun removeMessagingPlatform(
        @Path("platform_id") platformId: String,
    ): Response<Unit>

    @POST("api/messaging/telegram/onboarding/start")
    suspend fun startTelegramOnboarding(
        @Body body: TelegramOnboardingStartRequest,
    ): Response<TelegramOnboardingStartResponse>

    @GET("api/messaging/telegram/onboarding/{pairing_id}")
    suspend fun getTelegramOnboardingStatus(
        @Path("pairing_id") pairingId: String,
    ): Response<TelegramOnboardingStatusResponse>

    @POST("api/messaging/telegram/onboarding/{pairing_id}/apply")
    suspend fun applyTelegramOnboarding(
        @Path("pairing_id") pairingId: String,
        @Body body: TelegramOnboardingApplyRequest,
    ): Response<TelegramOnboardingApplyResponse>

    @HTTP(method = "DELETE", path = "api/messaging/telegram/onboarding/{pairing_id}", hasBody = false)
    suspend fun cancelTelegramOnboarding(
        @Path("pairing_id") pairingId: String,
    ): Response<Unit>

    // ── DM pairing management (issue #776) ──────────────────────────────
    // Approve/revoke messaging users who requested access via pairing
    // codes. Pending requests are approved by `request_id` (as returned by
    // GET /api/pairing); the `code` field is the one-time code a user
    // relays from their DM.

    @GET("api/pairing")
    suspend fun getPairing(): Response<PairingResponse>

    @POST("api/pairing/approve")
    suspend fun approvePairing(
        @Body body: PairingApproveRequest,
    ): Response<Unit>

    @POST("api/pairing/revoke")
    suspend fun revokePairing(
        @Body body: PairingRevokeRequest,
    ): Response<Unit>

    @POST("api/pairing/clear-pending")
    suspend fun clearPendingPairing(): Response<Unit>

    // ── OAuth provider management (issue #534) ──────────────────────────
    // Auth: the dashboard gates /start, /submit, /disconnect, /cancel via
    // `_require_token`, which accepts either `X-Hermes-Session-Token` OR the
    // legacy `Authorization: Bearer <token>`. ApiClient already injects the
    // Bearer token on every request, so no extra header code is needed here.
    // (poll is tokenless — read-only session state.)

    @GET("api/providers/oauth")
    suspend fun getOAuthProviders(): Response<OAuthProvidersResponse>

    @DELETE("api/providers/oauth/{provider_id}")
    suspend fun disconnectOAuthProvider(
        @Path("provider_id") providerId: String,
    ): Response<Unit>

    @POST("api/providers/oauth/{provider_id}/start")
    suspend fun startOAuthLogin(
        @Path("provider_id") providerId: String,
    ): Response<OAuthStartResponse>

    @POST("api/providers/oauth/{provider_id}/submit")
    suspend fun submitOAuthCode(
        @Path("provider_id") providerId: String,
        @Body body: OAuthSubmitRequest,
    ): Response<OAuthSubmitResponse>

    @GET("api/providers/oauth/{provider_id}/poll/{session_id}")
    suspend fun pollOAuthSession(
        @Path("provider_id") providerId: String,
        @Path("session_id") sessionId: String,
    ): Response<OAuthPollResponse>

    @HTTP(method = "DELETE", path = "api/providers/oauth/sessions/{session_id}", hasBody = false)
    suspend fun cancelOAuthSession(
        @Path("session_id") sessionId: String,
    ): Response<OAuthCancelResponse>

    @GET("api/env")
    suspend fun getEnvVars(): Response<Map<String, EnvVarConfig>>

    @PUT("api/env")
    suspend fun updateEnvVar(
        @Body body: EnvVarUpdate,
    ): Response<Unit>

    @POST("api/env/reveal")
    suspend fun revealEnvVar(
        @Body request: EnvVarRevealRequest,
    ): Response<EnvVarRevealResponse>

    @HTTP(method = "DELETE", path = "api/env", hasBody = true)
    suspend fun deleteEnvVar(
        @Body request: EnvVarDeleteRequest,
    ): Response<Unit>

    // Backend requires a JSON body (BackupRequest) — bodyless POST 422s.
    @POST("api/ops/backup")
    suspend fun triggerBackup(
        @Body body: BackupTriggerRequest,
    ): Response<ActionResponse>

    @POST("api/ops/doctor")
    suspend fun runDoctor(): Response<DoctorResponse>

    @GET("api/plugins/kanban/boards")
    suspend fun getKanbanBoards(): Response<KanbanBoardsResponse>

    @GET("api/plugins/kanban/board")
    suspend fun getKanbanBoard(): Response<KanbanBoardResponse>

    @POST("api/plugins/kanban/boards/{slug}/switch")
    suspend fun switchKanbanBoard(
        @Path("slug") slug: String,
    ): Response<Unit>

    @PATCH("api/plugins/kanban/tasks/{id}")
    suspend fun updateKanbanTask(
        @Path("id") taskId: String,
        @Body body: Map<String, String?>,
    ): Response<Unit>

    @POST("api/plugins/kanban/tasks")
    suspend fun createKanbanTask(
        @Query("board") board: String?,
        @Body task: CreateTaskBody,
    ): Response<Unit>

    // ── Admin: Hermes update ──────────────────────────────────────────
    @GET("api/hermes/update/check")
    suspend fun checkHermesUpdate(
        @Query("force") force: Boolean = false,
    ): Response<UpdateCheckResponse>

    @POST("api/hermes/update")
    suspend fun updateHermes(): Response<ActionResponse>

    // Hermes Agent v1: work that would hold an in-place update (404 on older servers).
    @GET("api/hermes/update/active-work")
    suspend fun getUpdateActiveWork(): Response<UpdateActiveWorkResponse>

    @POST("api/hermes/update/cancel")
    suspend fun cancelHermesUpdate(
        @Body body: UpdateCancelRequest,
    ): Response<UpdateCancelResponse>

    // ── Admin: Hermes update receipt (issue #958) ──
    // Returns the durable record of the last `hermes update` run. 404 when no
    // receipt exists yet (handled as "no info to show", not an error).
    @GET("api/hermes/update/receipt")
    suspend fun getUpdateReceipt(): Response<UpdateReceiptResponse>

    // ── Admin: Portal ─────────────────────────────────────────────────
    @GET("api/portal")
    suspend fun getPortal(): Response<PortalResponse>

    // ── Admin: Curator ────────────────────────────────────────────────
    @GET("api/learning/graph")
    suspend fun getLearningGraph(
        @Query("profile") profile: String? = null,
    ): Response<LearningGraphResponse>

    @GET("api/curator")
    suspend fun getCurator(): Response<CuratorResponse>

    @PUT("api/curator/paused")
    suspend fun setCuratorPaused(
        @Body body: Map<String, Boolean>,
    ): Response<Map<String, Any>>

    @POST("api/curator/run")
    suspend fun runCurator(): Response<ActionResponse>

    // ── Admin: Memory ─────────────────────────────────────────────────
    @GET("api/memory")
    suspend fun getMemory(): Response<MemoryResponse>

    @GET("api/memory/providers/{name}/config")
    suspend fun getMemoryProviderConfig(
        @Path("name") name: String,
    ): Response<MemoryProviderConfigResponse>

    @PUT("api/memory/providers/{name}/config")
    suspend fun updateMemoryProviderConfig(
        @Path("name") name: String,
        @Body body: MemoryProviderConfigUpdateRequest,
    ): Response<MemoryProviderConfigUpdateResponse>

    @POST("api/memory/providers/{name}/setup")
    suspend fun setupMemoryProvider(
        @Path("name") name: String,
        @Body body: MemoryProviderSetupRequest,
    ): Response<MemoryProviderSetupResponse>

    @POST("api/memory/reset")
    suspend fun resetMemory(
        @Body body: MemoryResetRequest,
    ): Response<MemoryResetResponse>

    // ── Admin: Credential pool ────────────────────────────────────────
    @GET("api/credentials/pool")
    suspend fun getCredentialPool(): Response<CredentialPoolResponse>

    @POST("api/credentials/pool")
    suspend fun addCredentialPoolEntry(
        @Body body: Map<String, String>,
    ): Response<Map<String, Any>>

    @DELETE("api/credentials/pool/{provider}/{index}")
    suspend fun removeCredentialPoolEntry(
        @Path("provider") provider: String,
        @Path("index") index: Int,
    ): Response<Map<String, Any>>

    // ── Admin: Operations ─────────────────────────────────────────────
    @POST("api/ops/security-audit")
    suspend fun runSecurityAudit(): Response<ActionResponse>

    @POST("api/ops/prompt-size")
    suspend fun runPromptSize(): Response<ActionResponse>

    @POST("api/ops/dump")
    suspend fun runDump(): Response<ActionResponse>

    @POST("api/ops/config-migrate")
    suspend fun runConfigMigrate(): Response<ActionResponse>

    @POST("api/skills/hub/update")
    suspend fun updateSkillsFromHub(
        @Body body: Map<String, String> = emptyMap(),
    ): Response<ActionResponse>

    // ── Admin: Backup download ────────────────────────────────────────
    // @Streaming: backups are 300+ MB — Retrofit's default buffering of
    // ResponseBody OOMs the app (observed crash with a 327MB archive).
    @Streaming
    @GET("api/ops/backup/download")
    suspend fun downloadBackup(
        @Query("archive") archive: String,
    ): Response<ResponseBody>

    // ── Admin: Backup import ──────────────────────────────────────────
    // Multipart upload (issue #786): the path-based POST /api/ops/import
    // is useless on a phone (server-side path typed into the app); the
    // desktop's upload contract is the real one — file + force.
    @Multipart
    @POST("api/ops/import-upload")
    suspend fun importUpload(
        @Part("force") force: okhttp3.RequestBody,
        @Part file: okhttp3.MultipartBody.Part,
    ): Response<ActionResponse>

    // ── Admin: Debug share ────────────────────────────────────────────
    @POST("api/ops/debug-share")
    suspend fun runDebugShare(
        @Body body: Map<String, Any>,
    ): Response<DebugShareResponse>

    // ── Admin: Checkpoints ────────────────────────────────────────────
    @GET("api/ops/checkpoints")
    suspend fun getCheckpoints(): Response<CheckpointsResponse>

    @POST("api/ops/checkpoints/prune")
    suspend fun pruneCheckpoints(): Response<ActionResponse>

    // ── Admin: Shell hooks ────────────────────────────────────────────
    @GET("api/ops/hooks")
    suspend fun getHooks(): Response<HookResponse>

    @POST("api/ops/hooks")
    suspend fun createHook(
        @Body body: Map<String, Any>,
    ): Response<Map<String, Any>>

    @DELETE("api/ops/hooks")
    suspend fun deleteHook(
        @Body body: Map<String, String>,
    ): Response<Map<String, Any>>

    // ── Admin: Action status (log viewer) ────────────────────────────
    @GET("api/actions/{name}/status")
    suspend fun getActionStatus(
        @Path("name") name: String,
        @Query("lines") lines: Int = 200,
        @Query("action_id") actionId: String? = null,
    ): Response<ActionStatusResponse>

    // ── Managed Files ──────────────────────────────────────────────────
    // Backed by hermes_cli/web_server.py /api/files* endpoints. The mobile app
    // talks to the dashboard (9119) and authenticates with the standard
    // Bearer/session-cookie middleware, so no ?token= query param is needed.
    @GET("api/files")
    suspend fun listManagedFiles(
        @Query("path") path: String? = null,
    ): Response<ManagedFilesListResponse>

    @GET("api/files/read")
    suspend fun readManagedFile(
        @Query("path") path: String,
    ): Response<ManagedFileRead>

    @POST("api/files/upload")
    suspend fun uploadManagedFile(
        @Body body: ManagedFileUpload,
    ): Response<ManagedFileActionResponse>

    @Multipart
    @POST("api/files/upload-stream")
    suspend fun uploadManagedFileStream(
        @Part("path") path: okhttp3.RequestBody,
        @Part("overwrite") overwrite: okhttp3.RequestBody,
        @Part file: okhttp3.MultipartBody.Part,
    ): Response<ManagedFileActionResponse>

    @POST("api/files/mkdir")
    suspend fun createManagedDirectory(
        @Body body: ManagedDirectoryCreate,
    ): Response<ManagedFileActionResponse>

    @HTTP(method = "DELETE", path = "api/files", hasBody = true)
    suspend fun deleteManagedFile(
        @Body body: ManagedFileDelete,
    ): Response<ManagedFileActionResponse>

    // ── Autonomous Worker (mobile_worker plugin) ───────────────────────
    @GET("api/plugins/mobile_worker/inbox")
    suspend fun getWorkerInbox(
        @Query("since") since: Long,
        @Query("limit") limit: Int = 50,
    ): Response<com.m57.hermescontrol.worker.InboxResponse>

    @POST("api/plugins/mobile_worker/inbox/{id}/ack")
    suspend fun ackWorkerInbox(
        @Path("id") id: String,
    ): Response<com.m57.hermescontrol.worker.AckResponse>

    @GET("api/plugins/mobile_worker/escrows")
    suspend fun getWorkerEscrows(
        @Query("status") status: String = "pending",
    ): Response<com.m57.hermescontrol.worker.EscrowsResponse>

    @POST("api/plugins/mobile_worker/escrow/{id}/decision")
    suspend fun decideWorkerEscrow(
        @Path("id") id: String,
        @Body body: com.m57.hermescontrol.worker.EscrowDecisionRequest,
    ): Response<com.m57.hermescontrol.worker.EscrowDecisionResponse>

    @POST("api/plugins/mobile_worker/push/register")
    suspend fun registerPushToken(
        @Body body: com.m57.hermescontrol.worker.PushRegisterRequest,
    ): Response<com.m57.hermescontrol.worker.AckResponse>

    @HTTP(method = "DELETE", path = "api/plugins/mobile_worker/push/register", hasBody = true)
    suspend fun unregisterPushToken(
        @Body body: com.m57.hermescontrol.worker.PushUnregisterRequest,
    ): Response<com.m57.hermescontrol.worker.AckResponse>
}
