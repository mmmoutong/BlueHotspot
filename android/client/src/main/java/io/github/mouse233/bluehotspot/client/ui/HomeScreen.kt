package io.github.mouse233.bluehotspot.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SettingsInputAntenna
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.mouse233.bluehotspot.client.ble.BluetoothState
import io.github.mouse233.bluehotspot.client.ble.ConnectionState
import io.github.mouse233.bluehotspot.client.ble.VpnShareStatus
import io.github.mouse233.bluehotspot.client.ble.DiscoveredDevice

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(
    bluetoothState: BluetoothState,
    connectionState: ConnectionState,
    devices: List<DiscoveredDevice>,
    hotspotState: String,
    vpnShareStatus: VpnShareStatus?,
    vpnSharePending: Boolean,
    onVpnSharingChange: (Boolean) -> Unit,
    deviceName: String?,
    lastError: String?,
    onScan: () -> Unit,
    autoConnectEnabled: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    onConnect: (DiscoveredDevice) -> Unit,
    onDisconnect: () -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(
        rememberTopAppBarState(),
    )
    var menuExpanded by remember { mutableStateOf(false) }
    var aboutDialogVisible by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            LargeTopAppBar(
                title = { Text("BlueHotspot") },
                scrollBehavior = scrollBehavior,
                actions = {
                    Box {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(
                                Icons.Outlined.MoreVert,
                                contentDescription = "Menu",
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Automatic connection") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Bolt, contentDescription = null)
                                },
                                trailingIcon = {
                                    Switch(
                                        checked = autoConnectEnabled,
                                        onCheckedChange = {
                                            onAutoConnectChange(it)
                                            menuExpanded = false
                                        },
                                    )
                                },
                                onClick = {
                                    onAutoConnectChange(!autoConnectEnabled)
                                    menuExpanded = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("About") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Info, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    aboutDialogVisible = true
                                },
                            )
                        }
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item {
                Section(
                    title = "Android devices",
                    icon = Icons.Outlined.SettingsInputAntenna,
                    count = devices.size,
                ) {
                    SectionCard {
                        if (devices.isEmpty()) {
                            EmptyRow(
                                icon = Icons.Outlined.Search,
                                text = "No Android devices found",
                            )
                        } else {
                            devices.forEachIndexed { index, device ->
                                DeviceRow(
                                    device = device,
                                    isConnecting = connectionState == ConnectionState.Connecting ||
                                        connectionState == ConnectionState.Pairing,
                                    isConnected = connectionState == ConnectionState.Connected &&
                                        deviceName == device.name,
                                    onClick = { onConnect(device) },
                                )
                                if (index != devices.lastIndex) RowDivider()
                            }
                        }
                        RowDivider()
                        ActionRow(
                            icon = Icons.Outlined.Refresh,
                            title = "Scan again",
                            onClick = onScan,
                        )
                    }
                }
            }

            item {
                Section(title = "Connection", icon = Icons.Outlined.Link) {
                    SectionCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = if (connectionState == ConnectionState.Connected) {
                                    Icons.Outlined.CheckCircle
                                } else {
                                    Icons.Outlined.Circle
                                },
                                contentDescription = null,
                                tint = if (connectionState == ConnectionState.Connected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            Column {
                                Text(
                                    text = if (connectionState == ConnectionState.Connected) {
                                        deviceName ?: "Android device"
                                    } else {
                                        "No Android device"
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = connectionState.label(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        RowDivider()
                        StatusRow("Bluetooth", bluetoothState.label())
                        RowDivider()
                        StatusRow("Hotspot", hotspotState.label())
                        if (connectionState == ConnectionState.Connected) {
                            RowDivider()
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Share Android VPN", style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        if (vpnSharePending) "Updating…" else vpnShareStatus?.label ?: "Checking…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = vpnShareStatus?.enabled == true,
                                    enabled = !vpnSharePending && vpnShareStatus?.canChange == true &&
                                        (hotspotState == "ACTIVE" || vpnShareStatus.enabled),
                                    onCheckedChange = onVpnSharingChange,
                                )
                            }
                        }
                    }
                }
            }

            item {
                Section(title = "Controls", icon = Icons.Outlined.PowerSettingsNew) {
                    SectionCard {
                        if (connectionState == ConnectionState.Connected) {
                            ActionRow(
                                icon = Icons.Outlined.PowerSettingsNew,
                                title = "Start hotspot",
                                enabled = hotspotState !in setOf("STARTING", "ACTIVE"),
                                onClick = onStart,
                            )
                            RowDivider()
                            ActionRow(
                                icon = Icons.Outlined.Stop,
                                title = "Stop hotspot",
                                enabled = hotspotState == "ACTIVE",
                                onClick = onStop,
                            )
                            RowDivider()
                            ActionRow(
                                icon = Icons.Outlined.Close,
                                title = "Disconnect",
                                onClick = onDisconnect,
                                destructive = true,
                            )
                        } else {
                            ActionRow(
                                icon = Icons.Outlined.Search,
                                title = "Scan for Android device",
                                enabled = bluetoothState == BluetoothState.Ready,
                                onClick = onScan,
                            )
                        }
                    }
                }
            }

            if (lastError != null) {
                item {
                    Row(
                        modifier = Modifier.padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Text(
                            text = lastError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    if (aboutDialogVisible) {
        AlertDialog(
            onDismissRequest = { aboutDialogVisible = false },
            title = { Text("About BlueHotspot") },
            text = {
                Text("BlueHotspot lets an Android device control another Android device's already-configured Wi-Fi hotspot over encrypted Bluetooth Low Energy (BLE).")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        aboutDialogVisible = false
                        uriHandler.openUri(REPOSITORY_URL)
                    },
                ) {
                    Text("GitHub")
                }
            },
            dismissButton = {
                TextButton(onClick = { aboutDialogVisible = false }) {
                    Text("Close")
                }
            },
        )
    }
}

private const val REPOSITORY_URL = "https://github.com/mouse233/BlueHotspot"

@Composable
private fun Section(
    title: String,
    icon: ImageVector,
    count: Int? = null,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = title,
                modifier = Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (count != null) {
                Text(
                    text = count.toString(),
                    modifier = Modifier.padding(start = 8.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.outline,
                )
            }
        }
        content()
    }
}

@Composable
private fun SectionCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        content()
    }
}

@Composable
private fun DeviceRow(
    device: DiscoveredDevice,
    isConnecting: Boolean,
    isConnected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            Icons.Outlined.SettingsInputAntenna,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = "${device.id.uppercase()} · " +
                    if (device.rssi == 0) "Signal unavailable" else "${device.rssi} dBm",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            isConnecting -> Text(
                "Connecting",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            isConnected -> Text(
                "Connected",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            else -> Icon(
                Icons.Outlined.ChevronRight,
                contentDescription = "Connect",
                tint = MaterialTheme.colorScheme.outline,
            )
        }
    }
}

@Composable
private fun EmptyRow(icon: ImageVector, text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActionRow(
    icon: ImageVector,
    title: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val activeColor = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val contentColor = if (enabled) activeColor else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = contentColor)
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = contentColor,
            style = MaterialTheme.typography.bodyLarge,
        )
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.outline else contentColor,
        )
    }
}

@Composable
private fun StatusRow(title: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(
            value,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(modifier = Modifier.padding(start = 56.dp))
}

private fun BluetoothState.label(): String = when (this) {
    BluetoothState.Unsupported -> "Permission required"
    BluetoothState.PoweredOff -> "Powered off"
    BluetoothState.Ready -> "Ready"
}

private fun ConnectionState.label(): String = when (this) {
    ConnectionState.Disconnected -> "Disconnected"
    ConnectionState.Scanning -> "Scanning"
    ConnectionState.Connecting -> "Connecting"
    ConnectionState.Pairing -> "Pairing — approve the system prompt"
    ConnectionState.Connected -> "Connected and encrypted"
}

private fun String.label(): String = when (this) {
    "IDLE" -> "Idle"
    "STARTING" -> "Starting"
    "ACTIVE" -> "Active"
    "STOPPING" -> "Stopping"
    "FAILED" -> "Failed"
    "UNSUPPORTED" -> "Unsupported"
    "Unknown" -> "Unknown"
    else -> this
}
