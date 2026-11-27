package com.m57.hermescontrol.career

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class CareerChatDataReference(
    @SerialName("company_id") val companyId: String,
    @SerialName("company_name") val companyName: String,
    @SerialName("item_id") val itemId: String,
    val title: String,
    val category: String = "",
) {
    internal val key: Pair<String, String> get() = companyId to itemId
}

internal fun CareerCompanyDataItem.toChatDataReference(
    companyId: String,
    companyName: String,
): CareerChatDataReference = CareerChatDataReference(companyId, companyName, id, title, category)
