// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package app.totaldrop.wear.theme

import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.dynamicColorScheme

/**
 * Canonical TotalDrop Aurora dark palette fallback for OLED Wear OS displays (docs/design.md):
 * true black background (`#000000`), flat shadowless surfaces, bright purple Beam Drop mark (`#A68BFF`).
 */
object TotalDropWearColors {
    val BeamDropDark = Color(0xFFA68BFF)
    val BeamDropLight = Color(0xFF6D4AE0)
    val Paper = Color(0xFFF4F2FB)
    val OledBlack = Color(0xFF000000)
    val SurfaceContainer = Color(0xFF171421)
    val SurfaceContainerHigh = Color(0xFF231E33)
    val OutlineHairline = Color(0xFF393252)
    val Danger = Color(0xFFFF6E6E)
    val Success = Color(0xFF7BE0A8)

    val AuroraDarkScheme = ColorScheme(
        primary = BeamDropDark,
        onPrimary = Color(0xFF1C1040),
        primaryContainer = Color(0xFF35246B),
        onPrimaryContainer = Paper,
        secondary = Color(0xFFC8BEEC),
        onSecondary = Color(0xFF211A38),
        secondaryContainer = SurfaceContainerHigh,
        onSecondaryContainer = Paper,
        background = OledBlack,
        onBackground = Paper,
        surfaceContainer = SurfaceContainer,
        surfaceContainerHigh = SurfaceContainerHigh,
        onSurface = Paper,
        onSurfaceVariant = Color(0xFFBDB6D4),
        outline = OutlineHairline,
        outlineVariant = Color(0xFF2A243D),
        error = Danger,
        onError = Color(0xFF3B0808),
    )
}

/**
 * Wear OS Material 3 Expressive theme following system dynamic colors on Wear OS 6+
 * while preserving true-black OLED backgrounds and Aurora dark fallback (ADR 0029).
 */
@Composable
fun TotalDropWearTheme(
    isRtl: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val dynamic = remember(context) { dynamicColorScheme(context) }
    val colorScheme = (dynamic ?: TotalDropWearColors.AuroraDarkScheme).copy(
        background = TotalDropWearColors.OledBlack,
    )
    val direction = if (isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}

/** Returns `true` when Android "Remove animations" / Reduce Motion is enabled. */
@Composable
fun isReduceMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

private const val BEAM_DROP_UPPER_HALF_PATH =
    "M56.00 13.00L77.39 34.39L28.12 83.66A35.00 35.00 0 0 1 31.25 37.75Z"
private const val BEAM_DROP_LOWER_HALF_PATH =
    "M83.88 41.34A35.00 35.00 0 0 1 34.84 90.38Z"
private const val BEAM_PULSE_MAX_OFFSET = 2.0f
private val BEAM_PULSE_EASE = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
private val BEAM_PULSE_SPEC = infiniteRepeatable<Float>(
    animation = keyframes {
        durationMillis = 2400
        0f at 0 using BEAM_PULSE_EASE
        BEAM_PULSE_MAX_OFFSET at 800 using BEAM_PULSE_EASE
        0f at 1600 using LinearEasing
        0f at 2400
    },
    repeatMode = RepeatMode.Restart,
)

/**
 * Canonical flat unmirrored Beam Drop mark (ADR 0030 geometry, Wear OS OLED Aurora palette):
 * - 112-unit canvas, upright geometric droplet bisected by a 45-degree negative-space beam.
 * - Color `#A68BFF` on dark watch surfaces; single flat fill, zero shadows/gradients/rings.
 * - Never mirrored in RTL locales (`ar`, `fa`, `he`, `ur`).
 * - Active transfer motion ("Beam Pulse"): 2.4 s loop (`0.8 s` open to `2.0` units diagonally
 *   across the beam with `cubic-bezier(0.65,0,0.35,1)`, `0.8 s` close, `0.8 s` rest);
 *   strictly stationary when `isTransferring == false`, `isAmbient == true`, or Reduce Motion
 *   is enabled. The droplet never rotates.
 */
@Composable
fun BeamDropMark(
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    isTransferring: Boolean = false,
    isAmbient: Boolean = false,
    accessibilityLabel: String? = null,
) {
    val reduceMotion = isReduceMotionEnabled()
    val shouldAnimate = isTransferring && !isAmbient && !reduceMotion
    val beamOffsetState = if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "beam_pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 0f,
            animationSpec = BEAM_PULSE_SPEC,
            label = "beam_pulse_offset",
        )
    } else {
        null
    }

    val upperPath = remember { PathParser().parsePathString(BEAM_DROP_UPPER_HALF_PATH).toPath() }
    val lowerPath = remember { PathParser().parsePathString(BEAM_DROP_LOWER_HALF_PATH).toPath() }
    val fillColor = if (isAmbient) Color(0xFFB5B5B5) else TotalDropWearColors.BeamDropDark
    val semanticsModifier = if (accessibilityLabel != null) {
        modifier.semantics { contentDescription = accessibilityLabel }
    } else {
        modifier
    }

    // Force LTR layout direction so the 45-degree transfer beam never mirrors in RTL.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(modifier = semanticsModifier.size(size)) {
            val side = this.size.minDimension
            val scale = side / 112f
            val dx = (this.size.width - side) / 2f
            val dy = (this.size.height - side) / 2f
            val beamOffset = beamOffsetState?.value ?: 0f
            withTransform({
                translate(left = dx, top = dy)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
                translate(left = -beamOffset, top = -beamOffset)
            }) {
                drawPath(path = upperPath, color = fillColor)
            }
            withTransform({
                translate(left = dx, top = dy)
                scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
                translate(left = beamOffset, top = beamOffset)
            }) {
                drawPath(path = lowerPath, color = fillColor)
            }
        }
    }
}
