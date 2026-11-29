// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.companion.server

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parsed HTTP/1.1 request passed from [CompanionHttpServer] to [CompanionApiHandler].
 */
data class CompanionHttpRequest(
    val method: String,
    val rawTarget: String,
    val path: String,
    val queryParams: Map<String, String>,
    val headers: Map<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? = headers[name.lowercase(Locale.ROOT)]

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CompanionHttpRequest) return false
        return method == other.method &&
            rawTarget == other.rawTarget &&
            path == other.path &&
            queryParams == other.queryParams &&
            headers == other.headers &&
            body.contentEquals(other.body)
    }

    override fun hashCode(): Int {
        var result = method.hashCode()
        result = 31 * result + rawTarget.hashCode()
        result = 31 * result + path.hashCode()
        result = 31 * result + queryParams.hashCode()
        result = 31 * result + headers.hashCode()
        result = 31 * result + body.contentHashCode()
        return result
    }
}

/**
 * Serialized HTTP/1.1 response returned by [CompanionApiHandler].
 */
data class CompanionHttpResponse(
    val status: Int,
    val statusText: String,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CompanionHttpResponse) return false
        return status == other.status &&
            statusText == other.statusText &&
            contentType == other.contentType &&
            body.contentEquals(other.body) &&
            extraHeaders == other.extraHeaders
    }

    override fun hashCode(): Int {
        var result = status
        result = 31 * result + statusText.hashCode()
        result = 31 * result + contentType.hashCode()
        result = 31 * result + body.contentHashCode()
        result = 31 * result + extraHeaders.hashCode()
        return result
    }
}

/**
 * Abstraction over packaged companion_web static assets, overridable in JVM unit tests.
 */
fun interface CompanionAssetProvider {
    /** Returns `(bytes, mimeType)` for a sanitized relative path under `companion_web/`, or null if absent. */
    fun openAsset(relativePath: String): Pair<ByteArray, String>?
}

@Singleton
class AndroidCompanionAssetProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : CompanionAssetProvider {

    override fun openAsset(relativePath: String): Pair<ByteArray, String>? {
        val assetPath = "$ASSET_ROOT/$relativePath"
        return try {
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            bytes to inferStaticMimeType(relativePath)
        } catch (_: IOException) {
            null
        }
    }

    companion object {
        const val ASSET_ROOT: String = "companion_web"

        fun inferStaticMimeType(path: String): String {
            val lower = path.lowercase(Locale.ROOT)
            return when {
                lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html; charset=utf-8"
                lower.endsWith(".css") -> "text/css; charset=utf-8"
                lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript; charset=utf-8"
                lower.endsWith(".json") || lower.endsWith(".webmanifest") -> "application/json; charset=utf-8"
                lower.endsWith(".svg") -> "image/svg+xml"
                lower.endsWith(".png") -> "image/png"
                lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
                lower.endsWith(".webp") -> "image/webp"
                lower.endsWith(".ico") -> "image/x-icon"
                else -> "application/octet-stream"
            }
        }
    }
}
