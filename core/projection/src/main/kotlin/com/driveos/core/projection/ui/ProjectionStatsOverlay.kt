package com.driveos.core.projection.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.component.AccentDot
import com.driveos.core.designsystem.component.DriveText
import com.driveos.core.designsystem.component.HairlineDivider
import com.driveos.core.designsystem.glass.GlassPanel
import com.driveos.core.designsystem.theme.DriveTheme
import com.driveos.core.model.ProjectionConfig
import com.driveos.core.model.ProjectionStats
import com.driveos.core.projection.abr.LatencyEstimate
import java.util.Locale

/** Compact frosted-glass telemetry overlay for Mode B source & receiver screens. */
@Composable
fun ProjectionStatsOverlay(
    stats: ProjectionStats,
    config: ProjectionConfig?,
    latencyEstimate: LatencyEstimate?,
    modifier: Modifier = Modifier,
    latencyLabel: String = "Encode",
) {
    val c = DriveTheme.colors
    val t = DriveTheme.typography
    GlassPanel(modifier = modifier) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val withinBudget = latencyEstimate?.withinTarget ?: true
                    AccentDot(color = if (withinBudget) c.success else c.warning)
                    DriveText(
                        text = config?.let { "${it.width}×${it.height} · ${it.codec.name}" } ?: "Projection Telemetry",
                        style = t.labelLarge,
                    )
                }
                DriveText(
                    text = String.format(Locale.ROOT, "%.1f fps", stats.fps),
                    style = t.labelLarge,
                    color = c.accent,
                )
            }

            HairlineDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                StatMetric("Bitrate", String.format(Locale.ROOT, "%.1f Mbps", stats.bitrateBps / 1_000_000f))
                StatMetric(latencyLabel, String.format(Locale.ROOT, "%.1f ms", stats.encodeLatencyMs))
                StatMetric(
                    "RTT",
                    stats.rttMs?.let { String.format(Locale.ROOT, "%.1f ms", it) } ?: "—",
                )
                StatMetric("Dropped", stats.droppedFrames.toString())
            }

            if (latencyEstimate != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DriveText(
                        text = String.format(
                            Locale.ROOT,
                            "Est. glass-to-glass: %.0f ms (target < %.0f ms)",
                            latencyEstimate.totalMs,
                            latencyEstimate.targetMs,
                        ),
                        style = t.labelSmall,
                        color = if (latencyEstimate.withinTarget) c.textSecondary else c.warning,
                    )
                    if (stats.skippedStaticFrames > 0L) {
                        DriveText(
                            text = "Static skip: ${stats.skippedStaticFrames}",
                            style = t.labelSmall,
                            color = c.textMuted,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        DriveText(value, style = DriveTheme.typography.labelLarge, color = DriveTheme.colors.textPrimary)
        DriveText(label, style = DriveTheme.typography.labelSmall, color = DriveTheme.colors.textMuted)
    }
}
