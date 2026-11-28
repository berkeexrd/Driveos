package com.driveos.app.onboarding

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.driveos.app.R

/**
 * First-run privacy disclosure & runtime permission rationale overlay (COMPLIANCE §4 & §5).
 *
 * Non-blocking: always provides a "Skip for now" action so the dashboard remains immediately accessible
 * even if the driver declines optional permissions. Never shown while MOVING.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PermissionOnboardingSheet(
    locationGranted: Boolean,
    notificationsGranted: Boolean,
    extrasGranted: Boolean,
    notificationAccessGranted: Boolean,
    onRequestAllRuntime: () -> Unit,
    onRequestLocation: () -> Unit,
    onRequestNotifications: () -> Unit,
    onRequestExtras: () -> Unit,
    onOpenNotificationListener: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surface = Color(0xEC14171C)
    val border = Color(0x1FFFFFFF)
    val accent = Color(0xFF4C8DFF)
    val warning = Color(0xFFFFB020)
    val primary = Color(0xFFF4F6F8)
    val secondary = Color(0xFFC3CAD3)
    val muted = Color(0xFF8E97A3)
    val hasMissingRuntime = !locationGranted || !notificationsGranted || !extrasGranted

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xA60C0F13))
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(surface)
                .border(1.dp, border, RoundedCornerShape(24.dp))
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.onboarding_welcome_title),
                color = primary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(R.string.onboarding_privacy_body),
                color = secondary,
                fontSize = 14.sp,
                lineHeight = 20.sp,
            )

            if (hasMissingRuntime) {
                Button(
                    onClick = onRequestAllRuntime,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_action_grant_all),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            PermissionRow(
                title = stringResource(R.string.onboarding_location_title),
                detail = if (locationGranted) {
                    stringResource(R.string.onboarding_location_granted_detail)
                } else {
                    stringResource(R.string.onboarding_location_pending_detail)
                },
                actionLabel = if (locationGranted) {
                    stringResource(R.string.onboarding_action_granted)
                } else {
                    stringResource(R.string.onboarding_action_allow)
                },
                enabled = !locationGranted,
                accent = accent,
                primary = primary,
                muted = muted,
                onClick = onRequestLocation,
            )

            PermissionRow(
                title = stringResource(R.string.onboarding_notif_title),
                detail = if (notificationsGranted) {
                    stringResource(R.string.onboarding_notif_granted_detail)
                } else {
                    stringResource(R.string.onboarding_notif_detail)
                },
                actionLabel = if (notificationsGranted) {
                    stringResource(R.string.onboarding_action_granted)
                } else {
                    stringResource(R.string.onboarding_action_allow)
                },
                enabled = !notificationsGranted,
                accent = accent,
                primary = primary,
                muted = muted,
                onClick = onRequestNotifications,
            )

            PermissionRow(
                title = stringResource(R.string.onboarding_extras_title),
                detail = if (extrasGranted) {
                    stringResource(R.string.onboarding_extras_granted_detail)
                } else {
                    stringResource(R.string.onboarding_extras_pending_detail)
                },
                actionLabel = if (extrasGranted) {
                    stringResource(R.string.onboarding_action_granted)
                } else {
                    stringResource(R.string.onboarding_action_allow)
                },
                enabled = !extrasGranted,
                accent = accent,
                primary = primary,
                muted = muted,
                onClick = onRequestExtras,
            )

            PermissionRow(
                title = stringResource(R.string.onboarding_media_title),
                detail = if (notificationAccessGranted) {
                    stringResource(R.string.onboarding_media_granted_detail)
                } else {
                    stringResource(R.string.onboarding_media_pending_detail)
                },
                actionLabel = if (notificationAccessGranted) {
                    stringResource(R.string.onboarding_action_enabled)
                } else {
                    stringResource(R.string.onboarding_action_settings)
                },
                enabled = !notificationAccessGranted,
                accent = accent,
                primary = primary,
                muted = muted,
                onClick = onOpenNotificationListener,
            )

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notificationAccessGranted) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0x1FFFB020))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_restricted_hint),
                        color = warning,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onOpenAppSettings,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 42.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.onboarding_action_app_info),
                                color = primary,
                                fontSize = 13.sp,
                            )
                        }
                        OutlinedButton(
                            onClick = onOpenNotificationListener,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 42.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.onboarding_action_settings),
                                color = accent,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onContinue,
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(text = stringResource(R.string.onboarding_skip), color = secondary, fontSize = 15.sp)
                }
                Button(
                    onClick = onContinue,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                    modifier = Modifier.heightIn(min = 52.dp),
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_open_dashboard),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    title: String,
    detail: String,
    actionLabel: String,
    enabled: Boolean,
    accent: Color,
    primary: Color,
    muted: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0x14FFFFFF))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(text = title, color = primary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(text = detail, color = muted, fontSize = 13.sp, lineHeight = 18.sp)
        }
        OutlinedButton(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(text = actionLabel, color = if (enabled) accent else muted, fontSize = 14.sp)
        }
    }
}
