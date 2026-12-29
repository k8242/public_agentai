// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.views.summary

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.k8242.threadlog.core.model.WeekReview
import io.github.k8242.threadlog.core.model.WeekReviewChangeKind
import io.github.k8242.threadlog.core.model.label
import io.github.k8242.threadlog.feature.views.common.reviewChangedColor
import kotlinx.coroutines.launch

/** Stateful weekly summary for the week containing [anchorDate] (`YYYY-MM-DD`). */
@Composable
fun WeeklySummaryScreen(
    anchorDate: String,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: WeeklySummaryViewModel = hiltViewModel(),
) {
    LaunchedEffect(anchorDate) { viewModel.open(anchorDate) }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(uiState.message) {
        uiState.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.onMessageShown()
        }
    }

    // Copying or sharing can't tell whether the text arrived anywhere, so offer the mark instead of setting it.
    suspend fun offerReview(summary: WeeklySummary, message: String) {
        snackbarHostState.currentSnackbarData?.dismiss()
        if (uiState.review?.isCurrent == true) {
            snackbarHostState.showSnackbar(message)
            return
        }
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = "Mark reviewed",
            duration = SnackbarDuration.Long,
        )
        if (result == SnackbarResult.ActionPerformed) viewModel.setReviewed(summary, true)
    }

    WeeklySummaryScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onNavigateBack = onNavigateBack,
        onPreviousWeek = viewModel::showPreviousWeek,
        onNextWeek = viewModel::showNextWeek,
        onSelectTemplate = viewModel::selectTemplate,
        onCopy = { summary ->
            clipboard.setText(AnnotatedString(summary.text))
            scope.launch { offerReview(summary, "Copied summary") }
        },
        onShare = { summary ->
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, summary.calendar.title)
                .putExtra(Intent.EXTRA_TEXT, summary.text)
            context.startActivity(Intent.createChooser(send, null))
            scope.launch { offerReview(summary, "Shared summary?") }
        },
        onSaveAsNote = viewModel::saveAsNote,
        onSetReviewed = viewModel::setReviewed,
        modifier = modifier,
    )
}

/** Stateless weekly summary for previews and UI tests. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeeklySummaryScreen(
    uiState: WeeklySummaryUiState,
    snackbarHostState: SnackbarHostState,
    onNavigateBack: () -> Unit,
    onPreviousWeek: () -> Unit,
    onNextWeek: () -> Unit,
    onSelectTemplate: (WeeklySummaryTemplate) -> Unit,
    onCopy: (WeeklySummary) -> Unit,
    onShare: (WeeklySummary) -> Unit,
    onSaveAsNote: (WeeklySummary) -> Unit,
    onSetReviewed: (WeeklySummary, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val summary = uiState.summary
    // Nothing to export from a week without notes.
    val exportable = summary?.takeIf { it.stats.noteCount > 0 }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(text = "Weekly summary") },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { exportable?.let(onSaveAsNote) },
                        enabled = exportable != null && !uiState.isSaving,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.NoteAdd,
                            contentDescription = "Save as note",
                        )
                    }
                    IconButton(onClick = { exportable?.let(onCopy) }, enabled = exportable != null) {
                        Icon(imageVector = Icons.Outlined.ContentCopy, contentDescription = "Copy")
                    }
                    IconButton(onClick = { exportable?.let(onShare) }, enabled = exportable != null) {
                        Icon(imageVector = Icons.Outlined.Share, contentDescription = "Share")
                    }
                },
            )
        },
    ) { innerPadding ->
        if (summary == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            WeekNavigator(
                summary = summary,
                onPreviousWeek = onPreviousWeek,
                onNextWeek = onNextWeek,
            )
            Row(
                modifier = Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                WeeklySummaryTemplate.entries.forEach { template ->
                    FilterChip(
                        selected = template == summary.template,
                        onClick = { onSelectTemplate(template) },
                        label = { Text(text = template.label) },
                    )
                }
            }
            if (exportable != null) {
                ReviewedToggle(
                    summary = exportable,
                    review = uiState.review,
                    onSetReviewed = { onSetReviewed(exportable, it) },
                )
            }
            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

            if (exportable == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No notes this week",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SummaryText(summary = summary)
            }
        }
    }
}

@Composable
private fun WeekNavigator(
    summary: WeeklySummary,
    onPreviousWeek: () -> Unit,
    onNextWeek: () -> Unit,
) {
    val stats = summary.stats
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onPreviousWeek) {
            Icon(imageVector = Icons.Outlined.ChevronLeft, contentDescription = "Previous week")
        }
        Column(
            modifier = Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = summary.calendar.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                text = listOf(
                    counted(stats.noteCount, "note"),
                    counted(stats.winCount, "win"),
                    counted(stats.openTodoCount, "open TODO"),
                    "${stats.spendingTotal} spent",
                ).joinToString(" \u00B7 "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        IconButton(onClick = onNextWeek) {
            Icon(imageVector = Icons.Outlined.ChevronRight, contentDescription = "Next week")
        }
    }
}

@Composable
private fun ReviewedToggle(
    summary: WeeklySummary,
    review: WeekReview?,
    onSetReviewed: (Boolean) -> Unit,
) {
    var showChanges by remember(summary.calendar.monday) { mutableStateOf(false) }
    val isReviewed = review?.isCurrent == true
    val hasChanges = review != null && !review.isCurrent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(enabled = hasChanges, onClickLabel = "Show what changed") { showChanges = true },
        ) {
            Text(text = "Reviewed", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = if (review == null || isReviewed) {
                    val reviewedNotes = summary.entries.count { it.review?.isCurrent == true }
                    val progress = "$reviewedNotes of ${counted(summary.entries.size, "note")} reviewed"
                    if (review == null) progress else "${review.label()} \u00B7 $progress"
                } else {
                    "${review.label()}. Tap to see them."
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (hasChanges) reviewChangedColor() else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = isReviewed,
            onCheckedChange = onSetReviewed,
            modifier = Modifier.semantics { contentDescription = "Reviewed" },
        )
    }

    if (showChanges && review != null && hasChanges) {
        AlertDialog(
            onDismissRequest = { showChanges = false },
            confirmButton = { TextButton(onClick = { showChanges = false }) { Text(text = "Close") } },
            title = { Text(text = "Changed since review") },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(items = review.changes, key = { it.entryId }) { change ->
                        Column {
                            Text(
                                text = when (change.kind) {
                                    WeekReviewChangeKind.ADDED -> "Added"
                                    WeekReviewChangeKind.CHANGED -> "Changed"
                                    WeekReviewChangeKind.REMOVED -> "Removed"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = change.preview.ifEmpty { "(No text)" },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            },
        )
    }
}

private fun counted(count: Int, noun: String): String = if (count == 1) "1 $noun" else "$count ${noun}s"

/** Markdown is shown formatted. TiddlyWiki is shown as source, since it is only for exporting. */
@Composable
private fun SummaryText(summary: WeeklySummary) {
    val lines = remember(summary.text, summary.template) { summaryDisplayLines(summary) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items(items = lines) { line ->
            when (line) {
                is SummaryLine.Heading -> Text(
                    text = line.text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 12.dp),
                )

                is SummaryLine.Bullet -> Row(
                    modifier = Modifier.padding(start = (16 * (line.depth - 1)).dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(text = "\u2022", style = MaterialTheme.typography.bodyMedium)
                    Text(text = line.text, style = MaterialTheme.typography.bodyMedium)
                }

                is SummaryLine.Source -> Text(
                    text = line.text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )

                SummaryLine.Divider -> HorizontalDivider(modifier = Modifier.padding(top = 12.dp))
            }
        }
    }
}
