// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CompanionDiModule {

    @Provides
    @Singleton
    fun provideCompanionAssetProvider(
        impl: AndroidCompanionAssetProvider,
    ): CompanionAssetProvider = impl

    @Provides
    @Singleton
    @Named(CompanionApiHandler.QUALIFIER_THUMBNAIL_CACHE_DIR)
    fun provideThumbnailCacheDir(
        @ApplicationContext context: Context,
    ): File = File(context.cacheDir, "link_previews")

    @Provides
    @Singleton
    @Named(CompanionApiHandler.QUALIFIER_APP_VERSION)
    fun provideCompanionAppVersion(
        @ApplicationContext context: Context,
    ): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: CompanionApiHandler.DEFAULT_APP_VERSION
}
