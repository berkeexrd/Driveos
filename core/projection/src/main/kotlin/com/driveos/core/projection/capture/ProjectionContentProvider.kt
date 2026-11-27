package com.driveos.core.projection.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.DriveText
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.projection.R

/**
 * Provides the Compose UI tree rendered into the B1 `VirtualDisplay` `Presentation`.
 *
 * `:app` binds its `DashboardRoute` implementation via Hilt (`@Binds @Singleton`) so the projected
 * head unit renders the live DriveOS adaptive dashboard sized to the sink's dp geometry. When no
 * app-level binding is present (e.g. standalone library tests), [DefaultProjectionContentProvider]
 * is used as a clean fallback.
 */
fun interface ProjectionContentProvider {
    @Composable
    fun Content(widthDp: Int, heightDp: Int)
}

/** Fallback composable rendered on the B1 virtual display when `:app` has not bound `DashboardRoute`. */
object DefaultProjectionContentProvider : ProjectionContentProvider {
    @Composable
    override fun Content(widthDp: Int, heightDp: Int) {
        DriveTheme {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(DriveTheme.colors.mapBackground),
                contentAlignment = Alignment.Center,
            ) {
                GlassPanel(modifier = Modifier.padding(24.dp)) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        AccentDot(size = 10.dp)
                        DriveText(
                            text = stringResource(R.string.projection_default_active_title),
                            style = DriveTheme.typography.title,
                        )
                        DriveText(
                            text = stringResource(R.string.projection_default_virtual_display, widthDp, heightDp),
                            style = DriveTheme.typography.label,
                            color = DriveTheme.colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}
