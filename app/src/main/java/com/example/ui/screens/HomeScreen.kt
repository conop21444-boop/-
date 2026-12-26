package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CropFree
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.HuntEntity
import com.example.service.ServiceSnapshot
import com.example.ui.GalleryScanState
import com.example.ui.components.ClayLogoBadge
import com.example.ui.components.HuntItemCard
import com.example.ui.components.SaydClayCard
import com.example.ui.components.SectionHeaderRow
import com.example.ui.theme.CrosshairOrange
import com.example.ui.theme.HunterGreenDeep
import com.example.ui.theme.VerifiedGreen

@Composable
fun HomeScreen(
    serviceState: ServiceSnapshot,
    recentHunts: List<HuntEntity>,
    galleryScanState: GalleryScanState,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onStartHunting: () -> Unit,
    onStopHunting: () -> Unit,
    onPickGalleryImage: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenHuntDetails: (Long) -> Unit,
    onOpenEyeControl: () -> Unit,
    isEyeControlRunning: Boolean,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit
) {
    val missingOverlay = !hasOverlayPermission
    val missingNotifications = !hasNotificationPermission

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .testTag("home_screen"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Subtle side badge + Clean centered clay-craft brand header
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        PalestineFlagBadge()
                    }

                    ClayLogoBadge(size = 104.dp)

                    Text(
                        text = "SAYD",
                        style = MaterialTheme.typography.headlineLarge.copy(
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 2.sp
                        ),
                        color = MaterialTheme.colorScheme.onBackground
                    )

                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (serviceState.isRunning) {
                            VerifiedGreen.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (serviceState.isRunning) VerifiedGreen else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    )
                            )
                            Text(
                                text = if (serviceState.isRunning) "شغّال" else "متوقف",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (serviceState.isRunning) VerifiedGreen else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Primary Start/Stop + Secondary Gallery buttons (clean & direct)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = { if (serviceState.isRunning) onStopHunting() else onStartHunting() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .testTag("toggle_hunt_service_button"),
                        shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (serviceState.isRunning) CrosshairOrange else HunterGreenDeep,
                            contentColor = Color.White
                        ),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 2.dp)
                    ) {
                        Icon(
                            imageVector = if (serviceState.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (serviceState.isRunning) "إيقاف الصيد" else "تشغيل الصيد",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                        )
                    }

                    OutlinedButton(
                        onClick = onPickGalleryImage,
                        enabled = galleryScanState !is GalleryScanState.Scanning,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("pick_gallery_button"),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        if (galleryScanState is GalleryScanState.Scanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = "جاري الفحص...")
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PhotoLibrary,
                                contentDescription = null,
                                modifier = Modifier.size(19.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(text = "اختيار صورة من المعرض")
                        }
                    }

                    OutlinedButton(
                        onClick = onOpenEyeControl,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("open_eye_control_button"),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(
                            1.2.dp,
                            if (isEyeControlRunning) VerifiedGreen else MaterialTheme.colorScheme.outlineVariant
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Visibility,
                            contentDescription = null,
                            tint = if (isEyeControlRunning) VerifiedGreen else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isEyeControlRunning) "التحكم بالعين (شغّال)" else "التحكم بالعين",
                            color = if (isEyeControlRunning) VerifiedGreen else MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (!serviceState.isRunning && serviceState.errorMessage.isNotBlank()) {
                        Text(
                            text = serviceState.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (galleryScanState is GalleryScanState.Error) {
                        Text(
                            text = galleryScanState.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }

            // Show permissions ONLY when something is missing
            if (missingOverlay || missingNotifications) {
                item {
                    SaydClayCard(
                        modifier = Modifier.fillMaxWidth(),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (missingOverlay) {
                                CompactPermissionRow(
                                    icon = Icons.Rounded.Layers,
                                    label = "الظهور فوق التطبيقات",
                                    onGrant = onRequestOverlayPermission,
                                    testTag = "grant_overlay_button"
                                )
                            }
                            if (missingNotifications) {
                                CompactPermissionRow(
                                    icon = Icons.Rounded.NotificationsActive,
                                    label = "صلاحية الإشعارات",
                                    onGrant = onRequestNotificationPermission,
                                    testTag = "grant_notification_button"
                                )
                            }
                        }
                    }
                }
            }

            // Minimal 3-chip floating button quick hint
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GestureHintChip(
                        icon = Icons.Rounded.TouchApp,
                        label = "ضغطة: التقاط",
                        modifier = Modifier.weight(1f)
                    )
                    GestureHintChip(
                        icon = Icons.Rounded.CropFree,
                        label = "مطوّلة: قص",
                        modifier = Modifier.weight(1f)
                    )
                    GestureHintChip(
                        icon = Icons.Rounded.Videocam,
                        label = "مطوّلة: فيديو",
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Recent saved links preview
            if (recentHunts.isNotEmpty()) {
                item {
                    SectionHeaderRow(
                        title = stringResource(R.string.home_recent_title),
                        actionLabel = stringResource(R.string.home_view_all),
                        onAction = onOpenLibrary
                    )
                }

                items(recentHunts.take(3), key = { it.id }) { hunt ->
                    HuntItemCard(
                        hunt = hunt,
                        onOpenDetails = { onOpenHuntDetails(hunt.id) },
                        onOpenUrl = onOpenUrl,
                        onCopyUrl = onCopyUrl
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(6.dp)) }
        }
    }
}

@Composable
private fun GestureHintChip(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun CompactPermissionRow(
    icon: ImageVector,
    label: String,
    onGrant: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .height(48.dp)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onGrant)
                .testTag(testTag)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 16.dp)
            ) {
                Text(
                    text = "تفعيل",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = Color.White
                )
            }
        }
    }
}

@Composable
private fun PalestineFlagBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.testTag("palestine_free_badge"),
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "فلسطين حرة",
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = RoundedCornerShape(2.dp),
                border = BorderStroke(0.5.dp, Color.Black.copy(alpha = 0.25f))
            ) {
                Canvas(
                    modifier = Modifier.size(width = 20.dp, height = 13.dp)
                ) {
                    val w = size.width
                    val h = size.height
                    val stripeH = h / 3f
                    // Black, White, Green horizontal stripes
                    drawRect(color = Color(0xFF111111), topLeft = Offset.Zero, size = Size(w, stripeH))
                    drawRect(color = Color.White, topLeft = Offset(0f, stripeH), size = Size(w, stripeH))
                    drawRect(color = Color(0xFF007A3D), topLeft = Offset(0f, stripeH * 2f), size = Size(w, stripeH))
                    // Red hoist triangle on the left
                    val triangle = Path().apply {
                        moveTo(0f, 0f)
                        lineTo(w * 0.44f, h / 2f)
                        lineTo(0f, h)
                        close()
                    }
                    drawPath(path = triangle, color = Color(0xFFCE1126))
                }
            }
        }
    }
}

