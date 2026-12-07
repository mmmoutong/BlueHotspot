package io.github.mouse233.bluehotspot.server.ui.navigation

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.IntOffset
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.scene.Scene

internal typealias ServerTransitionSpec =
    AnimatedContentTransitionScope<Scene<NavKey>>.() -> ContentTransform

internal typealias ServerPredictiveBackTransitionSpec =
    AnimatedContentTransitionScope<Scene<NavKey>>.(Int) -> ContentTransform

/**
 * Shared horizontal-axis transitions for every destination in the server module.
 *
 * All timing and easing come from the theme's [MotionScheme]; only the spatial relationship
 * between two destinations is defined here. New pages can reuse [forward], [backward] and
 * [predictiveBack] without inventing another animation.
 */
@Immutable
internal class ServerNavigationTransitions(
    motionScheme: MotionScheme,
) {
    private val spatialSpec: FiniteAnimationSpec<IntOffset> =
        motionScheme.defaultSpatialSpec()
    private val effectsSpec: FiniteAnimationSpec<Float> =
        motionScheme.defaultEffectsSpec()

    val forward: ServerTransitionSpec = {
        sharedAxis(forward = true)
    }

    val backward: ServerTransitionSpec = {
        sharedAxis(forward = false)
    }

    val predictiveBack: ServerPredictiveBackTransitionSpec = { _ ->
        sharedAxis(forward = false)
    }

    private fun AnimatedContentTransitionScope<Scene<NavKey>>.sharedAxis(
        forward: Boolean,
    ): ContentTransform {
        val direction = if (forward) 1 else -1
        return (
            slideInHorizontally(
                animationSpec = spatialSpec,
                initialOffsetX = { direction * (it * SlideFraction).toInt() },
            ) + fadeIn(animationSpec = effectsSpec)
        ) togetherWith (
            slideOutHorizontally(
                animationSpec = spatialSpec,
                targetOffsetX = { -direction * (it * SlideFraction).toInt() },
            ) + fadeOut(animationSpec = effectsSpec)
        )
    }

    private companion object {
        const val SlideFraction = 0.2f
    }
}

@Composable
internal fun rememberServerNavigationTransitions(): ServerNavigationTransitions {
    val motionScheme = MaterialTheme.motionScheme
    return remember(motionScheme) { ServerNavigationTransitions(motionScheme) }
}
