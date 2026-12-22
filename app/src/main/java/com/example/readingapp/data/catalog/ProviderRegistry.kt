package com.example.readingapp.data.catalog

/**
 * Operational state of a declared catalog source, kept separate from the user's
 * preference. A preference expresses intent; [PENDING_INTEGRATION] sources carry
 * no adapter or repository routing yet and therefore must never cause I/O.
 */
enum class ProviderAvailability { OPERATIONAL, PENDING_INTEGRATION }

/** Static, finite description of one catalog source offered in Settings. */
data class CatalogProviderDescriptor(
    val id: CatalogSourceId,
    val displayName: String,
    val availability: ProviderAvailability,
    val selectedByDefault: Boolean,
    val requiresDisclaimer: Boolean = false,
    val requiresCredentials: Boolean = false,
)

/**
 * Finite registry of catalog sources the app can show in Settings. Adding a
 * source is an explicit code change here, not a user-entered endpoint.
 *
 * Provider host/TLS/redirect/input/response bounds stay inside each adapter's
 * transport policy; this registry only carries identity, presentation and
 * operational state so the UI never exposes unverified endpoint settings.
 */
object CatalogProviderRegistry {

    val providers: List<CatalogProviderDescriptor> = listOf(
        CatalogProviderDescriptor(
            id = CatalogSourceId.INTERNET_ARCHIVE,
            displayName = "Internet Archive",
            availability = ProviderAvailability.OPERATIONAL,
            selectedByDefault = true,
            requiresDisclaimer = false,
        ),
        CatalogProviderDescriptor(
            id = CatalogSourceId.GUTENBERG,
            displayName = "Project Gutenberg",
            availability = ProviderAvailability.OPERATIONAL,
            selectedByDefault = true,
            requiresDisclaimer = false,
        ),
        CatalogProviderDescriptor(
            id = CatalogSourceId.STANDARD_EBOOKS,
            displayName = "Standard Ebooks",
            availability = ProviderAvailability.OPERATIONAL,
            selectedByDefault = true,
            requiresDisclaimer = false,
        ),
        CatalogProviderDescriptor(
            id = CatalogSourceId.LIBGEN,
            displayName = "LibGen",
            availability = ProviderAvailability.OPERATIONAL,
            selectedByDefault = false,
            requiresDisclaimer = true,
        ),
        CatalogProviderDescriptor(
            id = CatalogSourceId.ZLIBRARY,
            displayName = "Z-Library",
            availability = ProviderAvailability.OPERATIONAL,
            selectedByDefault = false,
            requiresDisclaimer = false,
            requiresCredentials = true,
        ),
    )

    fun descriptor(id: CatalogSourceId): CatalogProviderDescriptor? = providers.firstOrNull { it.id == id }

    fun defaults(): Set<CatalogSourceId> = providers.filter { it.selectedByDefault }.map { it.id }.toSet()

    fun isOperational(id: CatalogSourceId): Boolean =
        descriptor(id)?.availability == ProviderAvailability.OPERATIONAL

    /**
     * Resolved view of a stored preference: [desired] is what the user asked
     * for, [operational] is the subset that actually has an integrated adapter
     * and may be routed to. Keeping both separate is what lets a pending
     * preference be remembered without causing any network call.
     */
    data class CatalogProviderSelection(
        val desired: Set<CatalogSourceId>,
        val operational: Set<CatalogSourceId>,
    )

    /**
     * Decodes the persisted preference. A missing value ([raw] == null) means the
     * user never expressed a choice and the registry defaults apply; an empty
     * stored string is an explicit "none selected". Identities are trimmed and
     * matched case-insensitively; unknown or blank entries are dropped instead of
     * being resurrected as configured providers.
     */
    fun decode(raw: String?): CatalogProviderSelection {
        if (raw == null) {
            val defaults = defaults()
            return CatalogProviderSelection(defaults, defaults.filter { isOperational(it) }.toSet())
        }
        val desired = raw.split(',')
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .map { CatalogSourceId(it) }
            .filter { descriptor(it) != null }
            .toSet()
        return CatalogProviderSelection(desired, desired.filter { isOperational(it) }.toSet())
    }

    /** Encodes a desired selection deterministically in registry order. */
    fun encode(ids: Set<CatalogSourceId>): String =
        providers.map { it.id }.filter { it in ids }.joinToString(",") { it.value }
}
