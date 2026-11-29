// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.app.ui.settings.BackupCadenceChipOrder
import io.github.k8242.threadlog.app.ui.settings.backupCadenceLabel
import io.github.k8242.threadlog.core.model.BackupCadence
import io.github.k8242.threadlog.core.model.UserSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppSmokeTest {

    @Test
    fun buildConfig_googleWebClientId_defaultsToEmptyWhenUnconfigured() {
        assertThat(BuildConfig.GOOGLE_WEB_CLIENT_ID).isNotNull()
        if (System.getenv("GOOGLE_WEB_CLIENT_ID").isNullOrBlank()) {
            assertThat(BuildConfig.GOOGLE_WEB_CLIENT_ID).isEmpty()
        }
    }

    @Test
    fun manifest_exposesUpstreamAttributionMetadata() {
        val app = RuntimeEnvironment.getApplication()
        val appInfo = app.packageManager.getApplicationInfo(
            app.packageName,
            PackageManager.GET_META_DATA,
        )
        val meta = appInfo.metaData
        assertThat(meta.getString("io.github.k8242.threadlog.upstream"))
            .isEqualTo("https://github.com/k8242/public_agentai")
        assertThat(meta.getString("io.github.k8242.threadlog.license")).isEqualTo("MIT")
        assertThat(meta.getString("io.github.k8242.threadlog.author")).isEqualTo("k8242")
    }

    @Test
    fun manifest_configuresBackupExclusionRulesAndOAuthRedirectOnMainActivity() {
        val app = RuntimeEnvironment.getApplication()
        app.resources.getXml(R.xml.data_extraction_rules).also { parser ->
            assertThat(parser).isNotNull()
            parser.close()
        }
        app.resources.getXml(R.xml.backup_rules).also { parser ->
            assertThat(parser).isNotNull()
            parser.close()
        }

        val redirectIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("io.github.k8242.threadlog:/oauth2redirect?code=sample"),
        ).addCategory(Intent.CATEGORY_BROWSABLE)
        val resolved = app.packageManager.resolveActivity(redirectIntent, 0)
        assertThat(resolved).isNotNull()
        assertThat(resolved!!.activityInfo.name).isEqualTo(MainActivity::class.java.name)
        assertThat(resolved.activityInfo.launchMode).isEqualTo(ActivityInfo.LAUNCH_SINGLE_TOP)
    }

    @Test
    fun application_implementsWorkManagerConfigurationProviderWithHiltWorkerFactory() {
        val app = RuntimeEnvironment.getApplication()
        assertThat(app).isInstanceOf(ThreadLogApplication::class.java)
        assertThat(app).isInstanceOf(Configuration.Provider::class.java)

        val config = (app as Configuration.Provider).workManagerConfiguration
        assertThat(config.workerFactory).isInstanceOf(HiltWorkerFactory::class.java)
    }

    @Test
    fun mainActivity_launchesUnderRobolectricSdk35() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertThat(activity).isNotNull()
        assertThat(activity.isFinishing).isFalse()
        controller.pause().stop().destroy()
    }

    @Test
    fun shouldEnqueueForegroundCatchUp_respectsSmartAndDailyThresholds() {
        val nowMs = 1_800_000_000_000L

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.SMART,
                    lastBackupSuccessAtMs = 0L,
                ),
                nowMs = nowMs,
            ),
        ).isTrue()

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.SMART,
                    lastBackupSuccessAtMs = nowMs - (54L * 60L * 1000L),
                ),
                nowMs = nowMs,
            ),
        ).isFalse()

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.SMART,
                    lastBackupSuccessAtMs = nowMs - (55L * 60L * 1000L),
                ),
                nowMs = nowMs,
            ),
        ).isTrue()

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.DAILY,
                    lastBackupSuccessAtMs = nowMs - (22L * 60L * 60L * 1000L),
                ),
                nowMs = nowMs,
            ),
        ).isFalse()

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.DAILY,
                    lastBackupSuccessAtMs = nowMs - (23L * 60L * 60L * 1000L),
                ),
                nowMs = nowMs,
            ),
        ).isTrue()

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.WEEKLY,
                    lastBackupSuccessAtMs = 0L,
                ),
                nowMs = nowMs,
            ),
        ).isFalse()

        assertThat(
            shouldEnqueueForegroundCatchUp(
                settings = UserSettings(
                    scheduledBackupCadence = BackupCadence.OFF,
                    lastBackupSuccessAtMs = 0L,
                ),
                nowMs = nowMs,
            ),
        ).isFalse()
    }

    @Test
    fun settingsBackupCadenceChips_placeSmartFirstAndCoverAllCadences() {
        assertThat(BackupCadenceChipOrder)
            .containsExactly(
                BackupCadence.SMART,
                BackupCadence.DAILY,
                BackupCadence.WEEKLY,
                BackupCadence.OFF,
            )
            .inOrder()
        assertThat(BackupCadenceChipOrder).containsExactlyElementsIn(BackupCadence.entries)
        assertThat(BackupCadenceChipOrder.map(::backupCadenceLabel))
            .containsExactly("Smart", "Daily", "Weekly", "Off")
            .inOrder()
    }
}
