package com.m57.hermescontrol.data.model
import kotlinx.serialization.Serializable

@Serializable
data class ActionStatusResponse(
    val exit_code: Int? = null,
    val lines: List<String>? = null,
    val name: String? = null,
    val pid: Int? = null,
    val running: Boolean? = null,
    val action_id: String? = null,
    val waiting_for_idle: Boolean? = null,
    val cancelling: Boolean? = null,
    val cancelled: Boolean? = null,
    val can_cancel: Boolean? = null,
    val wait_remaining_s: Double? = null,
    val active_work: List<UpdateActiveWork>? = null,
    val receipt: UpdateReceiptSummary? = null,
)
