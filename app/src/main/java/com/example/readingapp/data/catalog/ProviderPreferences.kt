package com.example.readingapp.data.catalog

/**
 * Pure preference algebra for the provider toggles shown in Settings.
 *
 * Persistence lives in `ReaderPreferences` (DataStore); this object only decides
 * what the user's desired set becomes after one toggle, so the decision is
 * testable without an Android context. Registry membership is the only gate:
 * an unknown or stale identity can never enter persisted state, and a pending
 * provider can be desired without ever becoming routable — [CatalogProviderRegistry.decode]
 * derives the operational subset from the registry, not from storage.
 */
object CatalogProviderPreferences {

    /**
     * Returns the desired provider set after applying one toggle. [enabled] adds
     * [id], otherwise removes it; an identity absent from the registry is ignored
     * so a typo or obsolete id is a no-op rather than a phantom provider.
     */
    fun toggle(current: Set<CatalogSourceId>, id: CatalogSourceId, enabled: Boolean): Set<CatalogSourceId> {
        if (CatalogProviderRegistry.descriptor(id) == null) return current
        return if (enabled) current + id else current - id
    }
}
