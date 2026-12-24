package com.parthmule.transcriber.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable

/**
 * Adds the camera cutout, which covers the side of the screen in landscape and which the Material
 * defaults leave out.
 */
@Composable
internal fun WindowInsets.withSideCutout(): WindowInsets =
    union(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
