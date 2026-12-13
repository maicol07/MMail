package it.maicol07.mmail.ui.components

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt

/**
 * Material 3 Expressive shared-axis horizontal transition.
 *
 * Forward navigation enters with [MotionScheme.fastSpatialSpec] while exit uses critically-damped
 * [MotionScheme.fastEffectsSpec] so the outgoing screen clears promptly without a lingering bounce
 * tail. Backward (pop) navigation uses critically-damped specs so [androidx.navigation3.ui.NavDisplay]
 * removes the outgoing top scene as soon as the destination is visible.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun expressiveSharedAxisX(
    motionScheme: MotionScheme,
    layoutDirection: LayoutDirection,
    forward: Boolean,
    slideFraction: Float = 0.2f,
    targetContentZIndex: Float = 0f,
): ContentTransform {
    val ltr = if (layoutDirection == LayoutDirection.Rtl) -1 else 1
    val enterSpatial = if (forward) motionScheme.fastSpatialSpec<IntOffset>() else motionScheme.defaultEffectsSpec<IntOffset>()
    val exitSpatial = motionScheme.fastEffectsSpec<IntOffset>()
    val enterEffects = if (forward) motionScheme.defaultEffectsSpec<Float>() else motionScheme.fastEffectsSpec<Float>()
    val exitEffects = motionScheme.fastEffectsSpec<Float>()
    val enterOffset = if (forward) slideFraction else -slideFraction * 0.5f
    val exitOffset = if (forward) -slideFraction * 0.5f else slideFraction
    return ContentTransform(
        targetContentEnter = slideInHorizontally(enterSpatial) { (it * enterOffset * ltr).roundToInt() } + fadeIn(enterEffects),
        initialContentExit = slideOutHorizontally(exitSpatial) { (it * exitOffset * ltr).roundToInt() } + fadeOut(exitEffects),
        targetContentZIndex = targetContentZIndex,
    )
}

/**
 * Material 3 Expressive predictive-back transition: scales and shifts the outgoing screen away
 * from the swipe edge while revealing the previous screen underneath.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun expressivePredictivePop(
    motionScheme: MotionScheme,
    swipeEdge: Int,
): ContentTransform {
    val fromRightEdge = swipeEdge == 1
    val enterScale = motionScheme.defaultEffectsSpec<Float>()
    val exitOffset = motionScheme.fastEffectsSpec<IntOffset>()
    val exitScale = motionScheme.fastEffectsSpec<Float>()
    val enterEffects = motionScheme.fastEffectsSpec<Float>()
    val exitEffects = motionScheme.fastEffectsSpec<Float>()
    val exitDirection = if (fromRightEdge) -1 else 1
    val pivotX = if (fromRightEdge) 0.15f else 0.85f
    return (scaleIn(enterScale, initialScale = 0.95f) + fadeIn(enterEffects))
        .togetherWith(
            scaleOut(exitScale, targetScale = 0.9f, transformOrigin = TransformOrigin(pivotX, 0.5f)) +
                slideOutHorizontally(exitOffset) { (it * 0.12f * exitDirection).roundToInt() } +
                fadeOut(exitEffects),
        )
}

/** Material 3 Expressive fade-through for peer content changes such as two-pane message selection. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun expressiveFadeThrough(
    motionScheme: MotionScheme,
    targetContentZIndex: Float = 0f,
): ContentTransform = ContentTransform(
    targetContentEnter = scaleIn(motionScheme.defaultEffectsSpec(), initialScale = 0.97f) + fadeIn(motionScheme.defaultEffectsSpec()),
    initialContentExit = fadeOut(motionScheme.fastEffectsSpec()),
    targetContentZIndex = targetContentZIndex,
)

/** Material 3 Expressive step transition for inline wizards and dialogs with spring size animation. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun AnimatedContentTransitionScope<*>.expressiveStepTransition(
    motionScheme: MotionScheme,
    layoutDirection: LayoutDirection,
    forward: Boolean,
): ContentTransform = expressiveSharedAxisX(motionScheme, layoutDirection, forward, slideFraction = 0.25f)
    .using(SizeTransform(clip = false) { _, _ -> motionScheme.fastSpatialSpec<IntSize>() })

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SharedTransitionScope.mailSharedBounds(key: Any, visibilityScope: AnimatedVisibilityScope?): Modifier {
    if (visibilityScope == null) return Modifier
    val boundsSpec = MaterialTheme.motionScheme.fastSpatialSpec<Rect>()
    val fadeSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    return Modifier.sharedBounds(
        sharedContentState = rememberSharedContentState(key),
        animatedVisibilityScope = visibilityScope,
        boundsTransform = { _, _ -> boundsSpec },
        enter = fadeIn(fadeSpec), exit = fadeOut(fadeSpec),
    )
}
