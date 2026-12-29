// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.common

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import io.github.k8242.threadlog.core.model.WeekReview
import io.github.k8242.threadlog.core.model.label

private val AMBER_LIGHT = Color(0xFF9A5B00)
private val AMBER_DARK = Color(0xFFFFB95C)

@Composable
@ReadOnlyComposable
internal fun reviewChangedColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) AMBER_DARK else AMBER_LIGHT

/** An eye, not a tick, because a tick already means a completed TODO. */
@Composable
internal fun WeekReviewIcon(review: WeekReview, modifier: Modifier = Modifier) {
    Icon(
        imageVector = Icons.Outlined.Visibility,
        contentDescription = review.label(),
        tint = if (review.isCurrent) MaterialTheme.colorScheme.primary else reviewChangedColor(),
        modifier = modifier.size(18.dp),
    )
}
