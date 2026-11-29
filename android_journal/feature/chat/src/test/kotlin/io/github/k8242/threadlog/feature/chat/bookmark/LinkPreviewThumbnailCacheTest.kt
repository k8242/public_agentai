// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.bookmark

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class LinkPreviewThumbnailCacheTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var cacheRoot: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        cacheRoot = tempFolder.newFolder("cache_root")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `downloads image caches to disk and serves subsequent calls from cache without network`() = runTest {
        val payload = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png; charset=binary")
                .setBody(Buffer().write(payload)),
        )

        val cache = LinkPreviewThumbnailCache(cacheRootDir = cacheRoot, okHttpClient = client)
        val imageUrl = server.url("/thumb.png").toString()

        val firstPath = cache.fetchAndCacheThumbnail(imageUrl)
        assertThat(firstPath).isNotNull()
        val cachedFile = File(firstPath!!)
        assertThat(cachedFile.exists()).isTrue()
        assertThat(cachedFile.name).endsWith(".png")
        assertThat(cachedFile.parentFile?.name).isEqualTo(LinkPreviewThumbnailCache.CACHE_DIR_NAME)
        assertThat(cachedFile.readBytes()).isEqualTo(payload)
        assertThat(server.requestCount).isEqualTo(1)

        // Ensure no leftover .tmp files exist
        val tmpFiles = cachedFile.parentFile!!.listFiles { f -> f.name.endsWith(".tmp") }
        assertThat(tmpFiles).isEmpty()

        // Second call should be a pure disk cache hit with zero additional HTTP requests
        val secondPath = cache.fetchAndCacheThumbnail(imageUrl)
        assertThat(secondPath).isEqualTo(firstPath)
        assertThat(server.requestCount).isEqualTo(1)
    }

    @Test
    fun `rejects svg and non-image mime types`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/svg+xml")
                .setBody("<svg xmlns='http://www.w3.org/2000/svg'></svg>"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html>Not an image</html>"),
        )

        val cache = LinkPreviewThumbnailCache(cacheRootDir = cacheRoot, okHttpClient = client)

        assertThat(cache.fetchAndCacheThumbnail(server.url("/icon.svg").toString())).isNull()
        assertThat(cache.fetchAndCacheThumbnail(server.url("/page.html").toString())).isNull()
        assertThat(File(cacheRoot, LinkPreviewThumbnailCache.CACHE_DIR_NAME).listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `rejects oversized images exceeding 2 MiB both by header and streaming body`() = runTest {
        val oversized = ByteArray((LinkPreviewThumbnailCache.MAX_DOWNLOAD_BYTES + 1024).toInt()) { 0x42 }
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/jpeg")
                .setBody(Buffer().write(oversized)),
        )
        // Chunked response without Content-Length exceeding MAX_DOWNLOAD_BYTES
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/webp")
                .setChunkedBody(Buffer().write(oversized), 16 * 1024),
        )

        val cache = LinkPreviewThumbnailCache(cacheRootDir = cacheRoot, okHttpClient = client)

        assertThat(cache.fetchAndCacheThumbnail(server.url("/huge.jpg").toString())).isNull()
        assertThat(cache.fetchAndCacheThumbnail(server.url("/huge-chunked.webp").toString())).isNull()
        assertThat(File(cacheRoot, LinkPreviewThumbnailCache.CACHE_DIR_NAME).listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun `rejects non-2xx responses and non-http schemes`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "image/jpeg")
                .setBody("not found"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(500)
                .setHeader("Content-Type", "image/jpeg")
                .setBody("error"),
        )

        val cache = LinkPreviewThumbnailCache(cacheRootDir = cacheRoot, okHttpClient = client)

        assertThat(cache.fetchAndCacheThumbnail(server.url("/missing.jpg").toString())).isNull()
        assertThat(cache.fetchAndCacheThumbnail(server.url("/error.jpg").toString())).isNull()
        assertThat(cache.fetchAndCacheThumbnail("file:///etc/passwd")).isNull()
        assertThat(cache.fetchAndCacheThumbnail("data:image/png;base64,AA==")).isNull()
        assertThat(cache.fetchAndCacheThumbnail("javascript:alert(1)")).isNull()
    }

    @Test
    fun `evicts oldest files by lastModified when cache exceeds maxCacheBytes`() = runTest {
        // Max cache = 1000 bytes; each image is 400 bytes -> at most 2 files can remain after 3rd insert.
        val cache = LinkPreviewThumbnailCache(
            cacheRootDir = cacheRoot,
            okHttpClient = client,
            maxCacheBytes = 1_000L,
        )
        val body400 = ByteArray(400) { 0x11 }
        repeat(3) {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "image/jpeg")
                    .setBody(Buffer().write(body400)),
            )
        }

        val url1 = server.url("/img1.jpg").toString()
        val url2 = server.url("/img2.jpg").toString()
        val url3 = server.url("/img3.jpg").toString()

        val file1 = File(cache.fetchAndCacheThumbnail(url1)!!)
        file1.setLastModified(1_000L)

        val file2 = File(cache.fetchAndCacheThumbnail(url2)!!)
        file2.setLastModified(2_000L)

        // Touch file1 via cache hit so file2 becomes the oldest LRU entry!
        assertThat(cache.fetchAndCacheThumbnail(url1)).isEqualTo(file1.absolutePath)
        file1.setLastModified(3_000L)

        // Adding file3 pushes total to 1200 > 1000 -> file2 (mtime 2000) must be evicted.
        val file3 = File(cache.fetchAndCacheThumbnail(url3)!!)

        assertThat(file2.exists()).isFalse()
        assertThat(file1.exists()).isTrue()
        assertThat(file3.exists()).isTrue()
        val cacheDir = File(cacheRoot, LinkPreviewThumbnailCache.CACHE_DIR_NAME)
        val totalRemaining = cacheDir.listFiles().orEmpty().sumOf { it.length() }
        assertThat(totalRemaining).isAtMost(1_000L)
    }
}
