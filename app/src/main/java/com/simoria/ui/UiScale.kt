package com.simoria.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

/** Slightly smaller UI scale for the whole app (HUD + menu). */
const val UI_SCALE = 0.88f

/** Scales all dp/sp sizes in [content] uniformly while honoring font scale. */
@Composable
fun ScaledUi(content: @Composable () -> Unit) {
    val base = LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides Density(base.density * UI_SCALE, base.fontScale),
        content = content
    )
}
