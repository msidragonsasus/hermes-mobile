package com.m57.hermescontrol.openresearch

import androidx.navigation3.runtime.NavKey
import com.m57.hermescontrol.navigation.AppContribution
import com.m57.hermescontrol.navigation.DestinationMetadata
import kotlinx.serialization.Serializable

@Serializable
data object OpenResearchScreenKey : NavKey

class OpenResearchContribution : AppContribution {
    override val id = "openresearch.native"
    override val destinations =
        listOf(
            DestinationMetadata("openresearch.home", "openresearch/home", OpenResearchScreenKey::class, 1400),
        )
}
