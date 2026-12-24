package com.example.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.HuntEntity
import com.example.data.HuntStatus
import com.example.ui.theme.AmbiguousAmber
import com.example.ui.theme.CrosshairOrange
import com.example.ui.theme.VerifiedGreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CrosshairReticleIcon(
    modifier: Modifier = Modifier,
    ringColor: Color = CrosshairOrange,
    centerColor: Color = CrosshairOrange,
    strokeWidth: Dp = 2.5.dp
) {
    Canvas(modifier = modifier) {
        val radius = size.minDimension / 2f
        val strokePx = strokeWidth.toPx()
        val circleRadius = radius * 0.62f
        val center = Offset(size.width / 2f, size.height / 2f)

        drawCircle(
            color = ringColor,
            radius = circleRadius,
            center = center,
            style = Stroke(width = strokePx)
        )
        drawCircle(
            color = centerColor,
            radius = radius * 0.14f,
            center = center
        )
        val inner = radius * 0.36f
        val outer = radius * 0.90f
        drawLine(ringColor, Offset(center.x, center.y - outer), Offset(center.x, center.y - inner), strokePx, StrokeCap.Round)
        drawLine(ringColor, Offset(center.x, center.y + inner), Offset(center.x, center.y + outer), strokePx, StrokeCap.Round)
        drawLine(ringColor, Offset(center.x - outer, center.y), Offset(center.x - inner, center.y), strokePx, StrokeCap.Round)
        drawLine(ringColor, Offset(center.x + inner, center.y), Offset(center.x + outer, center.y), strokePx, StrokeCap.Round)
    }
}

@Composable
fun SaydClayCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val clickableModifier = if (onClick != null) {
        modifier.clickable(onClick = onClick)
    } else {
        modifier
    }
    Card(
        modifier = clickableModifier,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.2.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        content()
    }
}

@Composable
fun HuntStatusBadge(
    status: HuntStatus,
    candidateCount: Int = 0,
    httpStatus: Int? = null
) {
    val (label, bg, fg, icon) = when (status) {
        HuntStatus.HIGH_CONFIDENCE -> {
            val suffix = if (httpStatus != null && httpStatus in 200..399) " • $httpStatus" else ""
            Quad(
                "مصدر نشط$suffix",
                VerifiedGreen.copy(alpha = 0.14f),
                VerifiedGreen,
                Icons.Rounded.CheckCircle
            )
        }
        HuntStatus.AMBIGUOUS -> {
            val text = if (candidateCount > 1) "$candidateCount محتمل" else "محتاج اختيار"
            Quad(
                text,
                AmbiguousAmber.copy(alpha = 0.16f),
                AmbiguousAmber,
                Icons.Rounded.HelpOutline
            )
        }
        HuntStatus.NOT_FOUND -> Quad(
            "غير موجود",
            MaterialTheme.colorScheme.surfaceContainerHigh,
            MaterialTheme.colorScheme.onSurfaceVariant,
            Icons.Rounded.SearchOff
        )
        HuntStatus.ERROR -> Quad(
            "خطأ",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.error,
            Icons.Rounded.ErrorOutline
        )
        HuntStatus.PROCESSING -> Quad(
            "جاري الفحص",
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.secondary,
            Icons.Rounded.HelpOutline
        )
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                color = fg,
                maxLines = 1
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
fun LocalThumbnailImage(
    path: String?,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val bitmapState = produceState<ImageBitmap?>(initialValue = null, key1 = path) {
        value = if (path.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(path)
                    if (file.exists()) {
                        BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
                    } else {
                        null
                    }
                }.getOrNull()
            }
        }
    }

    val image = bitmapState.value
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
fun HuntItemCard(
    hunt: HuntEntity,
    onOpenDetails: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    SaydClayCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("hunt_item_card_${hunt.id}"),
        onClick = onOpenDetails
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            LocalThumbnailImage(
                path = hunt.thumbnailPath,
                contentDescription = hunt.title,
                modifier = Modifier
                    .size(58.dp)
                    .clip(RoundedCornerShape(16.dp))
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HuntStatusBadge(
                        status = hunt.statusEnum,
                        candidateCount = hunt.candidates.size,
                        httpStatus = hunt.httpStatus
                    )
                    Text(
                        text = formatShortTime(hunt.createdAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }

                Text(
                    text = hunt.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = hunt.domain.ifBlank { hunt.summary },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (hunt.domain.isNotBlank()) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (hunt.url.isNotBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onCopyUrl(hunt.url) },
                        modifier = Modifier.testTag("copy_hunt_${hunt.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = stringResource(R.string.cd_copy_link),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(
                        onClick = { onOpenUrl(hunt.url) },
                        modifier = Modifier.testTag("open_hunt_${hunt.id}")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = stringResource(R.string.cd_open_link),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

fun formatShortTime(timestamp: Long): String {
    val sdf = SimpleDateFormat("dd MMM • hh:mm a", Locale("ar"))
    return sdf.format(Date(timestamp))
}

fun sourceLabelArabic(source: String): String = when (source) {
    "ocr_url" -> "رابط مباشر من الفريم"
    "google_search" -> "Google Search (مصدر موثّق)"
    "web_search" -> "بحث ويب بديل (DuckDuckGo)"
    "user_picked" -> "اختيارك اليدوي"
    else -> "غير محدد"
}

@Composable
fun SectionHeaderRow(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onBackground
        )
        if (actionLabel != null && onAction != null) {
            Surface(
                shape = RoundedCornerShape(50),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.clickable(onClick = onAction)
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
fun EmptyStatePanel(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    message: String,
    modifier: Modifier = Modifier
) {
    SaydClayCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(34.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

@Composable
fun ClayLogoBadge(size: Dp = 84.dp) {
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(2.dp, Color.White.copy(alpha = 0.8f)),
        shadowElevation = 6.dp
    ) {
        Image(
            painter = androidx.compose.ui.res.painterResource(id = R.drawable.sayd_logo_full),
            contentDescription = stringResource(R.string.cd_sayd_logo),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}
