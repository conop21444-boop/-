package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenshotMonitor
import androidx.compose.material.icons.rounded.Stop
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.HuntEntity
import com.example.data.SaydSettings
import com.example.service.ServiceSnapshot
import com.example.ui.GalleryScanState
import com.example.ui.components.ClayLogoBadge
import com.example.ui.components.CrosshairReticleIcon
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.HuntItemCard
import com.example.ui.components.SaydClayCard
import com.example.ui.components.SectionHeaderRow
import com.example.ui.theme.CrosshairOrange
import com.example.ui.theme.HunterGreenDeep
import com.example.ui.theme.SkyBlueSecondary
import com.example.ui.theme.SkyBlueSoft
import com.example.ui.theme.VerifiedGreen

@Composable
fun HomeScreen(
    settings: SaydSettings,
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
    onSelectBurstCount: (Int) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenHuntDetails: (Long) -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 600.dp)
                .testTag("home_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. SAYD Clay-Craft Hero Card inspired directly by logo colors (Sky Blue -> Hunter Green -> Sand)
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(28.dp),
                    border = BorderStroke(1.5.dp, SkyBlueSoft.copy(alpha = 0.7f)),
                    shadowElevation = 4.dp
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        SkyBlueSecondary,
                                        SkyBlueSoft,
                                        HunterGreenDeep
                                    )
                                )
                            )
                            .padding(20.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                ClayLogoBadge(size = 76.dp)
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = "SAYD",
                                            style = MaterialTheme.typography.headlineMedium.copy(
                                                fontWeight = FontWeight.ExtraBold,
                                                letterSpacing = 1.sp
                                            ),
                                            color = Color.White
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = if (serviceState.isRunning) {
                                                VerifiedGreen
                                            } else {
                                                Color.Black.copy(alpha = 0.30f)
                                            }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .size(8.dp)
                                                        .clip(CircleShape)
                                                        .background(
                                                            if (serviceState.isRunning) Color(0xFFA7F3B5) else Color(0xFFE5DED0)
                                                        )
                                                )
                                                Text(
                                                    text = stringResource(
                                                        if (serviceState.isRunning) R.string.home_running_badge else R.string.home_stopped_badge
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    }

                                    Text(
                                        text = stringResource(R.string.home_tagline),
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = Color(0xFFF9F6EE)
                                    )
                                    Text(
                                        text = "مربوط بـ Google Search الحي + فحص HTTP مباشر",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFE7F6EA)
                                    )
                                }
                            }

                            // Primary Action: Start / Stop Background Hunt Service
                            Button(
                                onClick = {
                                    if (serviceState.isRunning) onStopHunting() else onStartHunting()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(54.dp)
                                    .testTag("toggle_hunt_service_button"),
                                shape = RoundedCornerShape(18.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (serviceState.isRunning) CrosshairOrange else Color(0xFFFFFCF5),
                                    contentColor = if (serviceState.isRunning) Color.White else HunterGreenDeep
                                ),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp)
                            ) {
                                Icon(
                                    imageVector = if (serviceState.isRunning) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(
                                        if (serviceState.isRunning) R.string.home_stop_hunting else R.string.home_start_hunting
                                    ),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                                )
                            }

                            if (serviceState.isRunning && serviceState.statusText.isNotBlank()) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CrosshairReticleIcon(
                                        modifier = Modifier.size(18.dp),
                                        ringColor = Color(0xFFFFE5DC),
                                        centerColor = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                    Text(
                                        text = serviceState.statusText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFF7F4EB)
                                    )
                                }
                            } else if (!serviceState.isRunning && serviceState.errorMessage.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = Color(0xCC7D1E16)
                                ) {
                                    Text(
                                        text = serviceState.errorMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color(0xFFFFEAE6),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 1b. Floating Button 3 Modes Quick Guide
            item {
                SaydClayCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "أوضاع الزرار العائم",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "• ضغطة واحدة: التقاط فوري للفريم (أو 2–3 فريمات بفاصل نصف ثانية).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "• ضغطة مطوّلة ← تحديد جزء من الشاشة: تسحب مربع على الاسم أو الرابط بس ويصطاده بدقة أعلى.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "• ضغطة مطوّلة ← شوف الفيديو كله: يراقب لقطات الفيديو (كل 1.5 ثانية حتى 12 لقطة مختلفة)، ولما تدوس الزرار تاني يحللهم ويطلّعلك كل اللينكات باسم عربي بسيط.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // 2. Quick Gallery Test Card (zero-permission Photo Picker)
            item {
                SaydClayCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    borderColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.35f)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.secondary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center
                            ) {
                                if (galleryScanState is GalleryScanState.Scanning) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(22.dp),
                                        strokeWidth = 2.5.dp,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.PhotoLibrary,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.secondary,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.home_try_gallery),
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = if (galleryScanState is GalleryScanState.Scanning) {
                                        "جاري القراءة والبحث والتحقق من الرابط..."
                                    } else {
                                        stringResource(R.string.home_try_gallery_hint)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (galleryScanState is GalleryScanState.Error) {
                            Text(
                                text = galleryScanState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }

                        OutlinedButton(
                            onClick = onPickGalleryImage,
                            enabled = galleryScanState !is GalleryScanState.Scanning,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("pick_gallery_button"),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.2.dp, MaterialTheme.colorScheme.secondary)
                        ) {
                            Text(
                                text = if (galleryScanState is GalleryScanState.Scanning) "جاري الفحص..." else "اختيار لقطة شاشة",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }

            // 3. Burst Capture Quick Selector (1 / 2 / 3 frames spaced 0.5s apart)
            item {
                SaydClayCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BurstMode,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = stringResource(R.string.home_burst_title),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = stringResource(R.string.home_burst_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            listOf(1 to "١ فريم", 2 to "٢ فريم", 3 to "٣ فريمات").forEach { (count, label) ->
                                val selected = settings.burstCount == count
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { onSelectBurstCount(count) }
                                        .testTag("burst_option_$count"),
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerLow
                                    },
                                    border = if (selected) null else BorderStroke(
                                        1.dp,
                                        MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Permissions Readiness Checklist
            item {
                SaydClayCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.home_permissions_title),
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        PermissionRow(
                            icon = Icons.Rounded.Layers,
                            title = stringResource(R.string.home_perm_overlay),
                            granted = hasOverlayPermission,
                            onGrant = onRequestOverlayPermission,
                            testTag = "grant_overlay_button"
                        )
                        PermissionRow(
                            icon = Icons.Rounded.NotificationsActive,
                            title = stringResource(R.string.home_perm_notif),
                            granted = hasNotificationPermission,
                            onGrant = onRequestNotificationPermission,
                            testTag = "grant_notification_button"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ScreenshotMonitor,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "أندرويد بيطلب موافقة التقاط الشاشة مرة واحدة مع كل تشغيل للخدمة. والتطبيقات المحمية (DRM) بتمنع الالتقاط وتطلع فريم أسود.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // 5. Recent Saved Hunts Preview
            item {
                SectionHeaderRow(
                    title = stringResource(R.string.home_recent_title),
                    actionLabel = if (recentHunts.isNotEmpty()) stringResource(R.string.home_view_all) else null,
                    onAction = if (recentHunts.isNotEmpty()) onOpenLibrary else null
                )
            }

            if (recentHunts.isEmpty()) {
                item {
                    EmptyStatePanel(
                        icon = Icons.Rounded.BurstMode,
                        message = stringResource(R.string.home_empty_recent)
                    )
                }
            } else {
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
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    granted: Boolean,
    onGrant: () -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = if (granted) Icons.Rounded.CheckCircle else icon,
            contentDescription = null,
            tint = if (granted) VerifiedGreen else MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f)
        )
        if (granted) {
            Surface(
                shape = RoundedCornerShape(50),
                color = VerifiedGreen.copy(alpha = 0.14f)
            ) {
                Text(
                    text = stringResource(R.string.home_perm_done),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = VerifiedGreen,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        } else {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.tertiaryContainer,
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
                        text = stringResource(R.string.home_perm_grant),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
    }
}
