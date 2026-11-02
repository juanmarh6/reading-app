package com.example.readingapp.ui.catalog

import com.example.readingapp.data.catalog.CatalogSearchField

/**
 * One entry of the Discover criteria selector: the field identity plus whether
 * the selected provider actually honors it. Pure and Compose-free so the option
 * contract is unit-testable.
 */
data class CatalogSearchFieldOption(
    val field: CatalogSearchField,
    val enabled: Boolean,
)

/**
 * Ordered selector options derived only from a provider's declared search
 * capabilities. Every domain field stays visible so the UI can explain what the
 * provider does not support, but unsupported ones are disabled — the screen must
 * never imply support the provider has not advertised, and a disabled option can
 * never be turned into a silent fallback to another field.
 */
fun catalogSearchFieldOptions(supported: Set<CatalogSearchField>): List<CatalogSearchFieldOption> =
    CatalogSearchField.entries.map { field -> CatalogSearchFieldOption(field, enabled = field in supported) }
