package com.example.readingapp.data.catalog

/**
 * Versioned user-responsibility disclaimer contract for Library Genesis (LibGen).
 *
 * Before LibGen can be activated, queried, or used to acquire files, the user
 * must explicitly accept the current disclaimer acknowledging that they only
 * search/download books they already own and assume full responsibility for
 * their actions.
 */
object LibgenDisclaimer {
    const val CURRENT_VERSION: Int = 1

    data class Acceptance(
        val acceptedVersion: Int = 0,
        val acceptedAtEpochMs: Long? = null,
    ) {
        val isAccepted: Boolean
            get() = acceptedVersion >= CURRENT_VERSION
    }

    val NOT_ACCEPTED = Acceptance(acceptedVersion = 0, acceptedAtEpochMs = null)
}
