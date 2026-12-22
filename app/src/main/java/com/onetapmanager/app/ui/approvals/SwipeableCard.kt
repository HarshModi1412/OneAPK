package com.onetapmanager.app.ui.approvals

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SwipeResult { LEFT, RIGHT, NONE }

@Composable
fun SwipeableCard(
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (swipeProgress: Float) -> Unit
) {
    val scope = rememberCoroutineScope()
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp.value
    val threshold = screenWidth * 0.35f

    val offsetX = remember { Animatable(0f) }

    val progress = (offsetX.value / threshold).coerceIn(-1f, 1f)
    val rotation = progress * 12f
    val cardAlpha = 1f - (abs(progress) * 0.15f)

    Box(
        modifier = modifier
            .offset { IntOffset(offsetX.value.roundToInt(), 0) }
            .rotate(rotation)
            .alpha(cardAlpha)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        scope.launch {
                            when {
                                offsetX.value > threshold -> {
                                    offsetX.animateTo(
                                        screenWidth * 1.5f,
                                        animationSpec = tween(250)
                                    )
                                    onSwipeRight()
                                }
                                offsetX.value < -threshold -> {
                                    offsetX.animateTo(
                                        -screenWidth * 1.5f,
                                        animationSpec = tween(250)
                                    )
                                    onSwipeLeft()
                                }
                                else -> {
                                    offsetX.animateTo(0f, animationSpec = tween(300))
                                }
                            }
                        }
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        scope.launch {
                            offsetX.snapTo(offsetX.value + dragAmount)
                        }
                    }
                )
            }
    ) {
        content(progress)
    }
}
