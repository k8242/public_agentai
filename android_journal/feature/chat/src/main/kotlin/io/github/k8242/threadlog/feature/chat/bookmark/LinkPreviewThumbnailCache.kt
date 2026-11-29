// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.bookmark

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.k8242.threadlog.feature.chat.di.ChatOkHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bounded on-disk LRU cache for OpenGraph / Twitter Card preview thumbnails.
 *
 * Thumbnails are stored under `<cacheRootDir>/link_previews/<sha256(imageUrl)>.<ext>`.
 * Only raster image MIME payloads (JPEG, PNG, WebP, GIF, AVIF) up to [MAX_DOWNLOAD_BYTES]
 * are accepted; SVG, non-2xx responses, oversized bodies, and I/O failures return `null`
 * so a bad thumbnail never prevents persisting text preview metadata.
 */
@Singleton
class LinkPreviewThumbnailCache internal constructor(
    cacheRootDir: File,
    private val okHttpClient: OkHttpClient,
    private val maxCacheBytes: Long = MAX_CACHE_BYTES,
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        @ChatOkHttpClient okHttpClient: OkHttpClient,
    ) : this(
        cacheRootDir = context.cacheDir,
        okHttpClient = okHttpClient,
        maxCacheBytes = MAX_CACHE_BYTES,
    )

    private val cacheDir: File = File(cacheRootDir, CACHE_DIR_NAME)
    private val cacheLock = Any()

    suspend fun fetchAndCacheThumbnail(imageUrl: String): String? = withContext(Dispatchers.IO) {
        val httpUrl = imageUrl.trim().toHttpUrlOrNull() ?: return@withContext null
        if (httpUrl.scheme != "http" && httpUrl.scheme != "https") {
            return@withContext null
        }

        val urlHash = sha256Hex(httpUrl.toString())

        // Fast-path cache hit: touch mtime for LRU and return without issuing any network call.
        findCachedFile(urlHash)?.let { cached ->
            cached.setLastModified(System.currentTimeMillis())
            return@withContext cached.absolutePath
        }

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", ACCEPT_HEADER)
            .get()
            .build()

        val call = okHttpClient.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext null
                }

                val body = response.body ?: return@withContext null
                val contentTypeHeader = response.header("Content-Type")
                    ?: body.contentType()?.toString()
                    ?: return@withContext null

                val extension = extensionForAllowedMime(contentTypeHeader) ?: return@withContext null

                val declaredLength = body.contentLength()
                if (declaredLength > MAX_DOWNLOAD_BYTES) {
                    return@withContext null
                }

                val bytes = readBoundedBytes(body.source(), MAX_DOWNLOAD_BYTES) ?: return@withContext null
                if (bytes.isEmpty()) {
                    return@withContext null
                }

                writeAtomicallyAndEvict(urlHash, extension, bytes)
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    internal fun evictIfNeeded(protectedFile: File? = null) {
        synchronized(cacheLock) {
            if (!cacheDir.isDirectory) return
            val files = cacheDir.listFiles()
                ?.filter { it.isFile && !it.name.endsWith(TMP_SUFFIX) }
                ?: return

            var totalBytes = files.sumOf { it.length() }
            if (totalBytes <= maxCacheBytes) return

            val sortedOldestFirst = files.sortedWith(
                compareBy<File> { it.lastModified() }.thenBy { it.name },
            )
            for (file in sortedOldestFirst) {
                if (totalBytes <= maxCacheBytes) break
                if (protectedFile != null && file.absolutePath == protectedFile.absolutePath) continue
                val fileSize = file.length()
                if (file.delete()) {
                    totalBytes -= fileSize
                }
            }
        }
    }

    private fun findCachedFile(urlHash: String): File? {
        if (!cacheDir.isDirectory) return null
        for (ext in CACHED_EXTENSIONS) {
            val candidate = File(cacheDir, "$urlHash.$ext")
            if (candidate.isFile && candidate.length() > 0L) {
                return candidate
            }
        }
        return null
    }

    private fun writeAtomicallyAndEvict(urlHash: String, extension: String, bytes: ByteArray): String? {
        if (!cacheDir.exists() && !cacheDir.mkdirs() && !cacheDir.isDirectory) {
            return null
        }

        val targetFile = File(cacheDir, "$urlHash.$extension")
        val tmpFile = File(cacheDir, "$urlHash.$extension.${System.nanoTime()}$TMP_SUFFIX")
        return try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            val renamed = synchronized(cacheLock) {
                if (targetFile.exists()) {
                    targetFile.delete()
                }
                tmpFile.renameTo(targetFile)
            }
            if (!renamed) {
                tmpFile.delete()
                return null
            }
            targetFile.setLastModified(System.currentTimeMillis())
            evictIfNeeded(protectedFile = targetFile)
            targetFile.absolutePath
        } catch (_: Exception) {
            tmpFile.delete()
            null
        }
    }

    private fun readBoundedBytes(source: BufferedSource, maxBytes: Long): ByteArray? {
        val out = ByteArrayOutputStream(8 * 1024)
        val buffer = Buffer()
        val limit = maxBytes + 1L
        var totalRead = 0L
        while (totalRead < limit) {
            val toRead = minOf(limit - totalRead, CHUNK_SIZE)
            val read = source.read(buffer, toRead)
            if (read == -1L) break
            val chunk = buffer.readByteArray()
            totalRead += chunk.size
            if (totalRead > maxBytes) {
                return null
            }
            out.write(chunk)
        }
        return out.toByteArray()
    }

    internal fun extensionForAllowedMime(contentType: String): String? {
        val mediaType = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        if (!mediaType.startsWith("image/")) return null
        if (mediaType == "image/svg+xml") return null
        return when (mediaType) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/avif" -> "avif"
            else -> null
        }
    }

    internal fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_DIGITS[v ushr 4]
            chars[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(chars)
    }

    companion object {
        const val CACHE_DIR_NAME = "link_previews"
        const val MAX_DOWNLOAD_BYTES = 2L * 1024L * 1024L // 2 MiB max single thumbnail download
        const val MAX_CACHE_BYTES = 32L * 1024L * 1024L // 32 MiB bounded LRU disk cache

        private const val CHUNK_SIZE = 8192L
        private const val TMP_SUFFIX = ".tmp"
        private const val USER_AGENT = "ThreadLog/1.0 (+https://threadlog.local; LinkPreviewThumbnailCache)"
        private const val ACCEPT_HEADER = "image/webp,image/jpeg,image/png,image/gif;q=0.8,*/*;q=0.1"
        private val CACHED_EXTENSIONS = listOf("webp", "jpg", "png", "gif", "avif")
        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
    }
}
