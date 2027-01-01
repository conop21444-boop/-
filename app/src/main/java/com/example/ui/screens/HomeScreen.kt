package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AccessibilityNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.components.PalestineFlagBadge
import com.example.ui.theme.CrosshairOrange
import com.example.ui.theme.HunterGreenDeep
import com.example.ui.theme.SkyBlueSecondary
import com.example.ui.theme.TrailSandGold
import com.example.ui.theme.VerifiedGreen
import com.example.voice.AgentPhase
import com.example.voice.VoiceAgentSnapshot

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    agentState: VoiceAgentSnapshot,
    hasMicPermission: Boolean,
    hasOverlayPermission: Boolean,
    hasNotificationPermission: Boolean,
    isAccessibilityEnabled: Boolean,
    onRequestMicPermission: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onMicTap: () -> Unit,
    onSubmitTextCommand: (String) -> Unit,
    onStartOrbService: () -> Unit,
    onStopOrbService: () -> Unit,
    onCopyText: (String) -> Unit,
    onSpeakText: (String) -> Unit,
    onDismissFullAnswer: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenUpgrade: () -> Unit,
    isPro: Boolean = false
) {
    var textCommand by remember { mutableStateOf("") }
    var showPermissionsSheet by remember { mutableStateOf(false) }
    var showStepDetails by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val isKeyboardOpen = WindowInsets.ime.getBottom(density) > 0

    val missingCount = listOf(
        !hasMicPermission,
        !isAccessibilityEnabled,
        !hasOverlayPermission,
        !hasNotificationPermission
    ).count { it }

    val orbColor by animateColorAsState(
        targetValue = when (agentState.phase) {
            AgentPhase.LISTENING -> CrosshairOrange
            AgentPhase.THINKING -> SkyBlueSecondary
            AgentPhase.ACTING -> VerifiedGreen
            AgentPhase.SPEAKING -> TrailSandGold
            AgentPhase.DONE -> VerifiedGreen
            AgentPhase.ERROR -> MaterialTheme.colorScheme.error
            AgentPhase.IDLE -> HunterGreenDeep
        },
        animationSpec = tween(320),
        label = "orb_color"
    )

    val pulseTransition = rememberInfiniteTransition(label = "orb_pulse")
    val coreScale by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = when (agentState.phase) {
            AgentPhase.LISTENING -> 1.07f
            AgentPhase.SPEAKING -> 1.05f
            AgentPhase.THINKING, AgentPhase.ACTING -> 1.03f
            else -> 1f
        },
        animationSpec = infiniteRepeatable(tween(780), RepeatMode.Reverse),
        label = "orb_core_scale"
    )
    val haloScale by pulseTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = when (agentState.phase) {
            AgentPhase.LISTENING -> 1.18f
            AgentPhase.SPEAKING -> 1.14f
            AgentPhase.THINKING, AgentPhase.ACTING -> 1.09f
            else -> 1.02f
        },
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "orb_halo_scale"
    )

    val hasFullAnswer = agentState.lastFullAnswer.isNotBlank()
    val shownTranscript = agentState.liveTranscript.ifBlank { agentState.activeCommand }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .drawBehind {
                // Soft ambient radial glow centered around the voice orb
                val glowRadius = size.minDimension * 0.72f
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            orbColor.copy(alpha = 0.13f),
                            orbColor.copy(alpha = 0.04f),
                            Color.Transparent
                        ),
                        center = Offset(size.width / 2f, size.height * 0.44f),
                        radius = glowRadius
                    ),
                    radius = glowRadius,
                    center = Offset(size.width / 2f, size.height * 0.44f)
                )
            }
            .imePadding()
            .testTag("home_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 560.dp)
                .padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 1. Whisper-quiet single top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "SAYD",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 2.sp
                        ),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    PalestineFlagBadge()
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // Compact Upgrade pill
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (isPro) VerifiedGreen.copy(alpha = 0.14f) else TrailSandGold.copy(alpha = 0.20f),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
                            .clickable(onClick = onOpenUpgrade)
                            .testTag("open_upgrade_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WorkspacePremium,
                                contentDescription = "ترقية",
                                tint = if (isPro) VerifiedGreen else TrailSandGold,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = if (isPro) "برو" else "ترقية",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (isPro) VerifiedGreen else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }

                    // Compact Floating Orb toggle pill right in the header
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (agentState.isServiceRunning) {
                            VerifiedGreen.copy(alpha = 0.14f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                if (agentState.isServiceRunning) onStopOrbService() else onStartOrbService()
                            }
                            .testTag("toggle_voice_service_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (agentState.isServiceRunning) VerifiedGreen
                                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                    )
                            )
                            Text(
                                text = "العائمة",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (agentState.isServiceRunning) VerifiedGreen else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(
                        onClick = onOpenHistory,
                        modifier = Modifier.testTag("open_history_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = "سجل الأوامر",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("open_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "الإعدادات",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 2. Centered hero voice stage — pure space and calm
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                // Multi-ring living voice orb (shrinks neatly when keyboard opens)
                val compactOrb = hasFullAnswer || isKeyboardOpen
                Box(
                    modifier = Modifier
                        .size(
                            when {
                                isKeyboardOpen -> 88.dp
                                hasFullAnswer -> 156.dp
                                else -> 210.dp
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        modifier = Modifier
                            .size(
                                when {
                                    isKeyboardOpen -> 84.dp
                                    hasFullAnswer -> 152.dp
                                    else -> 204.dp
                                }
                            )
                            .scale(haloScale),
                        shape = CircleShape,
                        color = orbColor.copy(alpha = 0.10f)
                    ) {}

                    Surface(
                        modifier = Modifier
                            .size(
                                when {
                                    isKeyboardOpen -> 72.dp
                                    hasFullAnswer -> 126.dp
                                    else -> 164.dp
                                }
                            )
                            .scale(coreScale),
                        shape = CircleShape,
                        color = orbColor.copy(alpha = 0.18f)
                    ) {}

                    Surface(
                        modifier = Modifier
                            .size(
                                when {
                                    isKeyboardOpen -> 60.dp
                                    compactOrb -> 96.dp
                                    else -> 124.dp
                                }
                            )
                            .scale(coreScale)
                            .clip(CircleShape)
                            .clickable(onClick = onMicTap)
                            .testTag("main_mic_button"),
                        shape = CircleShape,
                        color = orbColor,
                        shadowElevation = 10.dp,
                        border = BorderStroke(2.5.dp, Color.White.copy(alpha = 0.85f))
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            when (agentState.phase) {
                                AgentPhase.THINKING -> CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 3.dp,
                                    modifier = Modifier.size(38.dp)
                                )
                                AgentPhase.ACTING -> Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = "إيقاف الأمر",
                                    tint = Color.White,
                                    modifier = Modifier.size(44.dp)
                                )
                                AgentPhase.LISTENING -> Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = "بسمعك",
                                    tint = Color.White,
                                    modifier = Modifier.size(48.dp)
                                )
                                AgentPhase.SPEAKING -> Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = "بيرد عليك",
                                    tint = Color.White,
                                    modifier = Modifier.size(46.dp)
                                )
                                AgentPhase.DONE -> Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "تم",
                                    tint = Color.White,
                                    modifier = Modifier.size(44.dp)
                                )
                                AgentPhase.ERROR -> Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = "خطأ",
                                    tint = Color.White,
                                    modifier = Modifier.size(44.dp)
                                )
                                AgentPhase.IDLE -> Icon(
                                    imageVector = Icons.Rounded.Mic,
                                    contentDescription = "اضغط واتكلم",
                                    tint = Color.White,
                                    modifier = Modifier.size(46.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Single serene status caption
                Text(
                    text = when (agentState.phase) {
                        AgentPhase.IDLE -> "اضغط واتكلم"
                        AgentPhase.LISTENING -> "بسمعك…"
                        AgentPhase.THINKING -> agentState.statusText.ifBlank { "بفكر…" }
                        AgentPhase.ACTING -> agentState.statusText.ifBlank { "بنفذ…" }
                        AgentPhase.SPEAKING -> "بيرد عليك…"
                        AgentPhase.DONE -> agentState.lastReply.ifBlank { "تمام" }
                        AgentPhase.ERROR -> agentState.errorMessage.ifBlank { "حصل خطأ، جرّب تاني" }
                    },
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = when (agentState.phase) {
                        AgentPhase.ERROR -> MaterialTheme.colorScheme.error
                        AgentPhase.DONE -> VerifiedGreen
                        AgentPhase.SPEAKING -> TrailSandGold
                        else -> MaterialTheme.colorScheme.onBackground
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 24.dp)
                )

                // Whisper-quiet live transcript (tap to toggle step trace)
                AnimatedVisibility(
                    visible = shownTranscript.isNotBlank() && !hasFullAnswer && agentState.phase != AgentPhase.IDLE,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .padding(top = 8.dp)
                            .clickable(enabled = agentState.activeSteps.isNotEmpty()) {
                                showStepDetails = !showStepDetails
                            }
                    ) {
                        Text(
                            text = "“$shownTranscript”",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        if (showStepDetails && agentState.activeSteps.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = agentState.activeSteps.last().let { "${it.actionLabel} • ${it.detail}" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Single clean answer card only when there is a rich summary/reply
                AnimatedVisibility(
                    visible = hasFullAnswer,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 18.dp)
                            .heightIn(max = 260.dp)
                            .testTag("full_answer_card"),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.94f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                        tonalElevation = 2.dp
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .verticalScroll(rememberScrollState())
                                    .padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 6.dp)
                            ) {
                                Text(
                                    text = agentState.lastFullAnswer,
                                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 25.sp),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { onSpeakText(agentState.lastFullAnswer) }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                        contentDescription = "قراءة",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(onClick = { onCopyText(agentState.lastFullAnswer) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = "نسخ",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                IconButton(onClick = onDismissFullAnswer) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "إغلاق",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // Single unobtrusive pill ONLY when a permission is missing and keyboard is closed
                AnimatedVisibility(visible = missingCount > 0 && !hasFullAnswer && !isKeyboardOpen) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, CrosshairOrange.copy(alpha = 0.25f)),
                        modifier = Modifier
                            .padding(top = 24.dp)
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
                            .clickable { showPermissionsSheet = true }
                            .testTag("open_permissions_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = CrosshairOrange,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (missingCount == 1) "باقي صلاحية واحدة للتشغيل الكامل" else "باقي $missingCount صلاحيات للتشغيل الكامل",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }
            }

            // 3. Single whisper-clean bottom input pill
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp),
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)),
                tonalElevation = 1.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (textCommand.isEmpty()) {
                            Text(
                                text = "أو اكتب أمرك هنا…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                            )
                        }
                        BasicTextField(
                            value = textCommand,
                            onValueChange = { textCommand = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (textCommand.isNotBlank()) {
                                        onSubmitTextCommand(textCommand.trim())
                                        textCommand = ""
                                    }
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("text_command_input")
                        )
                    }

                    IconButton(
                        onClick = {
                            if (textCommand.isNotBlank()) {
                                onSubmitTextCommand(textCommand.trim())
                                textCommand = ""
                            }
                        },
                        enabled = textCommand.isNotBlank(),
                        modifier = Modifier.testTag("send_text_command_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "إرسال",
                            tint = if (textCommand.isNotBlank()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                            }
                        )
                    }
                }
            }
        }
    }

    if (showPermissionsSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showPermissionsSheet = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "صلاحيات التشغيل",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                PermissionSheetRow(
                    icon = Icons.Rounded.Mic,
                    label = "الميكروفون",
                    granted = hasMicPermission,
                    onGrant = onRequestMicPermission,
                    testTag = "grant_mic_button"
                )
                PermissionSheetRow(
                    icon = Icons.Rounded.AccessibilityNew,
                    label = "إمكانية الوصول",
                    granted = isAccessibilityEnabled,
                    onGrant = onOpenAccessibilitySettings,
                    testTag = "grant_accessibility_button"
                )
                PermissionSheetRow(
                    icon = Icons.Rounded.Layers,
                    label = "الظهور فوق التطبيقات",
                    granted = hasOverlayPermission,
                    onGrant = onRequestOverlayPermission,
                    testTag = "grant_overlay_button"
                )
                PermissionSheetRow(
                    icon = Icons.Rounded.NotificationsActive,
                    label = "الإشعارات",
                    granted = hasNotificationPermission,
                    onGrant = onRequestNotificationPermission,
                    testTag = "grant_notification_button"
                )
            }
        }
    }
}

@Composable
private fun PermissionSheetRow(
    icon: ImageVector,
    label: String,
    granted: Boolean,
    onGrant: () -> Unit,
    testTag: String
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(
            1.dp,
            if (granted) VerifiedGreen.copy(alpha = 0.25f) else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (granted) VerifiedGreen else CrosshairOrange,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (granted) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "مفعّل",
                    tint = VerifiedGreen,
                    modifier = Modifier.size(22.dp)
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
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
    }
}
