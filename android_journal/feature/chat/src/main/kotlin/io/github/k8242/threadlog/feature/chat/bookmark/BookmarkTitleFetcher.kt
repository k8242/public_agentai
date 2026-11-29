// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.chat.bookmark

import io.github.k8242.threadlog.core.model.LinkPreviewMetadata
import io.github.k8242.threadlog.feature.chat.di.ChatOkHttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import okio.BufferedSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fetches an HTTP/HTTPS web page with bounded size and timeout, and extracts rich OpenGraph,
 * Twitter Card, and HTML `<title>` link preview metadata.
 *
 * Network [IOException]s are propagated to callers (such as [BookmarkTitleWorker]) so transient
 * connectivity failures can be retried; non-HTML responses, non-2xx HTTP status codes, and
 * malformed URLs return `null`.
 */
@Singleton
class BookmarkTitleFetcher @Inject constructor(
    @ChatOkHttpClient private val okHttpClient: OkHttpClient,
) {

    @Throws(IOException::class)
    suspend fun fetchTitle(url: String): String? = fetchMetadata(url)?.title

    @Throws(IOException::class)
    suspend fun fetchMetadata(url: String): LinkPreviewMetadata? = withContext(Dispatchers.IO) {
        val httpUrl = url.trim().toHttpUrlOrNull() ?: return@withContext null
        if (httpUrl.scheme != "http" && httpUrl.scheme != "https") {
            return@withContext null
        }

        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.1")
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

                if (!isHtmlContentType(contentTypeHeader)) {
                    return@withContext null
                }

                val charset = body.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                val htmlSnippet = readBoundedText(body.source(), MAX_READ_BYTES, charset)
                extractMetadataFromHtml(htmlSnippet, response.request.url)
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        }
    }

    internal fun extractMetadataFromHtml(html: String, baseUrl: HttpUrl?): LinkPreviewMetadata? {
        val meta = parseMetaTags(html)

        val title = firstCleanMetaValue(meta, TITLE_META_KEYS, MAX_TITLE_LENGTH)
            ?: extractTitleFromHtml(html)

        val description = firstCleanMetaValue(meta, DESCRIPTION_META_KEYS, MAX_DESCRIPTION_LENGTH)
        val siteName = firstCleanMetaValue(meta, SITE_NAME_META_KEYS, MAX_SITE_NAME_LENGTH)
        val twitterCard = firstCleanMetaValue(meta, TWITTER_CARD_META_KEYS, MAX_TWITTER_CARD_LENGTH)
            ?.lowercase(Locale.ROOT)
        val imageUrl = firstValidImageUrl(meta, IMAGE_META_KEYS, baseUrl)

        if (title == null && description == null && siteName == null && twitterCard == null && imageUrl == null) {
            return null
        }

        return LinkPreviewMetadata(
            title = title,
            description = description,
            siteName = siteName,
            twitterCard = twitterCard,
            imageUrl = imageUrl,
            cachedThumbnailPath = null,
            fetchedAtMs = System.currentTimeMillis(),
        )
    }

    internal fun extractTitleFromHtml(html: String): String? {
        val match = TITLE_TAG_REGEX.find(html) ?: return null
        val rawTitle = match.groupValues.getOrNull(1) ?: return null
        return cleanText(rawTitle, MAX_TITLE_LENGTH)
    }

    internal fun decodeHtmlEntities(input: String): String {
        if (!input.contains('&')) return input
        return HTML_ENTITY_REGEX.replace(input) { match ->
            val hexValue = match.groupValues[1]
            val decValue = match.groupValues[2]
            val namedValue = match.groupValues[3]
            when {
                hexValue.isNotEmpty() -> codePointToString(hexValue.toIntOrNull(16)) ?: match.value
                decValue.isNotEmpty() -> codePointToString(decValue.toIntOrNull(10)) ?: match.value
                namedValue.isNotEmpty() -> NAMED_ENTITIES[namedValue.lowercase(Locale.ROOT)] ?: match.value
                else -> match.value
            }
        }
    }

    private fun parseMetaTags(html: String): Map<String, List<String>> {
        val metaValues = LinkedHashMap<String, MutableList<String>>()
        val len = html.length
        var i = 0
        while (i < len) {
            val lt = html.indexOf('<', i)
            if (lt == -1) break

            // Skip HTML comments <!-- ... -->
            if (lt + 3 < len && html[lt + 1] == '!' && html[lt + 2] == '-' && html[lt + 3] == '-') {
                val endComment = html.indexOf("-->", lt + 4)
                i = if (endComment == -1) len else endComment + 3
                continue
            }

            // Skip raw-text <script> and <style> elements
            if (matchesTagOpen(html, lt, "script")) {
                i = findClosingTagEnd(html, lt + 7, "script")
                continue
            }
            if (matchesTagOpen(html, lt, "style")) {
                i = findClosingTagEnd(html, lt + 6, "style")
                continue
            }

            if (matchesTagOpen(html, lt, "meta")) {
                var pos = lt + 5
                val attrs = HashMap<String, String>(4)
                while (pos < len) {
                    while (pos < len && (html[pos].isWhitespace() || html[pos] == '/')) {
                        pos++
                    }
                    if (pos >= len) break
                    if (html[pos] == '>') {
                        pos++
                        break
                    }

                    val nameStart = pos
                    while (
                        pos < len &&
                        !html[pos].isWhitespace() &&
                        html[pos] != '=' &&
                        html[pos] != '>' &&
                        html[pos] != '/'
                    ) {
                        pos++
                    }
                    val attrName = html.substring(nameStart, pos).lowercase(Locale.ROOT)

                    while (pos < len && html[pos].isWhitespace()) {
                        pos++
                    }

                    var attrValue = ""
                    if (pos < len && html[pos] == '=') {
                        pos++
                        while (pos < len && html[pos].isWhitespace()) {
                            pos++
                        }
                        if (pos < len && (html[pos] == '"' || html[pos] == '\'')) {
                            val quote = html[pos]
                            pos++
                            val valueStart = pos
                            val closeQuote = html.indexOf(quote, pos)
                            if (closeQuote == -1) {
                                attrValue = html.substring(valueStart)
                                pos = len
                            } else {
                                attrValue = html.substring(valueStart, closeQuote)
                                pos = closeQuote + 1
                            }
                        } else {
                            val valueStart = pos
                            while (pos < len && !html[pos].isWhitespace() && html[pos] != '>') {
                                pos++
                            }
                            var rawVal = html.substring(valueStart, pos)
                            if (
                                pos < len &&
                                html[pos] == '>' &&
                                rawVal.endsWith("/") &&
                                !rawVal.startsWith("http://", ignoreCase = true) &&
                                !rawVal.startsWith("https://", ignoreCase = true)
                            ) {
                                rawVal = rawVal.dropLast(1)
                            }
                            attrValue = rawVal
                        }
                    }

                    if (attrName.isNotEmpty() && !attrs.containsKey(attrName)) {
                        attrs[attrName] = attrValue
                    }
                }

                val content = attrs["content"]
                if (content != null) {
                    val propKey = attrs["property"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                    val nameKey = attrs["name"]?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                    if (propKey != null) {
                        metaValues.getOrPut(propKey) { mutableListOf() }.add(content)
                    }
                    if (nameKey != null && nameKey != propKey) {
                        metaValues.getOrPut(nameKey) { mutableListOf() }.add(content)
                    }
                }
                i = pos
                continue
            }

            i = lt + 1
        }
        return metaValues
    }

    private fun matchesTagOpen(html: String, ltIndex: Int, tagName: String): Boolean {
        val afterTag = ltIndex + 1 + tagName.length
        if (afterTag > html.length) return false
        if (!html.regionMatches(ltIndex + 1, tagName, 0, tagName.length, ignoreCase = true)) {
            return false
        }
        if (afterTag == html.length) return true
        val next = html[afterTag]
        return next.isWhitespace() || next == '>' || next == '/'
    }

    private fun findClosingTagEnd(html: String, startIndex: Int, tagName: String): Int {
        val len = html.length
        val openEnd = html.indexOf('>', startIndex)
        if (openEnd == -1) return len
        var pos = openEnd + 1
        val closePrefix = "</$tagName"
        while (pos < len) {
            val found = html.indexOf(closePrefix, pos, ignoreCase = true)
            if (found == -1) return len
            val after = found + closePrefix.length
            if (after < len && (html[after] == '>' || html[after].isWhitespace())) {
                val endGt = html.indexOf('>', after)
                return if (endGt == -1) len else endGt + 1
            }
            pos = after
        }
        return len
    }

    private fun firstCleanMetaValue(
        meta: Map<String, List<String>>,
        keys: List<String>,
        maxLength: Int,
    ): String? {
        for (key in keys) {
            val candidates = meta[key] ?: continue
            for (raw in candidates) {
                val cleaned = cleanText(raw, maxLength)
                if (cleaned != null) return cleaned
            }
        }
        return null
    }

    private fun firstValidImageUrl(
        meta: Map<String, List<String>>,
        keys: List<String>,
        baseUrl: HttpUrl?,
    ): String? {
        for (key in keys) {
            val candidates = meta[key] ?: continue
            for (raw in candidates) {
                val decoded = decodeHtmlEntities(raw).trim()
                if (decoded.isEmpty()) continue
                val resolved = resolveHttpImageUrl(decoded, baseUrl)
                if (resolved != null) return resolved
            }
        }
        return null
    }

    private fun resolveHttpImageUrl(rawImage: String, baseUrl: HttpUrl?): String? {
        val schemeMatch = EXPLICIT_SCHEME_REGEX.find(rawImage)
        if (schemeMatch != null) {
            val scheme = schemeMatch.groupValues[1].lowercase(Locale.ROOT)
            if (scheme != "http" && scheme != "https") {
                return null
            }
        }
        val resolved = baseUrl?.resolve(rawImage) ?: rawImage.toHttpUrlOrNull() ?: return null
        return if (resolved.scheme == "http" || resolved.scheme == "https") {
            resolved.toString()
        } else {
            null
        }
    }

    private fun cleanText(raw: String, maxLength: Int): String? {
        val decoded = decodeHtmlEntities(raw)
        val collapsed = WHITESPACE_REGEX.replace(decoded, " ").trim()
        if (collapsed.isEmpty()) return null
        return if (collapsed.length > maxLength) {
            collapsed.take(maxLength).trimEnd()
        } else {
            collapsed
        }
    }

    private fun codePointToString(codePoint: Int?): String? {
        if (codePoint == null || !Character.isValidCodePoint(codePoint)) return null
        return String(Character.toChars(codePoint))
    }

    private fun isHtmlContentType(contentType: String): Boolean {
        val mediaType = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return mediaType == "text/html" || mediaType == "application/xhtml+xml"
    }

    private fun readBoundedText(source: BufferedSource, maxBytes: Int, charset: Charset): String {
        val out = ByteArrayOutputStream(minOf(maxBytes, 8 * 1024))
        val buffer = Buffer()
        val tail = ByteArray(HEAD_SCAN_TAIL_BYTES)
        var tailLen = 0
        var remaining = maxBytes.toLong()
        while (remaining > 0L) {
            val read = source.read(buffer, minOf(remaining, CHUNK_SIZE))
            if (read == -1L) break
            val bytes = buffer.readByteArray()
            out.write(bytes)
            remaining -= bytes.size

            if (containsClosingHeadTag(tail, tailLen, bytes)) {
                break
            }

            // Update rolling tail window for boundary-spanning </head> detection
            tailLen = updateRollingTail(tail, tailLen, bytes)
        }
        return out.toByteArray().toString(charset)
    }

    private fun containsClosingHeadTag(
        prevTail: ByteArray,
        prevTailLen: Int,
        chunk: ByteArray,
    ): Boolean {
        val totalLen = prevTailLen + chunk.size
        fun byteAt(idx: Int): Int =
            if (idx < prevTailLen) {
                prevTail[idx].toInt() and 0xFF
            } else {
                chunk[idx - prevTailLen].toInt() and 0xFF
            }

        var i = 0
        while (i + 6 < totalLen) {
            if (
                byteAt(i) == '<'.code &&
                byteAt(i + 1) == '/'.code &&
                (byteAt(i + 2) or 0x20) == 'h'.code &&
                (byteAt(i + 3) or 0x20) == 'e'.code &&
                (byteAt(i + 4) or 0x20) == 'a'.code &&
                (byteAt(i + 5) or 0x20) == 'd'.code
            ) {
                var j = i + 6
                while (j < totalLen && isAsciiWhitespace(byteAt(j))) {
                    j++
                }
                if (j < totalLen && byteAt(j) == '>'.code) {
                    return true
                }
            }
            i++
        }
        return false
    }

    private fun updateRollingTail(tail: ByteArray, prevTailLen: Int, chunk: ByteArray): Int {
        val maxTail = tail.size
        if (chunk.size >= maxTail) {
            System.arraycopy(chunk, chunk.size - maxTail, tail, 0, maxTail)
            return maxTail
        }
        val combinedLen = prevTailLen + chunk.size
        val keepFromPrev = (maxTail - chunk.size).coerceAtMost(prevTailLen)
        val dropFromPrev = prevTailLen - keepFromPrev
        if (keepFromPrev > 0 && dropFromPrev > 0) {
            System.arraycopy(tail, dropFromPrev, tail, 0, keepFromPrev)
        }
        System.arraycopy(chunk, 0, tail, keepFromPrev, chunk.size)
        return combinedLen.coerceAtMost(maxTail)
    }

    private fun isAsciiWhitespace(b: Int): Boolean =
        b == ' '.code || b == '\t'.code || b == '\n'.code || b == '\r'.code

    companion object {
        const val MAX_READ_BYTES = 128 * 1024 // 128 KiB bounded read
        const val MAX_TITLE_LENGTH = 160
        const val MAX_DESCRIPTION_LENGTH = 320
        const val MAX_SITE_NAME_LENGTH = 80
        const val MAX_TWITTER_CARD_LENGTH = 40
        private const val CHUNK_SIZE = 4096L
        private const val HEAD_SCAN_TAIL_BYTES = 16
        private const val USER_AGENT = "ThreadLog/1.0 (+https://threadlog.local; BookmarkTitleFetcher)"

        private val TITLE_META_KEYS = listOf("og:title", "twitter:title")
        private val DESCRIPTION_META_KEYS = listOf("og:description", "twitter:description", "description")
        private val SITE_NAME_META_KEYS = listOf("og:site_name")
        private val TWITTER_CARD_META_KEYS = listOf("twitter:card")
        private val IMAGE_META_KEYS = listOf(
            "og:image:secure_url",
            "og:image",
            "og:image:url",
            "twitter:image",
            "twitter:image:src",
        )

        private val TITLE_TAG_REGEX = Regex(
            pattern = "<title(?:\\s[^>]*)?>(.*?)</title>",
            options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val HTML_ENTITY_REGEX = Regex("&(?:#[xX]([0-9a-fA-F]{1,6})|#(\\d{1,7})|([a-zA-Z]{2,12}));")
        private val EXPLICIT_SCHEME_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")

        private val NAMED_ENTITIES = mapOf(
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "nbsp" to " ",
            "mdash" to "\u2014",
            "ndash" to "\u2013",
            "hellip" to "\u2026",
            "copy" to "\u00A9",
            "lsquo" to "\u2018",
            "rsquo" to "\u2019",
            "ldquo" to "\u201C",
            "rdquo" to "\u201D",
        )
    }
}
