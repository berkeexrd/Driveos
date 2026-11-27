package com.driveos.app.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
@Composable
internal fun PermissionOnboardingSheet(
    locationGranted: Boolean,
    notificationAccessGranted: Boolean,
    onRequestLocation: () -> Unit,
    onRequestNotifications: () -> Unit,
    onOpenNotificationListener: () -> Unit,
    onContinue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val surface = Color(0xEC14171C)
    val border = Color(0x1FFFFFFF)
    val accent = Color(0xFF4C8DFF)
    val primary = Color(0xFFF4F6F8)
    val secondary = Color(0xFFC3CAD3)
    val muted = Color(0xFF8E97A3)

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
            verticalArrangement = Arrangement.spacedBy(14.dp),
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

            PermissionRow(
                title = stringResource(R.string.onboarding_notif_title),
                detail = stringResource(R.string.onboarding_notif_detail),
                actionLabel = stringResource(R.string.onboarding_action_allow),
                enabled = true,
                accent = accent,
                primary = primary,
                muted = muted,
                onClick = onRequestNotifications,
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onContinue,
                    modifier = Modifier.heightIn(min = 56.dp),
                ) {
                    Text(text = stringResource(R.string.onboarding_skip), color = secondary, fontSize = 15.sp)
                }
                Button(
                    onClick = onContinue,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = Color.White),
                    modifier = Modifier.heightIn(min = 56.dp),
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
