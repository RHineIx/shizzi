package dev.shizzi.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shizzi.ClientUsage
import dev.shizzi.R
import dev.shizzi.SessionUiState
import dev.shizzi.Traffic
import dev.shizzi.ui.theme.ShizziTheme
import dev.shizzi.ui.theme.themedSurface

@Composable
fun DevicesChip(state: SessionUiState, onClick: () -> Unit) {
    val count = state.clientCount
    val countText = LocalContext.current.resources.getQuantityString(
        R.plurals.notification_device_count, count, count,
    )
    val firstLabel = state.clients.firstOrNull { it.mac != null }
        ?.displayName()
        ?.takeIf { count > 0 }

    Row(
        modifier = Modifier
            .widthIn(max = 190.dp)
            .themedSurface(fill = ShizziTheme.colors.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = ShizziTheme.spacing.md, vertical = ShizziTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ShizziTheme.spacing.sm),
    ) {
        Icon(
            imageVector = Icons.Filled.Devices,
            contentDescription = null,
            tint = ShizziTheme.colors.primary,
            modifier = Modifier.size(ShizziTheme.spacing.lg),
        )
        Text(
            text = if (firstLabel == null) countText else "$countText · $firstLabel",
            style = ShizziTheme.typography.caption,
            color = ShizziTheme.colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun DevicesSheet(state: SessionUiState, onDismiss: () -> Unit) {
    ThemedBottomSheet(onDismiss = onDismiss) {
        val count = state.clientCount
        val countText = LocalContext.current.resources.getQuantityString(
            R.plurals.notification_device_count, count, count,
        )

        Text(
            text = stringResource(R.string.connected_devices),
            style = ShizziTheme.typography.heading,
            color = ShizziTheme.colors.onSurface,
        )
        Text(
            text = countText,
            style = ShizziTheme.typography.body,
            color = ShizziTheme.colors.onSurfaceMuted,
        )
        Spacer(Modifier.height(ShizziTheme.spacing.lg))

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ShizziTheme.spacing.sm),
        ) {
            if (state.isTrafficAggregatedAtTunnel) {
                Text(
                    text = stringResource(R.string.client_traffic_aggregated),
                    style = ShizziTheme.typography.body,
                    color = ShizziTheme.colors.onSurfaceMuted,
                )
                Text(
                    text = stringResource(
                        R.string.session_traffic_total,
                        Traffic.format(state.traffic.up),
                        Traffic.format(state.traffic.down),
                    ),
                    style = ShizziTheme.typography.body,
                    color = ShizziTheme.colors.onSurface,
                )
            } else if (state.clients.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.client_traffic_note),
                    style = ShizziTheme.typography.body,
                    color = ShizziTheme.colors.onSurfaceMuted,
                )
            }

            if (state.clients.isEmpty()) {
                Text(
                    text = stringResource(
                        if (count == 0) R.string.notification_no_devices else R.string.no_identified_devices,
                    ),
                    style = ShizziTheme.typography.body,
                    color = ShizziTheme.colors.onSurfaceMuted,
                )
            }

            state.clients.forEach { client ->
                DeviceRow(client, showUsage = !state.isTrafficAggregatedAtTunnel)
                HorizontalDivider(color = ShizziTheme.colors.border.copy(alpha = 0.15f))
            }
        }
        Spacer(Modifier.height(ShizziTheme.spacing.lg))
    }
}

@Composable
private fun DeviceRow(client: ClientUsage, showUsage: Boolean) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = ShizziTheme.spacing.sm),
        verticalArrangement = Arrangement.spacedBy(ShizziTheme.spacing.xs),
    ) {
        Text(
            text = client.displayName(),
            style = ShizziTheme.typography.subheading,
            color = ShizziTheme.colors.onSurface,
        )
        val secondary = listOfNotNull(
            client.primaryAddress().takeIf { client.name != null },
            client.mac,
            client.downstream?.label,
        ).joinToString(" · ")
        if (secondary.isNotEmpty()) {
            Text(
                text = secondary,
                style = ShizziTheme.typography.caption,
                color = ShizziTheme.colors.onSurfaceMuted,
            )
        }
        if (showUsage) {
            Text(
                text = "↑ ${Traffic.format(client.up)}    ↓ ${Traffic.format(client.down)}",
                style = ShizziTheme.typography.body,
                color = ShizziTheme.colors.primary,
            )
        }
    }
}

internal fun ClientUsage.primaryAddress(): String =
    addresses.firstOrNull { '.' in it } ?: addresses.firstOrNull() ?: mac.orEmpty()

private fun ClientUsage.displayName(): String = name ?: primaryAddress()
