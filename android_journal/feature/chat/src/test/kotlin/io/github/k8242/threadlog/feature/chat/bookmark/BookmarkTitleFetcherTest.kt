// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.bookmark

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class BookmarkTitleFetcherTest {

    private lateinit var server: MockWebServer
    private lateinit var fetcher: BookmarkTitleFetcher

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()
        fetcher = BookmarkTitleFetcher(client)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `extracts title case-insensitively and collapses whitespace`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody(
                    """
                    <!doctype html>
                    <html>
                      <head>
                        <TITLE data-test="1">
                          ThreadLog   Journal
                          Architecture
                        </TITLE>
                      </head>
                      <body>Hello</body>
                    </html>
                    """.trimIndent(),
                ),
        )

        val title = fetcher.fetchTitle(server.url("/article").toString())

        assertThat(title).isEqualTo("ThreadLog Journal Architecture")
        val recorded = server.takeRequest()
        assertThat(recorded.getHeader("User-Agent")).contains("ThreadLog")
    }

    @Test
    fun `decodes named decimal and hex html entities without double decoding`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody(
                    "<html><head><title>Tom &amp; Jerry&#39;s &quot;Adventure&quot; &lt;1&gt; &#x27;ok&#x27; &#8212; &amp;lt;raw&amp;gt;</title></head></html>",
                ),
        )

        val title = fetcher.fetchTitle(server.url("/entities").toString())

        assertThat(title).isEqualTo("Tom & Jerry's \"Adventure\" <1> 'ok' \u2014 &lt;raw&gt;")
    }

    @Test
    fun `supports xhtml responses`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/xhtml+xml; charset=utf-8")
                .setBody("<html xmlns='http://www.w3.org/1999/xhtml'><head><title>XHTML Doc</title></head></html>"),
        )

        val title = fetcher.fetchTitle(server.url("/xhtml").toString())

        assertThat(title).isEqualTo("XHTML Doc")
    }

    @Test
    fun `ignores non-html content types`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody("""{"title": "<title>Should Not Parse</title>"}"""),
        )

        val title = fetcher.fetchTitle(server.url("/api/data").toString())

        assertThat(title).isNull()
    }

    @Test
    fun `ignores non-2xx responses such as 404`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><head><title>404 Not Found</title></head></html>"),
        )

        val title = fetcher.fetchTitle(server.url("/missing").toString())

        assertThat(title).isNull()
    }

    @Test
    fun `caps overly long titles to at most 160 characters`() = runTest {
        val longTitle = "A".repeat(250)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><head><title>$longTitle</title></head></html>"),
        )

        val title = fetcher.fetchTitle(server.url("/long").toString())

        assertThat(title).isNotNull()
        assertThat(title!!.length).isEqualTo(BookmarkTitleFetcher.MAX_TITLE_LENGTH)
    }

    @Test
    fun `bounded read returns null if title appears past 128 KiB`() = runTest {
        val padding = "x".repeat(BookmarkTitleFetcher.MAX_READ_BYTES + 1024)
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody("<html><head><!-- $padding --><title>Too Late</title></head></html>"),
        )

        val title = fetcher.fetchTitle(server.url("/huge").toString())

        assertThat(title).isNull()
    }

    @Test
    fun `returns null for invalid or non-http url`() = runTest {
        assertThat(fetcher.fetchTitle("not a url")).isNull()
        assertThat(fetcher.fetchTitle("ftp://example.com/file")).isNull()
        assertThat(fetcher.fetchTitle("javascript:alert(1)")).isNull()
        assertThat(fetcher.fetchMetadata("not a url")).isNull()
    }

    @Test
    fun `extracts full OpenGraph and Twitter Card metadata`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html; charset=utf-8")
                .setBody(
                    """
                    <!doctype html>
                    <html>
                      <head>
                        <title>Fallback HTML Title</title>
                        <meta property="og:title" content="OpenGraph &amp; Rich Preview Title" />
                        <meta property="og:description" content="A concise summary   with
                          multiple lines &amp; &#39;quotes&#39;." />
                        <meta property="og:site_name" content="ThreadLog Docs" />
                        <meta property="og:image" content="https://cdn.example.com/hero.jpg?w=1200&amp;q=80" />
                        <meta name="twitter:card" content="  Summary_Large_Image  " />
                      </head>
                      <body><p>Body</p></body>
                    </html>
                    """.trimIndent(),
                ),
        )

        val meta = fetcher.fetchMetadata(server.url("/post").toString())

        assertThat(meta).isNotNull()
        assertThat(meta!!.title).isEqualTo("OpenGraph & Rich Preview Title")
        assertThat(meta.description).isEqualTo("A concise summary with multiple lines & 'quotes'.")
        assertThat(meta.siteName).isEqualTo("ThreadLog Docs")
        assertThat(meta.imageUrl).isEqualTo("https://cdn.example.com/hero.jpg?w=1200&q=80")
        assertThat(meta.twitterCard).isEqualTo("summary_large_image")
        assertThat(meta.cachedThumbnailPath).isNull()
        assertThat(meta.fetchedAtMs).isGreaterThan(0L)
    }

    @Test
    fun `respects precedence for title description and image tags`() {
        val baseUrl = server.url("/articles/1")

        // og:image:secure_url beats og:image, og:image:url, twitter:image, twitter:image:src
        val secureImgHtml = """
            <html><head>
              <meta name="twitter:image:src" content="https://example.com/tw-src.png">
              <meta name="twitter:image" content="https://example.com/tw.png">
              <meta property="og:image:url" content="https://example.com/og-url.png">
              <meta property="og:image" content="https://example.com/og.png">
              <meta property="og:image:secure_url" content="https://secure.example.com/og-secure.png">
              <meta name="description" content="Standard meta description">
              <meta name="twitter:description" content="Twitter description">
              <meta property="og:description" content="OG description">
              <meta name="twitter:title" content="Twitter title">
              <meta property="og:title" content="OG title">
              <title>Plain HTML title</title>
            </head></html>
        """.trimIndent()
        val full = fetcher.extractMetadataFromHtml(secureImgHtml, baseUrl)!!
        assertThat(full.title).isEqualTo("OG title")
        assertThat(full.description).isEqualTo("OG description")
        assertThat(full.imageUrl).isEqualTo("https://secure.example.com/og-secure.png")

        // Twitter fallbacks when og:* missing
        val twitterOnlyHtml = """
            <html><head>
              <meta name="twitter:title" content="Twitter Fallback Title">
              <meta name="twitter:description" content="Twitter Fallback Desc">
              <meta name="twitter:image" content="/assets/tw-card.webp">
              <meta name="twitter:card" content="summary">
              <title>Plain HTML title</title>
            </head></html>
        """.trimIndent()
        val twitterMeta = fetcher.extractMetadataFromHtml(twitterOnlyHtml, baseUrl)!!
        assertThat(twitterMeta.title).isEqualTo("Twitter Fallback Title")
        assertThat(twitterMeta.description).isEqualTo("Twitter Fallback Desc")
        assertThat(twitterMeta.imageUrl).isEqualTo(server.url("/assets/tw-card.webp").toString())
        assertThat(twitterMeta.twitterCard).isEqualTo("summary")

        // Standard HTML <title> + meta[name=description] + twitter:image:src fallback
        val htmlFallback = """
            <html><head>
              <title>Plain HTML Title</title>
              <meta name="description" content="Standard Meta Description">
              <meta name="twitter:image:src" content="thumb.png">
            </head></html>
        """.trimIndent()
        val plainMeta = fetcher.extractMetadataFromHtml(htmlFallback, baseUrl)!!
        assertThat(plainMeta.title).isEqualTo("Plain HTML Title")
        assertThat(plainMeta.description).isEqualTo("Standard Meta Description")
        assertThat(plainMeta.imageUrl).isEqualTo(server.url("/articles/thumb.png").toString())
    }

    @Test
    fun `resolves relative og image url against final redirected response url`() = runTest {
        val redirectedTarget = server.url("/blog/2026/deep-dive/index.html")
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", redirectedTarget.toString()),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody(
                    """
                    <html><head>
                      <meta property="og:title" content="Redirected Article">
                      <meta property="og:image" content="images/cover.jpg">
                    </head></html>
                    """.trimIndent(),
                ),
        )

        val meta = fetcher.fetchMetadata(server.url("/short-link").toString())

        assertThat(meta).isNotNull()
        assertThat(meta!!.title).isEqualTo("Redirected Article")
        assertThat(meta.imageUrl).isEqualTo(server.url("/blog/2026/deep-dive/images/cover.jpg").toString())
    }

    @Test
    fun `rejects non-http image schemes and falls back to next valid image`() {
        val baseUrl = server.url("/page")

        val onlyUnsafeHtml = """
            <html><head>
              <meta property="og:title" content="Unsafe Images Only">
              <meta property="og:image:secure_url" content="data:image/png;base64,iVBORw0KGgo=">
              <meta property="og:image" content="javascript:alert(1)">
              <meta property="og:image:url" content="file:///etc/passwd">
              <meta name="twitter:image" content="ftp://files.example.com/a.jpg">
            </head></html>
        """.trimIndent()
        val unsafeMeta = fetcher.extractMetadataFromHtml(onlyUnsafeHtml, baseUrl)!!
        assertThat(unsafeMeta.title).isEqualTo("Unsafe Images Only")
        assertThat(unsafeMeta.imageUrl).isNull()

        val mixedHtml = """
            <html><head>
              <meta property="og:image" content="data:image/svg+xml,<svg/>">
              <meta name="twitter:image" content="/safe/preview.png">
            </head></html>
        """.trimIndent()
        val mixedMeta = fetcher.extractMetadataFromHtml(mixedHtml, baseUrl)!!
        assertThat(mixedMeta.imageUrl).isEqualTo(server.url("/safe/preview.png").toString())
    }

    @Test
    fun `handles arbitrary attribute ordering single quotes unquoted values and gt inside quotes`() {
        val baseUrl = server.url("/attrs")
        val html = """
            <html><head>
              <!-- <meta property="og:title" content="Commented Out Title"> -->
              <script>const s = '<meta property="og:title" content="Script Fake Title">';</script>
              <META content='Single > Quoted &quot;Title&quot;' PROPERTY=og:title>
              <meta content="Reversed order &amp; description" name="description" property="og:description" />
              <meta name=twitter:card content=summary/>
              <meta content='My Site' property='og:site_name'>
            </head></html>
        """.trimIndent()

        val meta = fetcher.extractMetadataFromHtml(html, baseUrl)

        assertThat(meta).isNotNull()
        assertThat(meta!!.title).isEqualTo("Single > Quoted \"Title\"")
        assertThat(meta.description).isEqualTo("Reversed order & description")
        assertThat(meta.twitterCard).isEqualTo("summary")
        assertThat(meta.siteName).isEqualTo("My Site")
    }

    @Test
    fun `stops reading early once closing head tag is seen`() = runTest {
        val hugeBodyAfterHead = " ".repeat(200 * 1024) +
            """<meta property="og:description" content="Late body tag should not be read">"""
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/html")
                .setBody(
                    """
                    <html>
                      <head>
                        <meta property="og:title" content="Captured Before Head End">
                      </HEAD>
                      <body>$hugeBodyAfterHead</body>
                    </html>
                    """.trimIndent(),
                ),
        )

        val meta = fetcher.fetchMetadata(server.url("/early-stop").toString())

        assertThat(meta).isNotNull()
        assertThat(meta!!.title).isEqualTo("Captured Before Head End")
        assertThat(meta.description).isNull()
    }

    @Test
    fun `caps description site name and twitter card lengths and returns null when empty`() {
        val baseUrl = server.url("/caps")
        val html = """
            <html><head>
              <meta property="og:description" content="${"D".repeat(450)}">
              <meta property="og:site_name" content="${"S".repeat(120)}">
              <meta name="twitter:card" content="${"C".repeat(60)}">
            </head></html>
        """.trimIndent()

        val meta = fetcher.extractMetadataFromHtml(html, baseUrl)!!
        assertThat(meta.description!!.length).isEqualTo(BookmarkTitleFetcher.MAX_DESCRIPTION_LENGTH)
        assertThat(meta.siteName!!.length).isEqualTo(BookmarkTitleFetcher.MAX_SITE_NAME_LENGTH)
        assertThat(meta.twitterCard!!.length).isEqualTo(BookmarkTitleFetcher.MAX_TWITTER_CARD_LENGTH)

        assertThat(fetcher.extractMetadataFromHtml("<html><head></head><body>Hello</body></html>", baseUrl)).isNull()
    }
}
