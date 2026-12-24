// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.github.k8242.threadlog.core.parser.DefaultLeafDisambiguator
import java.io.File
import java.lang.reflect.Proxy
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CompanionForegroundServiceTest {

    private val authManager = CompanionAuthManager()
    private val httpServer = CompanionHttpServer(
        apiHandler = CompanionApiHandler(
            entryRepository = unused(),
            tagRepository = unused(),
            bookmarkRepository = unused(),
            searchRepository = unused(),
            settingsRepository = unused(),
            mediaStorage = unused(),
            mediaCompressor = unused(),
            bookmarkTitleScheduler = unused(),
            autoTagScheduler = unused(),
            leafDisambiguator = DefaultLeafDisambiguator(),
            authManager = authManager,
            assetProvider = CompanionAssetProvider { null },
            thumbnailCacheDir = File("unused"),
        ),
        authManager = authManager,
        entryRepository = unused(),
    )
    private val manager = CompanionServerManager(
        context = ApplicationProvider.getApplicationContext<Context>(),
        httpServer = httpServer,
        authManager = authManager,
        lanNetworkResolver = LanNetworkResolver(),
    )

    @After
    fun tearDown() {
        httpServer.stop()
    }

    @Test
    fun onTimeout_stopsServerAndServiceAndTellsTheUserWhy() {
        manager.startServer(requestedPort = 0)
        assertThat(httpServer.isRunning).isTrue()
        // Not calling create(): Hilt injection in onCreate needs the real application class.
        val service = Robolectric.buildService(CompanionForegroundService::class.java).get()
        service.serverManager = manager

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        assertThat(httpServer.isRunning).isFalse()
        assertThat(shadowOf(service).isStoppedBySelf).isTrue()
        assertThat(manager.state.value.isRunning).isFalse()
        assertThat(manager.state.value.errorMessage)
            .isEqualTo(CompanionForegroundService.TIMEOUT_MESSAGE)
    }

    /** A dependency this test never reaches; any call on it fails. */
    private inline fun <reified T : Any> unused(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, method, _ -> error("Unexpected call to ${method.name}") } as T
}
