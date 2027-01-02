// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.core.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.k8242.threadlog.core.data.local.ThreadLogDatabase
import io.github.k8242.threadlog.core.data.local.ThreadLogDatabaseCallback
import io.github.k8242.threadlog.core.data.local.fts.FtsIndexManager
import io.github.k8242.threadlog.core.data.repository.DefaultAutoTagRuleRepository
import io.github.k8242.threadlog.core.data.repository.DefaultBackupDataGateway
import io.github.k8242.threadlog.core.data.repository.DefaultBookmarkRepository
import io.github.k8242.threadlog.core.data.repository.DefaultEntryRepository
import io.github.k8242.threadlog.core.data.repository.DefaultSearchRepository
import io.github.k8242.threadlog.core.data.repository.DefaultTagRepository
import io.github.k8242.threadlog.core.data.repository.EntryHydrator
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.UserSettings
import io.github.k8242.threadlog.core.model.WeekStart
import io.github.k8242.threadlog.core.model.contract.SettingsRepository
import io.github.k8242.threadlog.core.parser.DefaultDateWeekCalculator
import io.github.k8242.threadlog.core.parser.DefaultMessageParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

internal class TestDataGraph(
    val database: ThreadLogDatabase,
    val ftsIndexManager: FtsIndexManager,
    val hydrator: EntryHydrator,
    val entryRepository: DefaultEntryRepository,
    val tagRepository: DefaultTagRepository,
    val bookmarkRepository: DefaultBookmarkRepository,
    val searchRepository: DefaultSearchRepository,
    val autoTagRuleRepository: DefaultAutoTagRuleRepository,
    val backupDataGateway: DefaultBackupDataGateway,
    val settingsRepository: FakeDayStartSettings,
) {
    fun close() {
        database.close()
    }
}

/** In-memory settings, of which the repositories under test only use the day start hour. */
internal class FakeDayStartSettings : SettingsRepository {
    private val state = MutableStateFlow(UserSettings())
    override val settings: Flow<UserSettings> = state
    override suspend fun getSettings(): UserSettings = state.value
    override suspend fun setDayStartHour(hour: Int) {
        state.value = state.value.copy(dayStartHour = hour)
    }
    override suspend fun setWeekStart(weekStart: WeekStart) = Unit
    override suspend fun setOfflineOnlyLinks(enabled: Boolean) = Unit
    override suspend fun setShowHiddenAutoTagsInChat(show: Boolean) = Unit
    override suspend fun setScheduledBackupCadence(cadence: BackupCadence) = Unit
    override suspend fun updateSyncLinks(spreadsheetId: String?, mediaFolderId: String?, lastExportIso: String?) = Unit
}

internal object TestDatabaseFactory {
    private val stubContext: Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
    }

    fun createGraph(): TestDataGraph {
        val db = Room.inMemoryDatabaseBuilder(
            context = stubContext,
            klass = ThreadLogDatabase::class.java,
        )
            .setDriver(BundledSQLiteDriver())
            .setQueryCoroutineContext(Dispatchers.IO)
            .addMigrations(
                ThreadLogDatabase.MIGRATION_1_2,
                ThreadLogDatabase.MIGRATION_2_3,
                ThreadLogDatabase.MIGRATION_3_4,
                ThreadLogDatabase.MIGRATION_4_5,
            )
            .addCallback(ThreadLogDatabaseCallback())
            .build()

        val messageParser = DefaultMessageParser()
        val dateWeekCalculator = DefaultDateWeekCalculator()
        val settingsRepository = FakeDayStartSettings()

        val ftsIndexManager = FtsIndexManager(
            database = db,
            entryDao = db.entryDao(),
            tagDao = db.tagDao(),
        )
        val hydrator = EntryHydrator(
            entryDao = db.entryDao(),
            tagDao = db.tagDao(),
            bookmarkDao = db.bookmarkDao(),
            attachmentDao = db.attachmentDao(),
        )
        val entryRepository = DefaultEntryRepository(
            database = db,
            entryDao = db.entryDao(),
            tagDao = db.tagDao(),
            bookmarkDao = db.bookmarkDao(),
            attachmentDao = db.attachmentDao(),
            ftsIndexManager = ftsIndexManager,
            hydrator = hydrator,
            messageParser = messageParser,
            dateWeekCalculator = dateWeekCalculator,
            settingsRepository = settingsRepository,
        )
        val tagRepository = DefaultTagRepository(
            database = db,
            entryDao = db.entryDao(),
            tagDao = db.tagDao(),
            ftsIndexManager = ftsIndexManager,
            hydrator = hydrator,
        )
        val bookmarkRepository = DefaultBookmarkRepository(
            database = db,
            bookmarkDao = db.bookmarkDao(),
            hydrator = hydrator,
        )
        val searchRepository = DefaultSearchRepository(
            database = db,
            entryDao = db.entryDao(),
            tagDao = db.tagDao(),
            ftsIndexManager = ftsIndexManager,
        )
        val autoTagRuleRepository = DefaultAutoTagRuleRepository(
            autoTagRuleDao = db.autoTagRuleDao(),
        )
        val backupDataGateway = DefaultBackupDataGateway(
            database = db,
            entryDao = db.entryDao(),
            tagDao = db.tagDao(),
            bookmarkDao = db.bookmarkDao(),
            attachmentDao = db.attachmentDao(),
            syncStateDao = db.syncStateDao(),
            ftsIndexManager = ftsIndexManager,
            hydrator = hydrator,
            messageParser = messageParser,
            dateWeekCalculator = dateWeekCalculator,
            settingsRepository = settingsRepository,
        )

        return TestDataGraph(
            database = db,
            ftsIndexManager = ftsIndexManager,
            hydrator = hydrator,
            entryRepository = entryRepository,
            tagRepository = tagRepository,
            bookmarkRepository = bookmarkRepository,
            searchRepository = searchRepository,
            autoTagRuleRepository = autoTagRuleRepository,
            backupDataGateway = backupDataGateway,
            settingsRepository = settingsRepository,
        )
    }
}
