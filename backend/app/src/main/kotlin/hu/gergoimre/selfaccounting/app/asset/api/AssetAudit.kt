package hu.gergoimre.selfaccounting.app.asset.api

/**
 * The audit log's subject type of an asset. The asset library writes the changes made on the asset page under it,
 * and the invoice module the ones made on an invoice (a sale line picking the asset, a correction dropping its line).
 */
const val ASSET_AUDIT_SUBJECT = "asset"
