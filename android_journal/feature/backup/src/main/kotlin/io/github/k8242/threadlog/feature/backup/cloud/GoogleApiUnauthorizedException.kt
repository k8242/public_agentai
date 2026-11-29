// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

package io.github.k8242.threadlog.feature.backup.cloud

import java.io.IOException

/**
 * Thrown when Google Sheets or Google Drive API responds with HTTP 401 Unauthorized,
 * signaling that the current access token should be invalidated and refreshed once.
 */
class GoogleApiUnauthorizedException(message: String) : IOException(message)
