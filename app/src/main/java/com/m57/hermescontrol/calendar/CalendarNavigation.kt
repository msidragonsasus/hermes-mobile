package com.m57.hermescontrol.calendar

import androidx.navigation3.runtime.NavKey
import com.m57.hermescontrol.navigation.AppContribution
import com.m57.hermescontrol.navigation.DestinationMetadata
import kotlinx.serialization.Serializable

/** [initialDate] (`YYYY-MM-DD`) opens the month containing that day with it selected. */
@Serializable
data class CalendarScreenKey(
    val initialDate: String? = null,
) : NavKey

@Serializable
data object PayrollScreenKey : NavKey

class CalendarContribution : AppContribution {
    override val id = "calendar.native"
    override val destinations =
        listOf(
            DestinationMetadata("calendar.home", "calendar/home", CalendarScreenKey::class, 1210),
            DestinationMetadata("payroll.home", "payroll/home", PayrollScreenKey::class, 1215),
        )
}
