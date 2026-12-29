// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.BackupFormat
import io.github.k8242.threadlog.core.model.ConflictResolution
import io.github.k8242.threadlog.core.model.EntryDiffItem
import io.github.k8242.threadlog.core.model.SyncDiffPreview
import io.github.k8242.threadlog.core.model.contract.GoogleAuthState
import io.github.k8242.threadlog.core.parser.WhatsAppDateOrder
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun BackupScreen(
    onOpenDrawer: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: BackupViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val contentResolver = context.contentResolver
    val toolbarColorArgb = MaterialTheme.colorScheme.surface.toArgb()

    var pendingImportFormat by remember { mutableStateOf<BackupFormat?>(null) }
    var showWhatsAppPasteDialog by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.pendingSignInUrl) {
        val url = uiState.pendingSignInUrl ?: return@LaunchedEffect
        viewModel.consumePendingSignInUrl()
        val launched = launchInCustomTab(
            context = context,
            url = url,
            toolbarColorArgb = toolbarColorArgb,
            hideShareAction = true,
        )
        if (!launched) {
            viewModel.cancelGoogleSignIn()
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(MIME_CSV),
    ) { uri ->
        if (uri != null) {
            viewModel.exportToUri(BackupFormat.CSV, uri, contentResolver)
        }
    }

    val exportXlsxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(MIME_XLSX),
    ) { uri ->
        if (uri != null) {
            viewModel.exportToUri(BackupFormat.XLSX, uri, contentResolver)
        }
    }

    val exportZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(MIME_ZIP),
    ) { uri ->
        if (uri != null) {
            viewModel.exportToUri(BackupFormat.ZIP_JSON_MEDIA, uri, contentResolver)
        }
    }

    val importDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val format = pendingImportFormat
        pendingImportFormat = null
        if (uri != null && format != null) {
            viewModel.importPreviewFromUri(format, uri, contentResolver)
        }
    }

    val importWhatsAppLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            viewModel.startWhatsAppImportFromUri(uri, contentResolver)
        }
    }

    BackupScreen(
        uiState = uiState,
        onExportFormat = { format ->
            when (format) {
                BackupFormat.CSV -> exportCsvLauncher.launch("threadlog-backup.csv")
                BackupFormat.XLSX -> exportXlsxLauncher.launch("threadlog-backup.xlsx")
                BackupFormat.ZIP_JSON_MEDIA -> exportZipLauncher.launch("threadlog-backup.zip")
                BackupFormat.GOOGLE_SHEETS -> viewModel.pushToGoogleSheets()
            }
        },
        onImportFormat = { format ->
            pendingImportFormat = format
            val mimeTypes = when (format) {
                BackupFormat.CSV -> arrayOf(MIME_CSV, "text/comma-separated-values", "text/plain", "*/*")
                BackupFormat.XLSX -> arrayOf(MIME_XLSX, "application/octet-stream", "*/*")
                BackupFormat.ZIP_JSON_MEDIA -> arrayOf(MIME_ZIP, "application/octet-stream", "*/*")
                BackupFormat.GOOGLE_SHEETS -> return@BackupScreen
            }
            importDocumentLauncher.launch(mimeTypes)
        },
        onOpenWhatsAppPaste = { showWhatsAppPasteDialog = true },
        onImportWhatsAppTxt = { importWhatsAppLauncher.launch(arrayOf("text/plain", "*/*")) },
        onUpdateWhatsAppZone = viewModel::updateWhatsAppZoneId,
        onUpdateWhatsAppDateOrder = viewModel::updateWhatsAppDateOrder,
        onToggleWhatsAppIncludeSender = viewModel::toggleWhatsAppIncludeSender,
        onToggleWhatsAppSkipMedia = viewModel::toggleWhatsAppSkipMediaOmitted,
        onToggleWhatsAppItemSelected = viewModel::toggleWhatsAppItemSelected,
        onSetAllWhatsAppSelected = viewModel::setAllWhatsAppItemsSelected,
        onToggleWhatsAppItemTask = viewModel::toggleWhatsAppItemTask,
        onUpdateWhatsAppItemBody = viewModel::updateWhatsAppItemBody,
        onMaskWhatsAppItemCredentials = viewModel::maskWhatsAppItemCredentials,
        onMaskAllWhatsAppCredentials = viewModel::maskAllWhatsAppCredentials,
        onConfirmWhatsAppImport = viewModel::confirmWhatsAppImport,
        onDismissWhatsAppImport = viewModel::dismissWhatsAppImport,
        onSaveOAuthCredentials = viewModel::saveOAuthCredentials,
        onStartGoogleSignIn = viewModel::startGoogleSignIn,
        onCancelGoogleSignIn = viewModel::cancelGoogleSignIn,
        onSyncNow = viewModel::syncNow,
        onPushCloudBackup = viewModel::pushToGoogleSheets,
        onPullCloudPreview = viewModel::previewGoogleSheetsPull,
        onLinkSpreadsheet = viewModel::linkSpreadsheet,
        onUnlinkSpreadsheet = viewModel::unlinkSpreadsheet,
        onUpdateCadence = viewModel::updateCadence,
        onSignOut = viewModel::signOut,
        onSetConflictResolution = viewModel::setConflictResolution,
        onConfirmApplyRestore = viewModel::confirmApplyRestore,
        onDismissDiffPreview = viewModel::dismissDiffPreview,
        onClearMessages = viewModel::clearMessages,
        onOpenDrawer = onOpenDrawer,
        modifier = modifier,
    )

    if (showWhatsAppPasteDialog) {
        WhatsAppPasteDialog(
            onParseText = { pasted ->
                showWhatsAppPasteDialog = false
                viewModel.startWhatsAppImportFromText(pasted)
            },
            onDismiss = { showWhatsAppPasteDialog = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(
    uiState: BackupUiState,
    onExportFormat: (BackupFormat) -> Unit,
    onImportFormat: (BackupFormat) -> Unit,
    onOpenWhatsAppPaste: () -> Unit = {},
    onImportWhatsAppTxt: () -> Unit = {},
    onUpdateWhatsAppZone: (String) -> Unit = {},
    onUpdateWhatsAppDateOrder: (WhatsAppDateOrder) -> Unit = {},
    onToggleWhatsAppIncludeSender: (Boolean) -> Unit = {},
    onToggleWhatsAppSkipMedia: (Boolean) -> Unit = {},
    onToggleWhatsAppItemSelected: (Int) -> Unit = {},
    onSetAllWhatsAppSelected: (Boolean) -> Unit = {},
    onToggleWhatsAppItemTask: (Int) -> Unit = {},
    onUpdateWhatsAppItemBody: (Int, String) -> Unit = { _, _ -> },
    onMaskWhatsAppItemCredentials: (Int) -> Unit = {},
    onMaskAllWhatsAppCredentials: () -> Unit = {},
    onConfirmWhatsAppImport: () -> Unit = {},
    onDismissWhatsAppImport: () -> Unit = {},
    onSaveOAuthCredentials: (String, String?) -> Unit = { _, _ -> },
    onStartGoogleSignIn: () -> Unit = {},
    onCancelGoogleSignIn: () -> Unit = {},
    onSyncNow: () -> Unit = {},
    onPushCloudBackup: () -> Unit,
    onPullCloudPreview: () -> Unit,
    onLinkSpreadsheet: (String) -> Unit = {},
    onUnlinkSpreadsheet: () -> Unit = {},
    onUpdateCadence: (BackupCadence) -> Unit,
    onSignOut: () -> Unit,
    onSetConflictResolution: (String, ConflictResolution) -> Unit,
    onConfirmApplyRestore: () -> Unit,
    onDismissDiffPreview: () -> Unit,
    onClearMessages: () -> Unit,
    onOpenDrawer: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("Backup & Restore") },
                navigationIcon = {
                    IconButton(onClick = onOpenDrawer) {
                        Icon(
                            imageVector = Icons.Outlined.Menu,
                            contentDescription = "Open navigation panel",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (uiState.isBusy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            uiState.errorMessage?.let { error ->
                StatusBanner(
                    message = error,
                    isError = true,
                    onDismiss = onClearMessages,
                )
            }

            uiState.statusMessage?.let { status ->
                StatusBanner(
                    message = status,
                    isError = false,
                    onDismiss = onClearMessages,
                )
            }

            // Interactive WhatsApp import review card when staged.
            uiState.whatsAppDraft?.let { draft ->
                WhatsAppReviewCard(
                    draft = draft,
                    isBusy = uiState.isBusy,
                    onUpdateZoneId = onUpdateWhatsAppZone,
                    onUpdateDateOrder = onUpdateWhatsAppDateOrder,
                    onToggleIncludeSender = onToggleWhatsAppIncludeSender,
                    onToggleSkipMediaOmitted = onToggleWhatsAppSkipMedia,
                    onToggleItemSelected = onToggleWhatsAppItemSelected,
                    onSetAllSelected = onSetAllWhatsAppSelected,
                    onToggleItemTask = onToggleWhatsAppItemTask,
                    onUpdateItemBody = onUpdateWhatsAppItemBody,
                    onMaskItemCredentials = onMaskWhatsAppItemCredentials,
                    onMaskAllCredentials = onMaskAllWhatsAppCredentials,
                    onConfirmImport = onConfirmWhatsAppImport,
                    onCancel = onDismissWhatsAppImport,
                )
            }

            // Mandatory Dry-Run Diff & Conflict Resolution Preview section whenever a pull/import is staged.
            uiState.pendingDiff?.let { diff ->
                DryRunDiffPreviewCard(
                    diff = diff,
                    conflictResolutions = uiState.conflictResolutions,
                    isBusy = uiState.isBusy,
                    onSetConflictResolution = onSetConflictResolution,
                    onConfirmApply = onConfirmApplyRestore,
                    onCancel = onDismissDiffPreview,
                )
            }

            WhatsAppImportEntryCard(
                isBusy = uiState.isBusy,
                onOpenPasteDialog = onOpenWhatsAppPaste,
                onImportTxtFile = onImportWhatsAppTxt,
            )

            OfflineBackupCard(
                isBusy = uiState.isBusy,
                lastExportIso = uiState.settings.lastExportIso,
                onExportFormat = onExportFormat,
                onImportFormat = onImportFormat,
            )

            CloudSyncCard(
                uiState = uiState,
                onSaveOAuthCredentials = onSaveOAuthCredentials,
                onStartGoogleSignIn = onStartGoogleSignIn,
                onCancelGoogleSignIn = onCancelGoogleSignIn,
                onSyncNow = onSyncNow,
                onPushCloudBackup = onPushCloudBackup,
                onPullCloudPreview = onPullCloudPreview,
                onLinkSpreadsheet = onLinkSpreadsheet,
                onUnlinkSpreadsheet = onUnlinkSpreadsheet,
                onUpdateCadence = onUpdateCadence,
                onSignOut = onSignOut,
            )
        }
    }
}

@Composable
private fun StatusBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit,
) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (isError) Icons.Default.Warning else Icons.Default.Info,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) {
                Text("Dismiss", color = contentColor)
            }
        }
    }
}

@Composable
private fun OfflineBackupCard(
    isBusy: Boolean,
    lastExportIso: String?,
    onExportFormat: (BackupFormat) -> Unit,
    onImportFormat: (BackupFormat) -> Unit,
) {
    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.FolderZip,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Offline Backup & Restore",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Text(
                text = "Works immediately with zero cloud setup. Every import previews changes and conflicts before writing to your journal.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!lastExportIso.isNullOrBlank()) {
                Text(
                    text = "Last export: $lastExportIso",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider()

            OfflineFormatRow(
                title = "JSON + Media Archive (.zip)",
                subtitle = "Full 3-tab workbook plus compressed image attachments",
                isBusy = isBusy,
                onExport = { onExportFormat(BackupFormat.ZIP_JSON_MEDIA) },
                onImport = { onImportFormat(BackupFormat.ZIP_JSON_MEDIA) },
            )

            OfflineFormatRow(
                title = "Excel Workbook (.xlsx)",
                subtitle = "3-sheet workbook (Entries, TagTree, SyncMeta)",
                isBusy = isBusy,
                onExport = { onExportFormat(BackupFormat.XLSX) },
                onImport = { onImportFormat(BackupFormat.XLSX) },
            )

            OfflineFormatRow(
                title = "Entries CSV (.csv)",
                subtitle = "RFC 4180 spreadsheet table for Entries",
                isBusy = isBusy,
                onExport = { onExportFormat(BackupFormat.CSV) },
                onImport = { onImportFormat(BackupFormat.CSV) },
            )
        }
    }
}

@Composable
private fun OfflineFormatRow(
    title: String,
    subtitle: String,
    isBusy: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedButton(
                onClick = onExport,
                enabled = !isBusy,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Default.Upload,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Export")
            }
            OutlinedButton(
                onClick = onImport,
                enabled = !isBusy,
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Default.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Import")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloudSyncCard(
    uiState: BackupUiState,
    onSaveOAuthCredentials: (String, String?) -> Unit,
    onStartGoogleSignIn: () -> Unit,
    onCancelGoogleSignIn: () -> Unit,
    onSyncNow: () -> Unit,
    onPushCloudBackup: () -> Unit,
    onPullCloudPreview: () -> Unit,
    onLinkSpreadsheet: (String) -> Unit,
    onUnlinkSpreadsheet: () -> Unit,
    onUpdateCadence: (BackupCadence) -> Unit,
    onSignOut: () -> Unit,
) {
    val context = LocalContext.current
    val toolbarColorArgb = MaterialTheme.colorScheme.surface.toArgb()
    val openInBrowser: (String) -> Unit = { url ->
        launchInCustomTab(
            context = context,
            url = url,
            toolbarColorArgb = toolbarColorArgb,
            hideShareAction = false,
        )
    }
    val isNotConfigured = uiState.authState is GoogleAuthState.NotConfigured
    var showOAuthEditor by remember(isNotConfigured) { mutableStateOf(isNotConfigured) }
    var showLinkSheetDialog by remember { mutableStateOf(false) }

    ElevatedCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = when (uiState.authState) {
                        is GoogleAuthState.Connected -> Icons.Default.CloudDone
                        GoogleAuthState.SignedOut -> Icons.Default.CloudSync
                        GoogleAuthState.NotConfigured -> Icons.Default.CloudOff
                    },
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Google Sheets & Drive Sync",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                if (!isNotConfigured) {
                    TextButton(
                        onClick = { showOAuthEditor = !showOAuthEditor },
                        enabled = !uiState.isBusy && !uiState.isSigningIn,
                    ) {
                        Text(if (showOAuthEditor) "Hide Config" else "Edit OAuth Config")
                    }
                }
            }

            if (isNotConfigured || showOAuthEditor) {
                OAuthSetupSection(
                    currentClientId = uiState.googleOAuthClientId,
                    hasStoredClientSecret = uiState.hasStoredClientSecret,
                    enabled = !uiState.isBusy && !uiState.isSigningIn,
                    onOpenUrl = openInBrowser,
                    onSave = { clientId, clientSecret ->
                        onSaveOAuthCredentials(clientId, clientSecret)
                        if (clientId.isNotBlank()) {
                            showOAuthEditor = false
                        }
                    },
                )
            }

            when (val auth = uiState.authState) {
                GoogleAuthState.NotConfigured -> {
                    Text(
                        text = "Offline CSV, XLSX, and ZIP+Media backups above work immediately with no Google account required.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                GoogleAuthState.SignedOut -> {
                    Text(
                        text = "Connect a Google account (strictly limited to drive.file) for safe 2-way Google Sheets & Drive sync.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (uiState.isSigningIn) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                            )
                            Text(
                                text = "Waiting for browser sign-in...",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = onCancelGoogleSignIn) {
                                Text("Cancel")
                            }
                        }
                    } else {
                        Button(
                            onClick = onStartGoogleSignIn,
                            enabled = !uiState.isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudSync,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Sign in with Google")
                        }
                    }
                }

                is GoogleAuthState.Connected -> {
                    Text(
                        text = "Connected as ${auth.email ?: "Google account"}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )

                    val lastSyncLabel = formatLastSyncTime(
                        lastBackupSuccessAtMs = uiState.lastBackupSuccessAtMs,
                        lastExportIso = uiState.settings.lastExportIso,
                    )
                    if (lastSyncLabel != null) {
                        Text(
                            text = "Last synced: $lastSyncLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    uiState.lastBackupError?.takeIf { it.isNotBlank() }?.let { syncAlert ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = syncAlert,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }

                    Button(
                        onClick = onSyncNow,
                        enabled = !uiState.isBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Sync Now (2-Way)")
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        OutlinedButton(
                            onClick = onPushCloudBackup,
                            enabled = !uiState.isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Default.TableChart,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Push")
                        }
                        OutlinedButton(
                            onClick = onPullCloudPreview,
                            enabled = !uiState.isBusy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Pull & Preview")
                        }
                    }

                    HorizontalDivider()

                    val linkedSheetId = uiState.settings.linkedSpreadsheetId?.takeIf { it.isNotBlank() }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = if (linkedSheetId != null) {
                                "Linked Sheet ID: $linkedSheetId"
                            } else {
                                "Linked Sheet: Auto-discovered on first sync"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = { showLinkSheetDialog = true },
                                enabled = !uiState.isBusy,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Link,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Link Sheet")
                            }
                            if (linkedSheetId != null) {
                                OutlinedButton(
                                    onClick = { openInBrowser("$GOOGLE_SHEETS_OPEN_PREFIX$linkedSheetId") },
                                    enabled = !uiState.isBusy,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text("Open Sheet")
                                }
                                TextButton(
                                    onClick = onUnlinkSpreadsheet,
                                    enabled = !uiState.isBusy,
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.LinkOff,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Unlink")
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    Text(
                        text = "Scheduled Auto-Backup",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = "Smart: hourly while actively in use, daily while inactive.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val cadenceOrder = listOf(
                        BackupCadence.SMART,
                        BackupCadence.DAILY,
                        BackupCadence.WEEKLY,
                        BackupCadence.OFF,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        cadenceOrder.forEach { cadence ->
                            FilterChip(
                                selected = uiState.settings.scheduledBackupCadence == cadence,
                                onClick = { onUpdateCadence(cadence) },
                                enabled = !uiState.isBusy,
                                label = {
                                    Text(
                                        when (cadence) {
                                            BackupCadence.SMART -> "Smart"
                                            BackupCadence.DAILY -> "Daily"
                                            BackupCadence.WEEKLY -> "Weekly"
                                            BackupCadence.OFF -> "Off"
                                        },
                                    )
                                },
                            )
                        }
                    }

                    TextButton(
                        onClick = onSignOut,
                        enabled = !uiState.isBusy,
                    ) {
                        Text("Sign Out")
                    }
                }
            }
        }
    }

    if (showLinkSheetDialog) {
        LinkSpreadsheetDialog(
            initialValue = uiState.settings.linkedSpreadsheetId.orEmpty(),
            onConfirm = { input ->
                showLinkSheetDialog = false
                onLinkSpreadsheet(input)
            },
            onDismiss = { showLinkSheetDialog = false },
        )
    }
}

@Composable
private fun OAuthSetupSection(
    currentClientId: String,
    hasStoredClientSecret: Boolean,
    enabled: Boolean,
    onOpenUrl: (String) -> Unit,
    onSave: (String, String?) -> Unit,
) {
    var clientIdInput by remember(currentClientId) { mutableStateOf(currentClientId) }
    var clientSecretInput by remember { mutableStateOf("") }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "Google OAuth Setup",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Follow these steps in Google Cloud Console to enable APIs, allow the drive.file scope, and create a Desktop app OAuth 2.0 Client ID:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OAuthConsoleLinkRow(
                label = "1. Enable Google Sheets API",
                enabled = enabled,
                onClick = { onOpenUrl(GOOGLE_CLOUD_ENABLE_SHEETS_API_URL) },
            )
            OAuthConsoleLinkRow(
                label = "2. Enable Google Drive API",
                enabled = enabled,
                onClick = { onOpenUrl(GOOGLE_CLOUD_ENABLE_DRIVE_API_URL) },
            )
            OAuthConsoleLinkRow(
                label = "3. Audience (add yourself as Test User / Publish)",
                enabled = enabled,
                onClick = { onOpenUrl(GOOGLE_CLOUD_OAUTH_AUDIENCE_URL) },
            )
            OAuthConsoleLinkRow(
                label = "4. Data Access (add drive.file scope)",
                enabled = enabled,
                onClick = { onOpenUrl(GOOGLE_CLOUD_OAUTH_DATA_ACCESS_URL) },
            )
            OAuthConsoleLinkRow(
                label = "5. Create OAuth Client ID (choose Desktop app)",
                enabled = enabled,
                onClick = { onOpenUrl(GOOGLE_CLOUD_CREATE_OAUTH_CLIENT_URL) },
            )
            OutlinedTextField(
                value = clientIdInput,
                onValueChange = { clientIdInput = it },
                label = { Text("OAuth Client ID") },
                placeholder = { Text("xxxx.apps.googleusercontent.com") },
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = clientSecretInput,
                onValueChange = { clientSecretInput = it },
                label = { Text("Client Secret (required for Desktop app)") },
                placeholder = {
                    Text(
                        if (hasStoredClientSecret) {
                            "Saved — leave blank to keep existing"
                        } else {
                            "GOCSPX-..."
                        },
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    onSave(
                        clientIdInput.trim(),
                        clientSecretInput.trim().takeIf { it.isNotEmpty() },
                    )
                    clientSecretInput = ""
                },
                enabled = enabled,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Save OAuth Config")
            }
        }
    }
}

@Composable
private fun OAuthConsoleLinkRow(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun LinkSpreadsheetDialog(
    initialValue: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var input by remember(initialValue) { mutableStateOf(initialValue) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Link Google Sheet") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste a Google Sheet ID or full docs.google.com/spreadsheets/d/... URL.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Sheet ID or URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(input) },
                enabled = input.isNotBlank(),
            ) {
                Text("Link")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}

private fun formatLastSyncTime(
    lastBackupSuccessAtMs: Long,
    lastExportIso: String?,
): String? {
    if (lastBackupSuccessAtMs > 0L) {
        return runCatching {
            val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())
            Instant.ofEpochMilli(lastBackupSuccessAtMs)
                .atZone(ZoneId.systemDefault())
                .format(formatter)
        }.getOrNull()
    }
    return lastExportIso?.takeIf { it.isNotBlank() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DryRunDiffPreviewCard(
    diff: SyncDiffPreview,
    conflictResolutions: Map<String, ConflictResolution>,
    isBusy: Boolean,
    onSetConflictResolution: (String, ConflictResolution) -> Unit,
    onConfirmApply: () -> Unit,
    onCancel: () -> Unit,
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Dry-Run Restore Preview (${diff.sourceFormat.name})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DiffCountPill("New", diff.newItems.size)
                DiffCountPill("Edited", diff.editedItems.size)
                DiffCountPill("Deleted", diff.deletedItems.size)
                DiffCountPill("Conflicts", diff.conflicts.size, highlight = diff.hasConflicts)
                DiffCountPill("Tags", diff.tagChangesCount)
                if (diff.reviewChangesCount > 0) {
                    DiffCountPill("Review marks", diff.reviewChangesCount)
                }
                if (diff.missingMediaIds.isNotEmpty()) {
                    DiffCountPill("Missing Media", diff.missingMediaIds.size, highlight = true)
                }
            }

            if (diff.isEmpty) {
                Text(
                    text = "Already up to date — no remote changes to apply.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val warnedItems = (diff.newItems + diff.editedItems + diff.conflicts)
                .filter { !it.validationWarning.isNullOrBlank() }
            if (warnedItems.isNotEmpty()) {
                HorizontalDivider()
                Text(
                    text = "Validation Warnings (${warnedItems.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error,
                )
                warnedItems.take(5).forEach { item ->
                    Text(
                        text = "• ${item.diffKey}: ${item.validationWarning}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (diff.hasConflicts) {
                HorizontalDivider()
                Text(
                    text = "Resolve Conflicts (${diff.conflicts.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                diff.conflicts.forEach { conflict ->
                    ConflictResolutionItem(
                        conflict = conflict,
                        selectedResolution = conflictResolutions[conflict.diffKey]
                            ?: ConflictResolution.KEEP_PHONE,
                        enabled = !isBusy,
                        onSelect = { resolution ->
                            onSetConflictResolution(conflict.diffKey, resolution)
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = onConfirmApply,
                    enabled = !isBusy && !diff.isEmpty,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Apply Restore")
                }
            }
        }
    }
}

@Composable
private fun DiffCountPill(
    label: String,
    count: Int,
    highlight: Boolean = false,
) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (highlight) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (highlight) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = "$label: $count",
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConflictResolutionItem(
    conflict: EntryDiffItem,
    selectedResolution: ConflictResolution,
    enabled: Boolean,
    onSelect: (ConflictResolution) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Entry ${conflict.diffKey}",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Phone: ${conflict.localEntry?.entry?.bodyRaw?.take(120) ?: "(deleted)"}",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val remoteSummary = when {
                conflict.remoteRow == null -> "(missing)"
                conflict.remoteRow!!.deleted -> "(deleted remotely)"
                else -> conflict.remoteRow!!.bodyRaw.take(120)
            }
            Text(
                text = "Sheet: $remoteSummary",
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ResolutionChip(
                    label = "Keep Phone",
                    selected = selectedResolution == ConflictResolution.KEEP_PHONE,
                    enabled = enabled,
                    onClick = { onSelect(ConflictResolution.KEEP_PHONE) },
                )
                ResolutionChip(
                    label = "Keep Sheet",
                    selected = selectedResolution == ConflictResolution.KEEP_SHEET,
                    enabled = enabled,
                    onClick = { onSelect(ConflictResolution.KEEP_SHEET) },
                )
                ResolutionChip(
                    label = "Keep Both",
                    selected = selectedResolution == ConflictResolution.KEEP_BOTH,
                    enabled = enabled,
                    onClick = { onSelect(ConflictResolution.KEEP_BOTH) },
                )
            }
        }
    }
}

@Composable
private fun ResolutionChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        label = { Text(label) },
    )
}

private fun launchInCustomTab(
    context: Context,
    url: String,
    toolbarColorArgb: Int,
    hideShareAction: Boolean = false,
): Boolean {
    val parsedUri = Uri.parse(url)
    val builder = CustomTabsIntent.Builder()
        .setShowTitle(true)
        .setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM)
        .setDefaultColorSchemeParams(
            CustomTabColorSchemeParams.Builder()
                .setToolbarColor(toolbarColorArgb)
                .build(),
        )
    if (hideShareAction) {
        builder.setShareState(CustomTabsIntent.SHARE_STATE_OFF)
    }
    val customTabsIntent = builder.build()
    if (context !is Activity) {
        customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        customTabsIntent.launchUrl(context, parsedUri)
        true
    }.getOrDefault(false)
}

private const val MIME_CSV = "text/csv"
private const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
private const val MIME_ZIP = "application/zip"

private const val GOOGLE_CLOUD_ENABLE_SHEETS_API_URL =
    "https://console.cloud.google.com/apis/library/sheets.googleapis.com"
private const val GOOGLE_CLOUD_ENABLE_DRIVE_API_URL =
    "https://console.cloud.google.com/apis/library/drive.googleapis.com"
private const val GOOGLE_CLOUD_OAUTH_AUDIENCE_URL =
    "https://console.cloud.google.com/auth/audience"
private const val GOOGLE_CLOUD_OAUTH_DATA_ACCESS_URL =
    "https://console.cloud.google.com/auth/scopes"
private const val GOOGLE_CLOUD_CREATE_OAUTH_CLIENT_URL =
    "https://console.cloud.google.com/apis/credentials/oauthclient"
private const val GOOGLE_SHEETS_OPEN_PREFIX =
    "https://docs.google.com/spreadsheets/d/"
