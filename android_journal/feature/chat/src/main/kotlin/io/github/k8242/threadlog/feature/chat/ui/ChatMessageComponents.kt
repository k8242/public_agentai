// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddReaction
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Highlight
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import io.github.k8242.threadlog.core.model.Attachment
import io.github.k8242.threadlog.core.model.Bookmark
import io.github.k8242.threadlog.core.model.EntryTag
import io.github.k8242.threadlog.core.model.EntryWithDetails
import io.github.k8242.threadlog.core.model.ReplyPreview
import io.github.k8242.threadlog.core.model.Tag
import io.github.k8242.threadlog.core.model.TagColorPreset
import io.github.k8242.threadlog.core.model.TagRootCategory
import io.github.k8242.threadlog.core.model.TaskPriority
import io.github.k8242.threadlog.core.model.label
import io.github.k8242.threadlog.core.model.parser.DateDividerMeta
import io.github.k8242.threadlog.core.model.parser.ParsedMessage
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private val PRIORITY_HIGH_LIGHT = Color(0xFFEF6C00)
private val PRIORITY_HIGH_DARK = Color(0xFFFFA726)
private val PRIORITY_MEDIUM_LIGHT = Color(0xFF1565C0)
private val PRIORITY_MEDIUM_DARK = Color(0xFF64B5F6)
private val PRIORITY_LOW_LIGHT = Color(0xFF29B6F6)
private val PRIORITY_LOW_DARK = Color(0xFF81D4FA)
private val HIGHLIGHT_FILL_LIGHT = Color(0xFFFFF8D6)
private val HIGHLIGHT_FILL_DARK = Color(0xFF3D3518)

@Composable
internal fun taskPriorityColor(priority: TaskPriority): Color {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when (priority) {
        TaskPriority.HIGH -> if (isDark) PRIORITY_HIGH_DARK else PRIORITY_HIGH_LIGHT
        TaskPriority.MEDIUM -> if (isDark) PRIORITY_MEDIUM_DARK else PRIORITY_MEDIUM_LIGHT
        TaskPriority.LOW -> if (isDark) PRIORITY_LOW_DARK else PRIORITY_LOW_LIGHT
        TaskPriority.NONE -> MaterialTheme.colorScheme.outlineVariant
    }
}

internal fun taskPriorityBorderWidth(priority: TaskPriority): Dp = when (priority) {
    TaskPriority.HIGH -> 1.5.dp
    TaskPriority.MEDIUM -> 1.5.dp
    TaskPriority.LOW -> 1.25.dp
    TaskPriority.NONE -> 0.75.dp
}

internal fun taskPriorityShortLabel(priority: TaskPriority): String = when (priority) {
    TaskPriority.HIGH -> "HIGH"
    TaskPriority.MEDIUM -> "MED"
    TaskPriority.LOW -> "LOW"
    TaskPriority.NONE -> "None"
}

/**
 * Fixed-height placeholder bubble rendered when Paging 3 holds an unloaded placeholder slot,
 * preventing 0px viewport collapse and scroll anchor drift.
 */
@Composable
fun MessageBubblePlaceholder(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 4.dp,
                bottomStart = 16.dp,
                bottomEnd = 16.dp,
            ),
            border = BorderStroke(
                width = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
            ),
            modifier = Modifier
                .fillMaxWidth(0.80f)
                .height(72.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.35f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f)),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.60f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.4f)),
                )
            }
        }
    }
}

/**
 * 4-tier hierarchical date dividers (Year / Month / Week / Day) rendered above a message when
 * any tier transitions relative to its older neighbor.
 */
@Composable
fun ChatDateDividers(
    meta: DateDividerMeta,
    visibility: DividerVisibility,
    modifier: Modifier = Modifier,
) {
    if (!visibility.hasAny) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (visibility.showYear) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HorizontalDivider(modifier = Modifier.weight(1f))
                Text(
                    text = meta.yearLabel,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
                HorizontalDivider(modifier = Modifier.weight(1f))
            }
        }

        if (visibility.showMonth) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(16.dp),
            ) {
                Text(
                    text = meta.monthLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                )
            }
        }

        if (visibility.showWeek) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
            ) {
                Text(
                    text = meta.weekLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp),
                )
            }
        }

        if (visibility.showDay) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = meta.dayLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * Floating translucent period indicator pinned at the top of the chat feed showing the currently
 * visible message's `monthLabel · weekLabel`.
 */
@Composable
fun StickyPeriodPill(
    monthLabel: String,
    weekLabel: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.92f),
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
        shape = RoundedCornerShape(20.dp),
    ) {
        Text(
            text = "$monthLabel \u00B7 $weekLabel",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun MessageBubbleItem(
    entryWithDetails: EntryWithDetails,
    parsedMessage: ParsedMessage,
    dateMeta: DateDividerMeta,
    editedLabel: String?,
    tagDisplayLabels: Map<String, String>,
    showHiddenAutoTags: Boolean,
    resolveAttachmentPath: (String) -> String,
    onReply: () -> Unit,
    onEdit: () -> Unit,
    onManageTags: () -> Unit,
    onToggleTask: () -> Unit,
    onToggleTaskDone: () -> Unit,
    onToggleReaction: (emoji: String) -> Unit,
    onDelete: () -> Unit,
    onToggleBookmarkCollapsed: (bookmarkId: String, currentlyCollapsed: Boolean) -> Unit,
    onPromoteAutoTag: (tagId: String) -> Unit,
    onRejectAutoTag: (tagId: String) -> Unit,
    onImageClick: (String) -> Unit,
    onTagClick: (TagChipTarget) -> Unit,
    modifier: Modifier = Modifier,
    isJumpHighlighted: Boolean = false,
    recentTags: List<Tag> = emptyList(),
    onToggleEntryTag: (tagId: String, currentlyAttached: Boolean) -> Unit = { _, _ -> },
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onEnterSelectionMode: () -> Unit = {},
    onToggleSelection: () -> Unit = {},
    onSetTaskPriority: (TaskPriority) -> Unit = {},
    onToggleHighlight: () -> Unit = {},
    onToggleReviewed: () -> Unit = {},
    onToggleArchive: () -> Unit = {},
    onOpenDetails: () -> Unit = {},
    onReplyPreviewClick: (String) -> Unit = {},
) {
    val density = LocalDensity.current
    val maxDragPx = remember(density) { with(density) { 64.dp.toPx() } }
    val triggerDragPx = remember(density) { with(density) { 44.dp.toPx() } }

    var dragOffsetPx by remember(entryWithDetails.entry.id, isSelectionMode) { mutableFloatStateOf(0f) }
    var triggeredReplyOnDrag by remember(entryWithDetails.entry.id, isSelectionMode) { mutableStateOf(false) }
    val animatedOffsetPx by animateFloatAsState(targetValue = dragOffsetPx, label = "swipeReplyOffset")
    var menuExpanded by remember { mutableStateOf(false) }
    var menuAnchorPx by remember(entryWithDetails.entry.id) { mutableStateOf<Offset?>(null) }
    var lastPrimaryPressPx by remember(entryWithDetails.entry.id) { mutableStateOf<Offset?>(null) }
    var bubbleSize by remember(entryWithDetails.entry.id) { mutableStateOf(IntSize.Zero) }
    var showReactionDialog by remember { mutableStateOf(false) }

    val entry = entryWithDetails.entry
    val isTask = entry.isTask
    val isTaskDone = entry.isTaskDone
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val hexOrdinal = remember(entryWithDetails.dailyOrdinal) {
        "0x${entryWithDetails.dailyOrdinal.toString(16).uppercase(Locale.ROOT)}"
    }
    val bubbleShape = remember {
        RoundedCornerShape(
            topStart = 16.dp,
            topEnd = 4.dp,
            bottomStart = 16.dp,
            bottomEnd = 16.dp,
        )
    }

    val bubbleContainerColor = when {
        isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.52f else 0.45f)
        entry.isHighlighted -> if (isDark) HIGHLIGHT_FILL_DARK else HIGHLIGHT_FILL_LIGHT
        isTask && !isTaskDone -> MaterialTheme.colorScheme.surfaceContainerLow
        isTaskDone -> MaterialTheme.colorScheme.surfaceContainerLowest
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }

    val priorityColor = taskPriorityColor(entry.taskPriority)
    val baseBorderColor = when {
        isTask && entry.taskPriority != TaskPriority.NONE -> {
            if (isTaskDone) priorityColor.copy(alpha = 0.6f) else priorityColor
        }
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.8f)
    }
    val baseBorderWidth = if (isTask && entry.taskPriority != TaskPriority.NONE) {
        taskPriorityBorderWidth(entry.taskPriority)
    } else {
        0.75.dp
    }
    val bubbleBorderColor by animateColorAsState(
        targetValue = if (isJumpHighlighted || isSelected) MaterialTheme.colorScheme.primary else baseBorderColor,
        label = "bubbleBorderColor",
    )
    val bubbleBorderWidth by animateDpAsState(
        targetValue = when {
            isJumpHighlighted -> 2.5.dp
            isSelected -> 1.75.dp
            else -> baseBorderWidth
        },
        label = "bubbleBorderWidth",
    )

    val swipeModifier = if (isSelectionMode) {
        Modifier
    } else {
        Modifier.pointerInput(entry.id) {
            detectHorizontalDragGestures(
                onHorizontalDrag = { _, dragAmount ->
                    val next = (dragOffsetPx + dragAmount).coerceIn(0f, maxDragPx)
                    dragOffsetPx = next
                    if (next >= triggerDragPx && !triggeredReplyOnDrag) {
                        triggeredReplyOnDrag = true
                    }
                },
                onDragEnd = {
                    if (triggeredReplyOnDrag) {
                        onReply()
                    }
                    dragOffsetPx = 0f
                    triggeredReplyOnDrag = false
                },
                onDragCancel = {
                    dragOffsetPx = 0f
                    triggeredReplyOnDrag = false
                },
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .then(swipeModifier),
    ) {
        if (!isSelectionMode && animatedOffsetPx > 4f) {
            val iconAlpha = (animatedOffsetPx / triggerDragPx).coerceIn(0f, 1f)
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Reply,
                contentDescription = "Swipe to quote",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 8.dp)
                    .alpha(iconAlpha),
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(animatedOffsetPx.roundToInt(), 0) },
            horizontalArrangement = if (isSelectionMode) Arrangement.Start else Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(onClick = onToggleSelection)
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isSelected) {
                            Icons.Filled.CheckCircle
                        } else {
                            Icons.Outlined.RadioButtonUnchecked
                        },
                        contentDescription = if (isSelected) "Deselect message" else "Select message",
                        tint = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth(0.80f)
                    .onSizeChanged { bubbleSize = it },
            ) {
                Surface(
                    color = bubbleContainerColor,
                    tonalElevation = if (isTaskDone || entry.isHighlighted || isSelected) 0.dp else 1.dp,
                    shape = bubbleShape,
                    border = BorderStroke(
                        width = bubbleBorderWidth,
                        color = bubbleBorderColor,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .pointerInput(entry.id, isSelectionMode) {
                            if (isSelectionMode) return@pointerInput
                            awaitPointerEventScope {
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    if (event.type == PointerEventType.Press) {
                                        val pressPos = event.changes.firstOrNull()?.position
                                        if (event.buttons.isSecondaryPressed) {
                                            menuAnchorPx = pressPos
                                            event.changes.forEach { it.consume() }
                                            menuExpanded = true
                                            while (true) {
                                                val next = awaitPointerEvent(PointerEventPass.Initial)
                                                next.changes.forEach { it.consume() }
                                                if (next.type == PointerEventType.Release || !next.buttons.isSecondaryPressed) {
                                                    break
                                                }
                                            }
                                        } else if (pressPos != null) {
                                            lastPrimaryPressPx = pressPos
                                        }
                                    }
                                }
                            }
                        }
                        .combinedClickable(
                            onClick = {
                                if (isSelectionMode) {
                                    onToggleSelection()
                                }
                            },
                            onLongClick = {
                                if (isSelectionMode) {
                                    onToggleSelection()
                                } else {
                                    menuAnchorPx = lastPrimaryPressPx
                                        ?: Offset(bubbleSize.width * 0.5f, bubbleSize.height * 0.25f)
                                    menuExpanded = true
                                }
                            },
                        ),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Header row: Upper-left 0-based hex ordinal + timestamp (+ Edited timestamp + TODO & Priority badge) & overflow menu
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = hexOrdinal,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Text(
                                        text = "\u00B7",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        text = dateMeta.timeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (editedLabel != null) {
                                        Text(
                                            text = "\u00B7",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = editedLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontStyle = FontStyle.Italic,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    entryWithDetails.review?.let { review ->
                                        Icon(
                                            imageVector = Icons.Outlined.Visibility,
                                            contentDescription = review.label(),
                                            tint = if (review.isCurrent) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                reviewChangedColor(isDark)
                                            },
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                    if (isTask) {
                                        Surface(
                                            color = if (isTaskDone) {
                                                MaterialTheme.colorScheme.surfaceContainerHigh
                                            } else {
                                                MaterialTheme.colorScheme.primaryContainer
                                            },
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier.clickable(onClick = onToggleTaskDone),
                                        ) {
                                            Text(
                                                text = if (isTaskDone) "DONE" else "TODO",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (isTaskDone) {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                } else {
                                                    MaterialTheme.colorScheme.onPrimaryContainer
                                                },
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                            )
                                        }
                                        if (entry.taskPriority != TaskPriority.NONE) {
                                            Surface(
                                                color = priorityColor.copy(alpha = if (isDark) 0.24f else 0.14f),
                                                shape = RoundedCornerShape(8.dp),
                                            ) {
                                                Text(
                                                    text = taskPriorityShortLabel(entry.taskPriority),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = priorityColor,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                entryWithDetails.replyPreview?.let { preview ->
                                    QuotedReplyBar(
                                        replyPreview = preview,
                                        onClick = if (!preview.isDeleted) {
                                            { onReplyPreviewClick(preview.entryId) }
                                        } else {
                                            null
                                        },
                                    )
                                }
                            }

                            if (!isSelectionMode) {
                                IconButton(
                                    onClick = {
                                        menuAnchorPx = Offset(bubbleSize.width.toFloat(), 0f)
                                        menuExpanded = true
                                    },
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.MoreVert,
                                        contentDescription = "Message actions",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }

                        // Body text (with 1-tap inline task checkbox when this note is a TODO)
                        if (entry.bodyRaw.isNotBlank() || isTask) {
                            if (isTask) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    IconButton(
                                        onClick = onToggleTaskDone,
                                        modifier = Modifier.size(24.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (isTaskDone) {
                                                Icons.Filled.CheckBox
                                            } else {
                                                Icons.Outlined.CheckBoxOutlineBlank
                                            },
                                            contentDescription = if (isTaskDone) "Reopen TODO" else "Complete TODO",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    if (entry.bodyRaw.isNotBlank()) {
                                        FormattedMessageBody(
                                            parsedMessage = parsedMessage,
                                            isCompletedTask = isTaskDone,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                            } else {
                                FormattedMessageBody(parsedMessage = parsedMessage)
                            }
                        }

                        entryWithDetails.review?.takeIf { !it.isCurrent }?.let { review ->
                            Text(
                                text = review.label(),
                                style = MaterialTheme.typography.labelSmall,
                                color = reviewChangedColor(isDark),
                            )
                        }

                        // Attachments grid
                        if (entryWithDetails.attachments.isNotEmpty()) {
                            AttachmentGrid(
                                attachments = entryWithDetails.attachments,
                                resolveAttachmentPath = resolveAttachmentPath,
                                onImageClick = onImageClick,
                            )
                        }

                        // Collapsible bookmarks
                        if (entryWithDetails.bookmarks.isNotEmpty()) {
                            BookmarkList(
                                bookmarks = entryWithDetails.bookmarks,
                                onToggleCollapsed = onToggleBookmarkCollapsed,
                                isSelectionMode = isSelectionMode,
                            )
                        }

                        // Visible leaf-only tags
                        val visibleTags = entryWithDetails.visibleTags
                        if (visibleTags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                visibleTags.forEach { entryTag ->
                                    val label = tagDisplayLabels[entryTag.tagId] ?: entryTag.tag.leafName
                                    TagPillChip(
                                        label = label,
                                        colorToken = entryTag.tag.colorToken,
                                        rootCategory = entryTag.tag.rootCategory,
                                        onClick = {
                                            onTagClick(
                                                TagChipTarget(
                                                    tagId = entryTag.tagId,
                                                    fullPath = entryTag.tag.fullPath,
                                                    displayLabel = label,
                                                ),
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        // Optional hidden auto-tags row with inline Promote / Reject controls
                        val hiddenAutoTags = entryWithDetails.hiddenAutoTags
                        if (showHiddenAutoTags && hiddenAutoTags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                hiddenAutoTags.forEach { entryTag ->
                                    val label = tagDisplayLabels[entryTag.tagId] ?: entryTag.tag.leafName
                                    HiddenAutoTagChip(
                                        label = label,
                                        onPromote = { onPromoteAutoTag(entryTag.tagId) },
                                        onReject = { onRejectAutoTag(entryTag.tagId) },
                                    )
                                }
                            }
                        }

                        // Emoji reaction chips (tap any chip to remove; '+' opens picker)
                        if (entry.reactions.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                entry.reactions.forEach { emoji ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f),
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(
                                            width = 0.5.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant,
                                        ),
                                        modifier = Modifier.clickable { onToggleReaction(emoji) },
                                    ) {
                                        Text(
                                            text = emoji,
                                            fontSize = 14.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(
                                        width = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant,
                                    ),
                                    modifier = Modifier.clickable { showReactionDialog = true },
                                ) {
                                    Box(
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Add,
                                            contentDescription = "Add emoji reaction",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(14.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // In selection mode, intercept any tap anywhere on the bubble so inner links/tags never mis-fire.
                if (isSelectionMode) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clip(bubbleShape)
                            .clickable(onClick = onToggleSelection),
                    )
                }

                // Single context DropdownMenu anchored at exact press/right-click coordinates (or top-right on MoreVert).
                val anchorOffset = menuAnchorPx
                Box(
                    modifier = Modifier
                        .size(0.dp)
                        .offset {
                            val maxX = bubbleSize.width.coerceAtLeast(0)
                            val maxY = bubbleSize.height.coerceAtLeast(0)
                            val x = (anchorOffset?.x ?: maxX.toFloat()).roundToInt().coerceIn(0, maxX)
                            val y = (anchorOffset?.y ?: 0f).roundToInt().coerceIn(0, maxY)
                            IntOffset(x, y)
                        },
                ) {
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        // WhatsApp-style quick emoji reaction strip at the top of the action menu
                        Row(
                            modifier = Modifier
                                .widthIn(max = 264.dp)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            QUICK_REACTION_EMOJIS.forEach { emoji ->
                                val isActive = emoji in entry.reactions
                                Surface(
                                    color = if (isActive) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        Color.Transparent
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clickable {
                                            menuExpanded = false
                                            onToggleReaction(emoji)
                                        },
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(text = emoji, fontSize = 18.sp)
                                    }
                                }
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(30.dp)
                                    .clickable {
                                        menuExpanded = false
                                        showReactionDialog = true
                                    },
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Outlined.Add,
                                        contentDescription = "More emoji reactions",
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        // Quick task priority selector row (setting non-NONE auto-promotes to TODO)
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf(
                                TaskPriority.HIGH to "High",
                                TaskPriority.MEDIUM to "Med",
                                TaskPriority.LOW to "Low",
                                TaskPriority.NONE to "None",
                            ).forEach { (priority, label) ->
                                val isSelectedPriority = entry.taskPriority == priority
                                val chipAccent = taskPriorityColor(priority)
                                Surface(
                                    color = if (isSelectedPriority) {
                                        if (priority == TaskPriority.NONE) {
                                            MaterialTheme.colorScheme.surfaceContainerHighest
                                        } else {
                                            chipAccent.copy(alpha = if (isDark) 0.30f else 0.18f)
                                        }
                                    } else {
                                        Color.Transparent
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(
                                        width = if (isSelectedPriority) 1.25.dp else 0.75.dp,
                                        color = if (priority == TaskPriority.NONE) {
                                            MaterialTheme.colorScheme.outlineVariant
                                        } else {
                                            chipAccent
                                        },
                                    ),
                                    modifier = Modifier.clickable {
                                        menuExpanded = false
                                        onSetTaskPriority(priority)
                                    },
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isSelectedPriority) FontWeight.Bold else FontWeight.Medium,
                                        color = if (priority == TaskPriority.NONE) {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        } else {
                                            chipAccent
                                        },
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    )
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        // 1-tap Recent Tags strip
                        Column(
                            modifier = Modifier
                                .widthIn(max = 264.dp)
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Recent tags",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp),
                            )
                            Row(
                                modifier = Modifier
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val attachedIds = entryWithDetails.visibleTags.map { it.tagId }.toSet()
                                recentTags.forEach { tag ->
                                    val isAttached = tag.id in attachedIds
                                    val label = tagDisplayLabels[tag.id] ?: tag.leafName
                                    val (chipBg, chipFg) = tagColorPair(tag.colorToken, tag.rootCategory)
                                    Surface(
                                        color = chipBg,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            width = if (isAttached) 1.5.dp else 0.5.dp,
                                            color = if (isAttached) chipFg else chipFg.copy(alpha = 0.25f),
                                        ),
                                        modifier = Modifier.clickable {
                                            menuExpanded = false
                                            onToggleEntryTag(tag.id, isAttached)
                                        },
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            if (isAttached) {
                                                Icon(
                                                    imageVector = Icons.Outlined.Check,
                                                    contentDescription = null,
                                                    tint = chipFg,
                                                    modifier = Modifier.size(12.dp),
                                                )
                                            }
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = if (isAttached) FontWeight.Bold else FontWeight.Medium,
                                                color = chipFg,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(0.75.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.clickable {
                                        menuExpanded = false
                                        onManageTags()
                                    },
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Add,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "More",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                        DropdownMenuItem(
                            text = { Text("Select") },
                            leadingIcon = {
                                Icon(Icons.Outlined.CheckCircle, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onEnterSelectionMode()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("React") },
                            leadingIcon = {
                                Icon(Icons.Outlined.AddReaction, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                showReactionDialog = true
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (isTask) "Remove TODO" else "Mark as TODO") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (isTask) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onToggleTask()
                            },
                        )
                        if (isTask) {
                            DropdownMenuItem(
                                text = { Text(if (isTaskDone) "Reopen TODO" else "Mark Done") },
                                leadingIcon = {
                                    Icon(Icons.Outlined.TaskAlt, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onToggleTaskDone()
                                },
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(if (entry.isHighlighted) "Remove highlight" else "Highlight") },
                            leadingIcon = {
                                Icon(Icons.Outlined.Highlight, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onToggleHighlight()
                            },
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    if (entryWithDetails.review?.isCurrent == true) {
                                        "Remove reviewed mark"
                                    } else {
                                        "Mark reviewed"
                                    },
                                )
                            },
                            leadingIcon = {
                                Icon(Icons.Outlined.Visibility, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onToggleReviewed()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Reply") },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Outlined.Reply, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onReply()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Edit") },
                            leadingIcon = {
                                Icon(Icons.Outlined.Edit, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Tags") },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onManageTags()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Details") },
                            leadingIcon = {
                                Icon(Icons.Outlined.Info, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onOpenDetails()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(if (entry.isArchived) "Unarchive" else "Archive") },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (entry.isArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                                    contentDescription = null,
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onToggleArchive()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete") },
                            leadingIcon = {
                                Icon(Icons.Outlined.Delete, contentDescription = null)
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }

    if (showReactionDialog) {
        EmojiReactionPickerDialog(
            activeReactions = entry.reactions,
            onToggleEmoji = { emoji ->
                onToggleReaction(emoji)
                showReactionDialog = false
            },
            onDismiss = { showReactionDialog = false },
        )
    }
}

private val QUICK_REACTION_EMOJIS: List<String> = listOf(
    "\uD83D\uDC4D", // 👍
    "\u2764\uFE0F", // ❤️
    "\uD83D\uDE02", // 😂
    "\uD83D\uDE2E", // 😮
    "\uD83D\uDE22", // 😢
    "\uD83D\uDE4F", // 🙏
    "\uD83D\uDD25", // 🔥
    "\u2B50",       // ⭐
    "\u2705",       // ✅
    "\uD83C\uDFAF", // 🎯
    "\uD83D\uDCA1", // 💡
    "\uD83D\uDCCC", // 📌
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmojiReactionPickerDialog(
    activeReactions: List<String>,
    onToggleEmoji: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var customEmoji by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add reaction") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    QUICK_REACTION_EMOJIS.forEach { emoji ->
                        val isActive = emoji in activeReactions
                        Surface(
                            color = if (isActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            shape = CircleShape,
                            modifier = Modifier
                                .size(40.dp)
                                .clickable { onToggleEmoji(emoji) },
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(text = emoji, fontSize = 20.sp)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = customEmoji,
                    onValueChange = { next ->
                        if (next.length <= 16) {
                            customEmoji = next
                        }
                    },
                    label = { Text("Or type any emoji") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = customEmoji.trim()
                    if (trimmed.isNotEmpty()) {
                        onToggleEmoji(trimmed)
                    }
                },
                enabled = customEmoji.isNotBlank(),
            ) {
                Text("Add")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

data class TagChipTarget(
    val tagId: String,
    val fullPath: String,
    val displayLabel: String,
)

@Composable
private fun QuotedReplyBar(
    replyPreview: ReplyPreview,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.7f))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(end = 8.dp),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.tertiary),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = if (replyPreview.isDeleted) "Original message deleted" else replyPreview.snippet,
            style = MaterialTheme.typography.bodySmall,
            fontStyle = if (replyPreview.isDeleted) FontStyle.Italic else FontStyle.Normal,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = 5.dp),
        )
    }
}

@Composable
private fun AttachmentGrid(
    attachments: List<Attachment>,
    resolveAttachmentPath: (String) -> String,
    onImageClick: (String) -> Unit,
) {
    if (attachments.size == 1) {
        val path = resolveAttachmentPath(attachments[0].localFilename)
        AsyncImage(
            model = File(path),
            contentDescription = "Attached image",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 120.dp, max = 220.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable { onImageClick(path) },
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        attachments.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                rowItems.forEach { att ->
                    val path = resolveAttachmentPath(att.localFilename)
                    AsyncImage(
                        model = File(path),
                        contentDescription = "Attached image",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .weight(1f)
                            .aspectRatio(1.25f)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onImageClick(path) },
                    )
                }
                if (rowItems.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private fun resolveLocalCachedThumbnail(cachedThumbnailPath: String?): File? {
    val path = cachedThumbnailPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val file = File(path)
    return if (file.isFile && file.exists() && file.length() > 0L) file else null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookmarkList(
    bookmarks: List<Bookmark>,
    onToggleCollapsed: (bookmarkId: String, currentlyCollapsed: Boolean) -> Unit,
    isSelectionMode: Boolean = false,
) {
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val collapsed = bookmarks.filter { it.isCollapsed }
        val expanded = bookmarks.filterNot { it.isCollapsed }

        if (collapsed.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                collapsed.forEach { bookmark ->
                    val cachedThumb = remember(bookmark.cachedThumbnailPath) {
                        resolveLocalCachedThumbnail(bookmark.cachedThumbnailPath)
                    }
                    val chipLabel = bookmark.siteName?.takeIf { it.isNotBlank() } ?: bookmark.domain
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !isSelectionMode) {
                                onToggleCollapsed(bookmark.id, true)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            if (cachedThumb != null) {
                                AsyncImage(
                                    model = cachedThumb,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Outlined.Link,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            Text(
                                text = chipLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                imageVector = Icons.Outlined.ExpandMore,
                                contentDescription = "Expand bookmark",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            }
        }

        expanded.forEach { bookmark ->
            ExpandedBookmarkPreviewCard(
                bookmark = bookmark,
                isSelectionMode = isSelectionMode,
                onOpenUrl = { url -> runCatching { uriHandler.openUri(url) } },
                onCollapse = { onToggleCollapsed(bookmark.id, false) },
            )
        }
    }
}

@Composable
private fun ExpandedBookmarkPreviewCard(
    bookmark: Bookmark,
    isSelectionMode: Boolean,
    onOpenUrl: (String) -> Unit,
    onCollapse: () -> Unit,
) {
    val cachedThumb = remember(bookmark.cachedThumbnailPath) {
        resolveLocalCachedThumbnail(bookmark.cachedThumbnailPath)
    }
    val isCompactSummaryCard = bookmark.twitterCard.equals("summary", ignoreCase = true)
    val cardShape = RoundedCornerShape(12.dp)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = cardShape,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .clickable(enabled = !isSelectionMode) { onOpenUrl(bookmark.urlRaw) },
    ) {
        when {
            cachedThumb != null && !isCompactSummaryCard -> {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AsyncImage(
                        model = cachedThumb,
                        contentDescription = bookmark.title?.takeIf { it.isNotBlank() } ?: bookmark.domain,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(136.dp)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                    BookmarkPreviewMetadataBlock(
                        bookmark = bookmark,
                        showLeadingLinkIcon = false,
                        isSelectionMode = isSelectionMode,
                        onOpenUrl = onOpenUrl,
                        onCollapse = onCollapse,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }

            cachedThumb != null && isCompactSummaryCard -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    AsyncImage(
                        model = cachedThumb,
                        contentDescription = bookmark.title?.takeIf { it.isNotBlank() } ?: bookmark.domain,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    )
                    BookmarkPreviewMetadataBlock(
                        bookmark = bookmark,
                        showLeadingLinkIcon = false,
                        isSelectionMode = isSelectionMode,
                        onOpenUrl = onOpenUrl,
                        onCollapse = onCollapse,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            else -> {
                BookmarkPreviewMetadataBlock(
                    bookmark = bookmark,
                    showLeadingLinkIcon = true,
                    isSelectionMode = isSelectionMode,
                    onOpenUrl = onOpenUrl,
                    onCollapse = onCollapse,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun BookmarkPreviewMetadataBlock(
    bookmark: Bookmark,
    showLeadingLinkIcon: Boolean,
    isSelectionMode: Boolean,
    onOpenUrl: (String) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val eyebrow = bookmark.siteName?.takeIf { it.isNotBlank() } ?: bookmark.domain
    val displayTitle = bookmark.title?.takeIf { it.isNotBlank() } ?: bookmark.domain
    val description = bookmark.description?.takeIf { it.isNotBlank() }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (showLeadingLinkIcon) {
                Icon(
                    imageVector = Icons.Outlined.Link,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = eyebrow,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(
                onClick = { if (!isSelectionMode) onOpenUrl(bookmark.urlRaw) },
                enabled = !isSelectionMode,
                modifier = Modifier.size(24.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = "Open link in browser",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
            }
            IconButton(
                onClick = { if (!isSelectionMode) onCollapse() },
                enabled = !isSelectionMode,
                modifier = Modifier.size(24.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ExpandLess,
                    contentDescription = "Collapse bookmark",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = displayTitle,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (displayTitle != bookmark.urlRaw) {
            Text(
                text = bookmark.urlRaw,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun tagColorPair(
    colorToken: String,
    rootCategory: TagRootCategory? = null,
): Pair<Color, Color> {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    TagColorPreset.fromToken(colorToken)?.let { preset ->
        return if (isDark) {
            Color(preset.darkContainerArgb) to Color(preset.darkOnContainerArgb)
        } else {
            Color(preset.lightContainerArgb) to Color(preset.lightOnContainerArgb)
        }
    }
    val normalized = colorToken.trim().lowercase()
    val fallbackKey = when {
        normalized.isEmpty() || normalized == TagColorPreset.DEFAULT.token -> rootCategory?.key.orEmpty()
        else -> normalized
    }
    return when (fallbackKey) {
        "people" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        "projects" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        "topics" -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        "auto" -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
        else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
}

@Composable
fun TagPillChip(
    label: String,
    colorToken: String,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    rootCategory: TagRootCategory? = null,
) {
    val (bg, fg) = tagColorPair(colorToken, rootCategory)
    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        modifier = if (onClick != null) modifier.clickable(onClick = onClick) else modifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
private fun HiddenAutoTagChip(
    label: String,
    onPromote: () -> Unit,
    onReject: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier.padding(start = 6.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(
                onClick = onPromote,
                modifier = Modifier.size(22.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Check,
                    contentDescription = "Promote auto-tag $label",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
            }
            IconButton(
                onClick = onReject,
                modifier = Modifier.size(22.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Reject auto-tag $label",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

/**
 * Fullscreen pinch-to-zoom image preview dialog for compressed message attachments.
 */
@Composable
fun FullscreenImageDialog(
    filePath: String,
    onDismiss: () -> Unit,
) {
    var scale by remember(filePath) { mutableFloatStateOf(1f) }
    var offset by remember(filePath) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.94f))
                .pointerInput(filePath) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextScale = (scale * zoom).coerceIn(1f, 4f)
                        scale = nextScale
                        offset = if (nextScale > 1f) offset + pan else Offset.Zero
                    }
                },
        ) {
            AsyncImage(
                model = File(filePath),
                contentDescription = "Fullscreen attachment preview",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y,
                    ),
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(16.dp)
                    .background(Color.Black.copy(alpha = 0.5f), CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "Close preview",
                    tint = Color.White,
                )
            }
        }
    }
}

/** Amber, for a note that changed after it was marked reviewed. */
private fun reviewChangedColor(isDark: Boolean): Color = if (isDark) Color(0xFFFFB95C) else Color(0xFF9A5B00)
