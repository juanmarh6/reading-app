package com.example.readingapp.data.catalog

/**
 * Authenticated session state for Z-Library's EAPI.
 *
 * Raw passwords are never persisted: only the server-issued `remix_userid` and
 * `remix_userkey` session tokens plus non-sensitive profile metadata (email,
 * display name, working mirror, and daily download quota) are stored.
 */
data class ZLibrarySession(
    val userId: String = "",
    val userKey: String = "",
    val email: String = "",
    val name: String = "",
    val domain: String? = null,
    val downloadsToday: Int? = null,
    val downloadsLimit: Int? = null,
) {
    val isAuthenticated: Boolean
        get() = userId.isNotBlank() && userKey.isNotBlank()

    val downloadsRemaining: Int?
        get() {
            val today = downloadsToday ?: return null
            val limit = downloadsLimit ?: return null
            return (limit - today).coerceAtLeast(0)
        }

    /** Auth headers + cookie pair expected by Z-Library's `/eapi/` endpoints. */
    fun authHeaders(): Map<String, String> {
        if (!isAuthenticated) return emptyMap()
        return mapOf(
            "remix-userid" to userId,
            "remix-userkey" to userKey,
            "Cookie" to "remix_userid=$userId; remix_userkey=$userKey; siteLanguageV2=en",
        )
    }

    companion object {
        val EMPTY = ZLibrarySession()
    }
}
