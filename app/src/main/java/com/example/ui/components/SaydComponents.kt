package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.CrosshairOrange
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
    val clickableModifier = if (onClick != null) modifier.clickable(onClick = onClick) else modifier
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
fun ClayLogoBadge(size: Dp = 84.dp) {
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(22.dp),
        border = BorderStroke(2.dp, Color.White.copy(alpha = 0.8f)),
        shadowElevation = 6.dp
    ) {
        Image(
            painter = painterResource(id = R.drawable.sayd_logo_full),
            contentDescription = stringResource(R.string.cd_sayd_logo),
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
fun PalestineFlagBadge(modifier: Modifier = Modifier) {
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
                Canvas(modifier = Modifier.size(width = 20.dp, height = 13.dp)) {
                    val w = size.width
                    val h = size.height
                    val stripeH = h / 3f
                    drawRect(color = Color(0xFF111111), topLeft = Offset.Zero, size = Size(w, stripeH))
                    drawRect(color = Color.White, topLeft = Offset(0f, stripeH), size = Size(w, stripeH))
                    drawRect(color = Color(0xFF007A3D), topLeft = Offset(0f, stripeH * 2f), size = Size(w, stripeH))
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

@Composable
fun EmptyStatePanel(
    icon: ImageVector,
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
                textAlign = TextAlign.Center
            )
        }
    }
}

fun formatShortTime(timestamp: Long): String {
    val sdf = SimpleDateFormat("dd MMM • hh:mm a", Locale("ar"))
    return sdf.format(Date(timestamp))
}
