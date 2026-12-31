import { api, unwrap } from '@/api/client'
import { ifMatch } from '@/api/etag'
import type { AssetCreate, AssetPatch, AssetView, AuditEntry } from '@/api/types'

/** The asset library: every write returns the asset as it now stands, so the page shows it without a reload. */
export function listAssets(): Promise<AssetView[]> {
  return unwrap(api.GET('/api/v1/assets'))
}

export function getAsset(id: string): Promise<AssetView> {
  return unwrap(api.GET('/api/v1/assets/{id}', { params: { path: { id } } }))
}

export function assetHistory(id: string): Promise<AuditEntry[]> {
  return unwrap(api.GET('/api/v1/assets/{id}/history', { params: { path: { id } } }))
}

/** Makes an invoice line an asset, or adds it to one (`AssetCreate` names the line). */
export function createAsset(body: AssetCreate): Promise<AssetView> {
  return unwrap(api.POST('/api/v1/assets', { body }))
}

/** Changes the asset from the version shown; a stale version is refused with 409. */
export function patchAsset(asset: Pick<AssetView, 'id' | 'version'>, body: AssetPatch): Promise<AssetView> {
  return unwrap(api.PATCH('/api/v1/assets/{id}', { params: { path: { id: asset.id }, header: ifMatch(asset.version) }, body }))
}

export function deleteAsset(id: string): Promise<unknown> {
  return unwrap(api.DELETE('/api/v1/assets/{id}', { params: { path: { id } } }))
}

/** Adds a further purchase line (an upgrade) to an asset. */
export function addAssetLine(id: string, invoiceId: string, lineNo: number): Promise<AssetView> {
  return unwrap(api.POST('/api/v1/assets/{id}/lines', { params: { path: { id } }, body: { invoiceId, lineNo } }))
}

export function removeAssetLine(id: string, invoiceId: string, lineNo: number): Promise<AssetView> {
  return unwrap(api.DELETE('/api/v1/assets/{id}/lines/{invoiceId}/{lineNo}', { params: { path: { id, invoiceId, lineNo } } }))
}

export function dismissLostLink(id: string, invoiceId: string): Promise<AssetView> {
  return unwrap(api.DELETE('/api/v1/assets/{id}/lost-links/{invoiceId}', { params: { path: { id, invoiceId } } }))
}
