package io.github.mouse233.bluehotspot.server.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable
sealed interface ServerDestination : NavKey {
    @Serializable
    data object Home : ServerDestination

    @Serializable
    data object PrivilegeSettings : ServerDestination
}
