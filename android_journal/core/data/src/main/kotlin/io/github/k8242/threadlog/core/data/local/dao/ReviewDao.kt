// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.github.k8242.threadlog.core.data.local.entity.NoteReviewEntity
import io.github.k8242.threadlog.core.data.local.entity.WeekReviewEntity

@Dao
interface ReviewDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putNoteReview(review: NoteReviewEntity)

    @Query("SELECT * FROM note_reviews WHERE entry_id IN (:entryIds)")
    suspend fun getNoteReviews(entryIds: List<String>): List<NoteReviewEntity>

    @Query("SELECT * FROM note_reviews ORDER BY entry_id")
    suspend fun getAllNoteReviews(): List<NoteReviewEntity>

    @Query(
        """
        UPDATE note_reviews SET current_fingerprint = :fingerprint
        WHERE entry_id = :entryId AND current_fingerprint <> :fingerprint
        """,
    )
    suspend fun updateCurrentFingerprint(entryId: String, fingerprint: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putWeekReview(review: WeekReviewEntity)

    @Query("SELECT * FROM week_reviews WHERE week_start = :weekStart LIMIT 1")
    suspend fun getWeekReview(weekStart: String): WeekReviewEntity?

    @Query("SELECT * FROM week_reviews ORDER BY week_start")
    suspend fun getAllWeekReviews(): List<WeekReviewEntity>
}
