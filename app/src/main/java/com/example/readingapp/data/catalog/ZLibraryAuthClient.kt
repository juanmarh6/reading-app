package com.example.readingapp.data.catalog

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Handles Z-Library EAPI authentication (`/eapi/user/login`) and profile/quota
 * verification (`/eapi/user/profile`) with automatic mirror failover.
 */
class ZLibraryAuthClient(
    private val http: CatalogHttpClient = ZLibraryCatalog.apiHttpClient(),
    private val mirrorBaseUrls: List<String> = ZLibraryCatalog.DEFAULT_MIRRORS,
) {
    init {
        require(mirrorBaseUrls.isNotEmpty()) { "mirrorBaseUrls must not be empty" }
    }

    /**
     * Authenticates via email and password, returning a [ZLibrarySession] with
     * `remix_userid`, `remix_userkey`, profile info, and the working mirror URL.
     */
    suspend fun login(
        email: String,
        password: String,
        preferredMirror: String? = null,
    ): ZLibraryParser.ZLibraryAuthResult {
        val cleanEmail = email.trim()
        if (cleanEmail.isBlank() || password.isBlank()) {
            return ZLibraryParser.ZLibraryAuthResult.Failure("Email and password are required", isInvalidCredentials = true)
        }
        val requestId = CatalogDebug.newRequestId()
        var lastError = "Unable to reach Z-Library"
        for (mirror in orderedMirrors(preferredMirror)) {
            currentCoroutineContext().ensureActive()
            val url = "${mirror.trimEnd('/')}/eapi/user/login"
            val result = http.postForm(
                url = url,
                formFields = listOf("email" to cleanEmail, "password" to password),
                maxBytes = CatalogLimits.MAX_JSON_BYTES,
                requestId = requestId,
                acceptClientErrorBody = true,
            )
            when (result) {
                is CatalogResult.Success -> {
                    val body = result.value.body.toString(Charsets.UTF_8)
                    val parsed = ZLibraryParser.parseLoginResponse(body, mirrorDomain = mirror)
                    if (parsed is ZLibraryParser.ZLibraryAuthResult.Success) {
                        // Best-effort profile fetch to populate downloads_today/downloads_limit if login omitted them.
                        val session = parsed.session
                        if (session.downloadsLimit == null || session.downloadsToday == null) {
                            val profile = fetchProfileFromMirror(mirror, session, requestId)
                            if (profile is ZLibraryParser.ZLibraryAuthResult.Success) {
                                return profile
                            }
                        }
                        return parsed
                    }
                    if (parsed is ZLibraryParser.ZLibraryAuthResult.Failure && parsed.isInvalidCredentials) {
                        return parsed
                    }
                    lastError = (parsed as? ZLibraryParser.ZLibraryAuthResult.Failure)?.message ?: lastError
                }
                is CatalogResult.Failure -> {
                    lastError = formatTransportError(result.error)
                    if (!shouldFailover(result.error)) {
                        return ZLibraryParser.ZLibraryAuthResult.Failure(lastError)
                    }
                }
            }
        }
        return ZLibraryParser.ZLibraryAuthResult.Failure(lastError)
    }

    /**
     * Verifies manually entered `remix_userid` and `remix_userkey` tokens against
     * `/eapi/user/profile` and returns the enriched session on success.
     */
    suspend fun verifyTokens(
        userId: String,
        userKey: String,
        preferredMirror: String? = null,
    ): ZLibraryParser.ZLibraryAuthResult {
        val cleanId = userId.trim()
        val cleanKey = userKey.trim()
        if (cleanId.isBlank() || cleanKey.isBlank()) {
            return ZLibraryParser.ZLibraryAuthResult.Failure("User ID and user key are required", isInvalidCredentials = true)
        }
        return fetchProfile(
            ZLibrarySession(userId = cleanId, userKey = cleanKey, domain = preferredMirror),
        )
    }

    /** Refreshes the user's profile and daily download quota for an active session. */
    suspend fun fetchProfile(session: ZLibrarySession): ZLibraryParser.ZLibraryAuthResult {
        if (!session.isAuthenticated) {
            return ZLibraryParser.ZLibraryAuthResult.Failure("Not signed in", isInvalidCredentials = true)
        }
        val requestId = CatalogDebug.newRequestId()
        var lastError = "Unable to reach Z-Library"
        for (mirror in orderedMirrors(session.domain)) {
            currentCoroutineContext().ensureActive()
            val result = fetchProfileFromMirror(mirror, session, requestId)
            when (result) {
                is ZLibraryParser.ZLibraryAuthResult.Success -> return result
                is ZLibraryParser.ZLibraryAuthResult.Failure -> {
                    if (result.isInvalidCredentials) return result
                    lastError = result.message
                }
            }
        }
        return ZLibraryParser.ZLibraryAuthResult.Failure(lastError)
    }

    private suspend fun fetchProfileFromMirror(
        mirror: String,
        session: ZLibrarySession,
        requestId: String,
    ): ZLibraryParser.ZLibraryAuthResult {
        val url = "${mirror.trimEnd('/')}/eapi/user/profile"
        return when (
            val res = http.get(
                url = url,
                maxBytes = CatalogLimits.MAX_JSON_BYTES,
                requestId = requestId,
                extraHeaders = session.authHeaders(),
                acceptClientErrorBody = true,
            )
        ) {
            is CatalogResult.Success -> ZLibraryParser.parseProfileResponse(
                json = res.value.body.toString(Charsets.UTF_8),
                fallbackUserId = session.userId,
                fallbackUserKey = session.userKey,
                mirrorDomain = mirror,
            )
            is CatalogResult.Failure -> ZLibraryParser.ZLibraryAuthResult.Failure(formatTransportError(res.error))
        }
    }

    private fun orderedMirrors(preferred: String?): List<String> =
        if (preferred != null && preferred in mirrorBaseUrls) {
            listOf(preferred) + mirrorBaseUrls.filterNot { it == preferred }
        } else {
            mirrorBaseUrls
        }

    private fun shouldFailover(error: CatalogError): Boolean = when (error) {
        is CatalogError.Network -> true
        is CatalogError.Http -> error.status in 500..599
        else -> false
    }

    private fun formatTransportError(error: CatalogError): String = when (error) {
        is CatalogError.Network -> when (error.failure) {
            NetworkFailure.TIMEOUT -> "Connection timed out"
            NetworkFailure.CONNECTION -> "Could not connect to Z-Library"
            else -> "Network error"
        }
        is CatalogError.Http -> if (error.status == 429) "Too many requests" else "HTTP error ${error.status}"
        else -> "Unable to reach Z-Library"
    }
}
