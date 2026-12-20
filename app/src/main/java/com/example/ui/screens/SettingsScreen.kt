package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AppSettings
import com.example.data.DisplayDialect
import com.example.ui.components.PermissionSnapshot
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    permissions: PermissionSnapshot,
    onSetDialect: (DisplayDialect) -> Unit,
    onSetVadSensitivity: (Int) -> Unit,
    onSetThemeMode: (String) -> Unit,
    onRequestOverlay: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenOnboarding: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .testTag("settings_screen"),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.nav_settings),
                    style = MaterialTheme.typography.headlineSmall
                )
            }

            // Display Preferences
            item {
                SettingsCard(title = stringResource(R.string.settings_display_section)) {
                    Text(
                        text = stringResource(R.string.settings_default_dialect),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.defaultDialect == DisplayDialect.BALADI,
                            onClick = { onSetDialect(DisplayDialect.BALADI) },
                            label = { Text("مصري بالبلدي") },
                            modifier = Modifier.testTag("dialect_baladi_chip")
                        )
                        FilterChip(
                            selected = settings.defaultDialect == DisplayDialect.FUSHA,
                            onClick = { onSetDialect(DisplayDialect.FUSHA) },
                            label = { Text("فصحى") },
                            modifier = Modifier.testTag("dialect_fusha_chip")
                        )
                    }
                }
            }

            // Audio / VAD
            item {
                SettingsCard(title = stringResource(R.string.settings_audio_section)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.settings_vad_sensitivity),
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = "${settings.vadSensitivity} / 5",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        text = stringResource(R.string.settings_vad_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = settings.vadSensitivity.toFloat(),
                        onValueChange = { onSetVadSensitivity(it.roundToInt().coerceIn(1, 5)) },
                        valueRange = 1f..5f,
                        steps = 3,
                        modifier = Modifier.testTag("vad_sensitivity_slider")
                    )
                }
            }

            // Theme
            item {
                SettingsCard(title = stringResource(R.string.settings_theme_section)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = settings.themeMode == "system",
                            onClick = { onSetThemeMode("system") },
                            label = { Text(stringResource(R.string.settings_theme_system)) },
                            modifier = Modifier.testTag("theme_system_chip")
                        )
                        FilterChip(
                            selected = settings.themeMode == "light",
                            onClick = { onSetThemeMode("light") },
                            label = { Text(stringResource(R.string.settings_theme_light)) },
                            modifier = Modifier.testTag("theme_light_chip")
                        )
                        FilterChip(
                            selected = settings.themeMode == "dark",
                            onClick = { onSetThemeMode("dark") },
                            label = { Text(stringResource(R.string.settings_theme_dark)) },
                            modifier = Modifier.testTag("theme_dark_chip")
                        )
                    }
                }
            }

            // Permissions & Onboarding
            item {
                SettingsCard(title = stringResource(R.string.settings_guide_section)) {
                    PermStatusLine(
                        icon = Icons.Rounded.Layers,
                        title = stringResource(R.string.home_perm_overlay),
                        granted = permissions.hasOverlay,
                        onClick = onRequestOverlay
                    )
                    PermStatusLine(
                        icon = Icons.Rounded.NotificationsActive,
                        title = stringResource(R.string.home_perm_notif),
                        granted = permissions.hasNotifications,
                        onClick = onRequestNotifications
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedButton(
                        onClick = onOpenOnboarding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("reopen_onboarding_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null)
                        Text(
                            text = "  ${stringResource(R.string.settings_open_onboarding)}",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(10.dp)) }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun PermStatusLine(
    icon: ImageVector,
    title: String,
    granted: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = onClick) {
            Text(
                text = if (granted) stringResource(R.string.home_perm_done)
                else stringResource(R.string.home_perm_grant)
            )
        }
    }
}
