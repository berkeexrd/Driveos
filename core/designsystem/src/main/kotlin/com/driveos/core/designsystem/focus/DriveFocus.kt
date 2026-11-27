package com.driveos.core.designsystem.focus

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.driveos.core.designsystem.theme.LocalDriveColors
import com.driveos.core.designsystem.theme.LocalDriveDimens

/**
 * High-visibility focus ring (ADR-019): a 3dp accent ring plus a 2dp dark outer halo, drawn *outside* the
 * element so it reads on any background (map, glass, accent fills). Observes the focus state of the focus
 * target that follows it in the modifier chain (e.g. `clickable`, `focusable`, a text field).
 */
fun Modifier.driveFocusRing(shape: Shape = RoundedCornerShape(18.dp)): Modifier = this then FocusRingElement(shape)

/**
 * The shared interactive-element modifier: focus ring + focus target, and — when [onClick] is given — a
 * clickable (touch, D-pad center / Enter, rotary select via `VehicleInputAction.Select` → Enter) with optional
 * [onLongClick]. Every interactive DriveOS element uses this so rotary/D-pad users always see where focus is.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.driveFocusable(
    shape: Shape = RoundedCornerShape(18.dp),
    enabled: Boolean = true,
    role: Role? = Role.Button,
    onClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
): Modifier = composed {
    val interaction = remember { MutableInteractionSource() }
    val ring = this.driveFocusRing(shape)
    if (onClick != null) {
        ring.combinedClickable(
            interactionSource = interaction,
            indication = androidx.compose.foundation.LocalIndication.current,
            enabled = enabled,
            role = role,
            onClickLabel = onClickLabel,
            onLongClick = onLongClick,
            onClick = onClick,
        )
    } else {
        ring.focusable(enabled = enabled, interactionSource = interaction)
    }
}

private data class FocusRingElement(val shape: Shape) : ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(shape)
    override fun update(node: FocusRingNode) {
        node.shape = shape
        node.invalidateDraw()
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "driveFocusRing"
        properties["shape"] = shape
    }
}

private class FocusRingNode(var shape: Shape) :
    Modifier.Node(), DrawModifierNode, FocusEventModifierNode, CompositionLocalConsumerModifierNode {
    private var focused = false

    override fun onFocusEvent(focusState: FocusState) {
        val now = focusState.isFocused
        if (now != focused) {
            focused = now
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused) return
        val colors = currentValueOf(LocalDriveColors)
        val dimens = currentValueOf(LocalDriveDimens)
        val ring = dimens.focusRingWidth.toPx()
        val halo = dimens.focusHaloWidth.toPx()
        // Halo (outer, dark) then ring (accent), both outside the element bounds.
        val haloInset = ring + halo / 2f + 1.dp.toPx()
        val ringInset = ring / 2f + 1.dp.toPx()
        drawRing(haloInset, halo + 1f, colors.focusHalo)
        drawRing(ringInset, ring, colors.focusRing)
    }

    private fun ContentDrawScope.drawRing(outset: Float, width: Float, color: androidx.compose.ui.graphics.Color) {
        val grown = Size(size.width + outset * 2, size.height + outset * 2)
        val outline: Outline = shape.createOutline(grown, layoutDirection, this)
        translate(-outset, -outset) {
            drawOutline(outline, color = color, style = Stroke(width))
        }
    }
}
