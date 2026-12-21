package com.shieldhero.app.ui.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.CornerRounding
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.star
import androidx.graphics.shapes.toPath

/**
 * Organic badge built with graphics-shapes: a scalloped 12-point "cookie" when [active], morphing
 * (spring-animated) into a soft hexagon when paused. Slowly rotates while active.
 */
@Composable
fun MorphBadge(
    active: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 96.dp,
    icon: ImageVector = Icons.Rounded.Shield,
    iconTint: Color = Color.White,
) {
    val morph = remember {
        val scallop = RoundedPolygon.star(numVerticesPerRadius = 12, innerRadius = 0.82f, rounding = CornerRounding(0.18f), innerRounding = CornerRounding(0.18f))
        val hexagon = RoundedPolygon(numVertices = 6, rounding = CornerRounding(0.32f))
        Morph(hexagon, scallop)
    }
    val progress by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow),
        label = "badgeMorph",
    )
    // The slow spin only runs while the screen is visible; in the background it costs nothing.
    val angle = if (active && com.shieldhero.app.ui.common.rememberScreenVisible()) {
        val spin = rememberInfiniteTransition(label = "badgeSpin")
        spin.animateFloat(0f, 360f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "angle").value
    } else 0f
    val androidPath = remember { android.graphics.Path() }

    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            androidPath.reset()
            morph.toPath(progress, androidPath)
            val path = androidPath.asComposePath()
            val r = this.size.minDimension / 2f
            translate(this.size.width / 2f, this.size.height / 2f) {
                rotate(if (active) angle else 0f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                    scale(r, r, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                        drawPath(path, color)
                    }
                }
            }
        }
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(size * 0.42f))
    }
}
