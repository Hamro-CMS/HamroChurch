package com.hamrochurch.remote.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hamrochurch.remote.BuildConfig
import com.hamrochurch.remote.i18n.AppStrings
import com.hamrochurch.remote.network.HeartbeatChannel
import com.hamrochurch.remote.network.MobilePrivacySettings
import com.hamrochurch.remote.network.MobileTelemetrySyncState
import com.hamrochurch.remote.ui.theme.HamroCyan
import com.hamrochurch.remote.ui.theme.HamroPink
import com.hamrochurch.remote.ui.theme.LiveGreen
import com.hamrochurch.remote.ui.theme.SanctuaryBg
import com.hamrochurch.remote.ui.theme.SanctuaryBorder
import com.hamrochurch.remote.ui.theme.SanctuaryCard
import com.hamrochurch.remote.ui.theme.TextSecondary

@Composable
fun AnalyticsConsentDialog(
    nepaliLanguage: Boolean,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {},
        containerColor = SanctuaryCard,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = HamroPink,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = AppStrings.analyticsConsentTitle(nepaliLanguage),
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = Color.White
                )
            }
        },
        text = {
            Text(
                text = AppStrings.analyticsConsentBody(nepaliLanguage),
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = Color(0xFFE2E8F0)
            )
        },
        confirmButton = {
            Button(
                onClick = onAccept,
                colors = ButtonDefaults.buttonColors(containerColor = HamroPink),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = AppStrings.analyticsAccept(nepaliLanguage),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            OutlinedButton(
                onClick = onDecline,
                border = BorderStroke(1.dp, SanctuaryBorder),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = AppStrings.analyticsDecline(nepaliLanguage),
                    color = Color.White
                )
            }
        }
    )
}

@Composable
fun PrivacySettingsDialog(
    privacy: MobilePrivacySettings,
    syncState: MobileTelemetrySyncState,
    syncingNow: Boolean,
    deleting: Boolean,
    statusNote: String?,
    nepaliLanguage: Boolean,
    onToggleConsent: (Boolean) -> Unit,
    onCopyDeviceId: (String) -> Unit,
    onSyncNow: () -> Unit,
    onDeleteServerLogs: () -> Unit,
    onDismiss: () -> Unit
) {
    val enabled = privacy.consent == true

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SanctuaryCard,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = if (enabled) LiveGreen else HamroCyan,
                    modifier = Modifier.size(21.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = AppStrings.privacySettingsTitle(nepaliLanguage),
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                    color = Color.White
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = SanctuaryBg,
                    border = BorderStroke(1.dp, if (enabled) LiveGreen.copy(alpha = 0.55f) else SanctuaryBorder),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = if (enabled) {
                                AppStrings.privacyStatusEnabled(nepaliLanguage)
                            } else {
                                AppStrings.privacyStatusOff(nepaliLanguage)
                            },
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (enabled) LiveGreen else TextSecondary
                        )
                        Text(
                            text = AppStrings.appVersionLabel(nepaliLanguage, BuildConfig.VERSION_NAME),
                            fontSize = 11.5.sp,
                            color = HamroCyan,
                            fontWeight = FontWeight.Medium
                        )
                        if (enabled) {
                            val syncLine = when {
                                syncState.lastSyncedAtMs != null && syncState.lastChannel == HeartbeatChannel.DIRECT ->
                                    AppStrings.privacyChannelDirect(nepaliLanguage)
                                syncState.lastSyncedAtMs != null && syncState.lastChannel == HeartbeatChannel.PC_RELAY ->
                                    AppStrings.privacyChannelPcRelay(nepaliLanguage)
                                else -> AppStrings.privacySyncPending(nepaliLanguage)
                            }
                            Text(
                                text = syncLine,
                                fontSize = 11.5.sp,
                                color = if (syncState.lastSyncedAtMs != null) LiveGreen else TextSecondary
                            )
                        }
                        Text(
                            text = AppStrings.privacyZeroPiiSummary(nepaliLanguage),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = TextSecondary
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = AppStrings.privacyShareToggle(nepaliLanguage),
                        fontSize = 13.5.sp,
                        color = Color.White,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    )
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggleConsent
                    )
                }

                if (privacy.anonymousDeviceId.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = AppStrings.privacyDeviceIdLabel(nepaliLanguage),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = HamroCyan
                        )
                        Surface(
                            color = SanctuaryBg,
                            border = BorderStroke(1.dp, SanctuaryBorder),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = privacy.anonymousDeviceId,
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = Color(0xFFE2E8F0),
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onCopyDeviceId(privacy.anonymousDeviceId) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ContentCopy,
                                        contentDescription = "Copy",
                                        tint = HamroCyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (enabled) {
                    OutlinedButton(
                        onClick = onSyncNow,
                        enabled = !syncingNow && !deleting,
                        border = BorderStroke(1.dp, HamroCyan.copy(alpha = 0.55f)),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (syncingNow) {
                            CircularProgressIndicator(
                                color = HamroCyan,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(AppStrings.privacySyncingNow(nepaliLanguage), fontSize = 12.5.sp, color = HamroCyan)
                        } else {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                tint = HamroCyan,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(AppStrings.privacySyncNowBtn(nepaliLanguage), fontSize = 12.5.sp, color = HamroCyan)
                        }
                    }
                }

                OutlinedButton(
                    onClick = onDeleteServerLogs,
                    enabled = !deleting && privacy.anonymousDeviceId.isNotBlank(),
                    border = BorderStroke(1.dp, SanctuaryBorder),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (deleting) {
                        CircularProgressIndicator(
                            color = HamroPink,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(AppStrings.privacyDeletingLogs(nepaliLanguage), fontSize = 12.5.sp)
                    } else {
                        Icon(
                            imageVector = Icons.Default.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(AppStrings.privacyDeleteLogsBtn(nepaliLanguage), fontSize = 12.5.sp)
                    }
                }

                if (!statusNote.isNullOrBlank()) {
                    Text(
                        text = statusNote,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = HamroCyan
                    )
                }

                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = AppStrings.closeBtn(nepaliLanguage),
                    color = HamroPink,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    )
}
