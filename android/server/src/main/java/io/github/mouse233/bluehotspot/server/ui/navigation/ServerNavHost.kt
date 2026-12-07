package io.github.mouse233.bluehotspot.server.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import io.github.mouse233.bluehotspot.server.ui.AppViewModel
import io.github.mouse233.bluehotspot.server.ui.HomeScreen
import io.github.mouse233.bluehotspot.server.ui.PrivilegeSettingsScreen

@Composable
internal fun ServerNavHost(viewModel: AppViewModel) {
    val backStack = rememberNavBackStack(ServerDestination.Home)
    val transitions = rememberServerNavigationTransitions()
    val tetheringState by viewModel.state.collectAsStateWithLifecycle()
    val privilegeState by viewModel.privilegeState.collectAsStateWithLifecycle()
    val connectedDevices by viewModel.connectedDevices.collectAsStateWithLifecycle()

    val popBackStack: () -> Unit = {
        if (backStack.size > 1) {
            backStack.removeLastOrNull()
        }
    }

    NavDisplay(
        backStack = backStack,
        modifier = Modifier.fillMaxSize(),
        onBack = popBackStack,
        transitionSpec = transitions.forward,
        popTransitionSpec = transitions.backward,
        predictivePopTransitionSpec = transitions.predictiveBack,
        entryProvider = { key ->
            when (val destination = key as? ServerDestination) {
                ServerDestination.Home -> NavEntry(key) {
                    HomeScreen(
                        state = tetheringState,
                        privilegeState = privilegeState,
                        connectedDevices = connectedDevices,
                        onStart = viewModel::start,
                        onStop = viewModel::stop,
                        onOpenPrivilegeSettings = {
                            if (backStack.lastOrNull() != ServerDestination.PrivilegeSettings) {
                                backStack.add(ServerDestination.PrivilegeSettings)
                            }
                        },
                    )
                }

                ServerDestination.PrivilegeSettings -> NavEntry(key) {
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                        viewModel.refreshSelectedPrivilege()
                    }
                    PrivilegeSettingsScreen(
                        state = privilegeState,
                        onSelectBackend = viewModel::selectBackend,
                        onRequestAuthorization = viewModel::requestAuthorization,
                        onRefresh = viewModel::refreshPrivilege,
                        onBack = popBackStack,
                        onContinue = popBackStack,
                    )
                }

                null -> error("Unknown navigation destination: $key")
            }
        },
    )
}
