package com.eyescroll.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import com.eyescroll.Assistant.Phase
import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * The assistant's face. Lids show whether it is awake, the pupil opens with your voice, and the gaze shows what it is
 * doing: side to side while thinking, up and down while it works through a screen.
 * [level] is read only while drawing, so loudness changes never recompose anything.
 */
@Composable
internal fun Eye(phase: Phase, level: State<Float>, modifier: Modifier = Modifier) {
    val openness by animateFloatAsState(
        when (phase) {
            Phase.OFF -> 0.03f
            Phase.PREPARING, Phase.SLEEPING -> 0.4f
            Phase.READY, Phase.DONE -> 0.78f
            Phase.PROBLEM -> 0.55f
            else -> 1f
        },
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessLow), label = "lids"
    )
    val colors = MaterialTheme.colorScheme
    val iris by animateColorAsState(
        when (phase) {
            Phase.CONFIRMING -> Color(0xFFE5AE1F)
            Phase.PROBLEM -> Color(0xFFE37562)
            Phase.OFF, Phase.SLEEPING, Phase.PREPARING -> Color(0xFF7FA3A0)
            else -> Color(0xFF3FA59E)
        }, label = "iris"
    )
    val voice = animateFloatAsState(if (phase == Phase.LISTENING) level.value else 0f, tween(120), label = "voice")
    val blink = remember { Animatable(1f) }
    val gaze = remember { Animatable(0f) }

    val awake = phase != Phase.OFF && phase != Phase.SLEEPING
    LaunchedEffect(awake) {
        blink.snapTo(1f)
        while (awake) {
            delay(Random.nextLong(2_400, 5_200))
            blink.animateTo(0.05f, tween(80))
            blink.animateTo(1f, tween(140))
        }
    }
    val searching = phase == Phase.THINKING || phase == Phase.WORKING
    LaunchedEffect(searching) {
        if (searching) {
            gaze.animateTo(-1f, tween(300))
            gaze.animateTo(1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse))
        } else gaze.animateTo(0f, spring(stiffness = Spring.StiffnessLow))
    }

    Canvas(modifier) {
        val unit = size.minDimension
        val middle = Offset(size.width / 2, size.height / 2)
        val halfWidth = unit * 0.40f
        val lid = unit * 0.40f * openness * blink.value

        if (voice.value > 0.02f) repeat(3) { ring ->
            drawCircle(
                iris.copy(alpha = 0.20f - ring * 0.055f),
                radius = unit * (0.30f + (ring + 1) * 0.075f * voice.value.coerceAtLeast(0.2f)), center = middle
            )
        }
        // Quadratic curves reach half the height of their control point.
        val shape = Path().apply {
            moveTo(middle.x - halfWidth, middle.y)
            quadraticTo(middle.x, middle.y - lid * 1.5f, middle.x + halfWidth, middle.y)
            quadraticTo(middle.x, middle.y + lid * 1.5f, middle.x - halfWidth, middle.y)
            close()
        }
        drawPath(shape, Color(0xFFFFFBF1))
        clipPath(shape) {
            val travel = gaze.value * unit * 0.11f
            val center = if (phase == Phase.WORKING) middle.copy(y = middle.y + travel * 0.6f) else middle.copy(x = middle.x + travel)
            val radius = unit * 0.205f
            drawCircle(Brush.radialGradient(listOf(iris, iris, Color(0xFF123B38)), center, radius * 1.15f), radius, center)
            drawCircle(Color(0xFF101512), radius * (0.42f + 0.34f * voice.value), center)
            drawCircle(Color.White.copy(alpha = 0.9f), radius * 0.16f, center + Offset(radius * 0.32f, -radius * 0.34f))
        }
        drawPath(shape, colors.onBackground, style = Stroke(unit * 0.028f, cap = StrokeCap.Round))
    }
}
