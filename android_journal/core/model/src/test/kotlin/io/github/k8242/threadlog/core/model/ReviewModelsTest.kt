// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.model

import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import org.junit.Test

class ReviewModelsTest {

    private val zone = ZoneId.of("America/Los_Angeles")
    private val markedAtMs = 1_798_423_320_000L // 2026-12-27T18:02:00-08:00

    @Test
    fun `note label says when it was reviewed or why the mark is off`() {
        val labels = listOf(null, *NoteReviewChange.entries.toTypedArray())
            .map { NoteReview(markedAtMs, it).label(zone) }

        assertThat(labels).containsExactly(
            "Reviewed Dec 27, 2026, 6:02 PM",
            "Edited since last marked on Dec 27, 2026, 6:02 PM",
            "TODO completed since last marked on Dec 27, 2026, 6:02 PM",
            "TODO reopened since last marked on Dec 27, 2026, 6:02 PM",
        ).inOrder()
    }

    @Test
    fun `week label counts each kind of change`() {
        fun label(vararg kinds: WeekReviewChangeKind) =
            WeekReview(markedAtMs, kinds.map { WeekReviewChange("id", it, "") }).label(zone)

        val added = WeekReviewChangeKind.ADDED
        val changed = WeekReviewChangeKind.CHANGED
        val removed = WeekReviewChangeKind.REMOVED
        assertThat(label()).isEqualTo("Reviewed Dec 27, 2026, 6:02 PM")
        assertThat(label(added)).isEqualTo("1 note added since last marked on Dec 27, 2026, 6:02 PM")
        assertThat(label(added, changed, changed))
            .isEqualTo("2 notes changed and 1 added since last marked on Dec 27, 2026, 6:02 PM")
        assertThat(label(removed, added, changed))
            .isEqualTo("1 note changed, 1 added and 1 removed since last marked on Dec 27, 2026, 6:02 PM")
    }
}
