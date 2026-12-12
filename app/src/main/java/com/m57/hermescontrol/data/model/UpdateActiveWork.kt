package com.m57.hermescontrol.data.model

import kotlinx.serialization.Serializable

/**
 * One unit of active work that would hold an in-place `hermes update`
 * (Hermes Agent v1 `GET /api/hermes/update/active-work`, also embedded in the
 * update action status while it drains). Only the fields the app renders are
 * declared; the server sends more (pid, job_id, work_id, ...).
 */
@Serializable
data class UpdateActiveWork(
    val kind: String? = null,
    val session_id: String? = null,
    val profile: String? = null,
    val title: String? = null,
    val current_tool: String? = null,
    val elapsed_s: Double? = null,
    val waiting_for_user: Boolean? = null,
)

@Serializable
data class UpdateActiveWorkResponse(
    val active_work: List<UpdateActiveWork> = emptyList(),
    val count: Int? = null,
)

@Serializable
data class UpdateCancelRequest(
    val action_id: String? = null,
)

@Serializable
data class UpdateCancelResponse(
    val ok: Boolean? = null,
    val cancelled: Boolean? = null,
    val pending_exit: Boolean? = null,
)
