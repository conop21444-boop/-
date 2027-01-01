package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.WorkspacePremium
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.CloudUserProfile
import com.example.data.SaydCloudRepository
import com.example.ui.components.SaydClayCard
import com.example.ui.theme.CrosshairOrange
import com.example.ui.theme.TrailSandGold
import com.example.ui.theme.VerifiedGreen

@Composable
fun UpgradeScreen(
    profile: CloudUserProfile?,
    verifiedReferrals: Int,
    redeemMessage: String,
    redeemSuccess: Boolean?,
    isRedeeming: Boolean,
    onBack: () -> Unit,
    onCopyText: (String) -> Unit,
    onRedeemCode: (String) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val context = LocalContext.current
    var friendCodeInput by remember { mutableStateOf("") }

    val required = SaydCloudRepository.REQUIRED_REFERRALS_FOR_FREE_PRO
    val progress = (verifiedReferrals.toFloat() / required.toFloat()).coerceIn(0f, 1f)
    val unlockedByShares = verifiedReferrals >= required
    val isPaidPro = profile?.planStatus == "pro_paid"
    val isPro = isPaidPro || unlockedByShares
    val myCode = profile?.referralCode.orEmpty().ifBlank { "جارٍ التجهيز" }
    val alreadyRedeemed = profile?.redeemedCode.orEmpty().isNotBlank()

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
                .testTag("upgrade_screen"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("upgrade_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back),
                            tint = MaterialTheme.colorScheme.onBackground
                        )
                    }
                    Text(
                        text = "ترقية صَيد",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onBackground
                    )
                }
            }

            // Plan status hero card
            item {
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = if (isPro) VerifiedGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                    border = BorderStroke(
                        1.5.dp,
                        if (isPro) VerifiedGreen.copy(alpha = 0.45f) else TrailSandGold.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (isPro) Icons.Rounded.Verified else Icons.Rounded.WorkspacePremium,
                            contentDescription = null,
                            tint = if (isPro) VerifiedGreen else TrailSandGold,
                            modifier = Modifier.size(44.dp)
                        )
                        Text(
                            text = if (isPro) "باقة برو مفعّلة على حسابك" else "الباقة الاحترافية الكاملة",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                            color = MaterialTheme.colorScheme.onBackground,
                            textAlign = TextAlign.Center
                        )
                        if (!isPro) {
                            Text(
                                text = "٤٠٠ جنيه / شهرياً",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                                color = VerifiedGreen
                            )
                        }
                        Text(
                            text = "سرعة فائقة داخل التطبيقات • فهم عميق للمقصد والسياق • مزامنة السجل عبر جوجل • أولوية الصوت الطبيعي",
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // WhatsApp Subscription Card
            item {
                SaydClayCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "الاشتراك الشهري عبر واتساب",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "للاشتراك في باقة ٤٠٠ جنيه شهرياً أو تفعيل حسابك فوراً، تواصل معنا على الرقم ده:",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = SaydCloudRepository.WHATSAPP_DISPLAY,
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.ExtraBold,
                                        letterSpacing = 1.sp
                                    ),
                                    color = VerifiedGreen
                                )
                                IconButton(
                                    onClick = { onCopyText("01001298284") },
                                    modifier = Modifier.testTag("copy_whatsapp_number_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = "نسخ الرقم",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = {
                                val email = profile?.email.orEmpty()
                                val msg = "السلام عليكم، عايز أشترك في باقة صَيد برو (٤٠٠ج شهرياً). كودي: $myCode ${if (email.isNotBlank()) "وحسابي: $email" else ""}"
                                onOpenUrl("https://wa.me/${SaydCloudRepository.WHATSAPP_DIGITS}?text=${Uri.encode(msg)}")
                            },
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = VerifiedGreen, contentColor = Color.White),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("open_whatsapp_upgrade_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Chat,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "تواصل واتساب للتفعيل",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }

            // Free Unlock via 7 Confirmed Shares Card
            item {
                SaydClayCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "احصل عليها مجاناً بمشاركة ٧",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = if (unlockedByShares) VerifiedGreen.copy(alpha = 0.16f) else CrosshairOrange.copy(alpha = 0.14f)
                            ) {
                                Text(
                                    text = "$verifiedReferrals / $required",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                                    color = if (unlockedByShares) VerifiedGreen else CrosshairOrange,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                )
                            }
                        }

                        LinearProgressIndicator(
                            progress = { progress },
                            color = if (unlockedByShares) VerifiedGreen else TrailSandGold,
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(50))
                        )

                        Text(
                            text = "شارك كودك الشخصي مع ٧ من أصحابك. لما كل واحد يسجل دخوله بحساب جوجل ويدخل كودك، بيتأكد تلقائياً على قاعدة جوجل وتفتحلك الباقة مجاناً بالكامل.",
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        text = "كودك الشخصي",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = myCode,
                                        style = MaterialTheme.typography.titleMedium.copy(
                                            fontWeight = FontWeight.ExtraBold,
                                            letterSpacing = 2.sp
                                        ),
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { if (profile?.referralCode?.isNotBlank() == true) onCopyText(myCode) },
                                    modifier = Modifier.testTag("copy_referral_code_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = "نسخ الكود",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = {
                                val shareMsg = "جرّب تطبيق صَيد — مساعد صوتي مصري بيتحكم في الموبايل كله بالصوت! بعد ما تسجّل دخول أدخل كود الدعوة بتاعي عشان تتأكد المشاركة: $myCode"
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, shareMsg)
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(send, "مشاركة كود صَيد"))
                                }
                            },
                            shape = RoundedCornerShape(50),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("share_referral_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Share,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "شارك التطبيق مع أصحابك",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                    }
                }
            }

            // Confirm a Friend's Code Card (real anti-cheat verification!)
            item {
                SaydClayCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "عندك كود دعوة من صاحبك؟",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (alreadyRedeemed) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = VerifiedGreen
                                )
                                Text(
                                    text = "تم تأكيد الكود (${profile?.redeemedCode}) بنجاح من حسابك.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = VerifiedGreen
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = friendCodeInput,
                                onValueChange = { friendCodeInput = it.uppercase().take(12) },
                                label = { Text("اكتب كود الدعوة") },
                                singleLine = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("friend_referral_input")
                            )
                            Button(
                                onClick = {
                                    if (friendCodeInput.isNotBlank()) {
                                        onRedeemCode(friendCodeInput)
                                    }
                                },
                                enabled = friendCodeInput.length >= 6 && !isRedeeming,
                                shape = RoundedCornerShape(50),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("confirm_referral_button")
                            ) {
                                if (isRedeeming) {
                                    CircularProgressIndicator(
                                        color = Color.White,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(20.dp)
                                    )
                                } else {
                                    Text(
                                        text = "تأكيد المشاركة",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                                    )
                                }
                            }
                        }

                        if (redeemMessage.isNotBlank()) {
                            Text(
                                text = redeemMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (redeemSuccess == true) VerifiedGreen else MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }
        }
    }
}
