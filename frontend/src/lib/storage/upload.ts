import { api } from '@/lib/api/client';
import type { AssetView, UploadTicket } from '@/lib/api/types';

/**
 * Function: uploadAsset
 *
 * Presigned ticket → direct PUT to S3 with ALL signed headers → complete. Progress by phases (files ≤ 1 MB).
 *
 * Progress is reported in three jumps: 10 % after requesting the ticket (`tenant/assets/uploads`), 90 % after the PUT and 100 % after
 * `tenant/assets/{id}/complete`.
 *
 * Parameters:
 *
 *    file       - File to upload.
 *    visibility - `PUBLIC` or `PRIVATE`.
 *    onProgress - Optional; receives the percentage.
 *
 * Returns:
 *
 *    The confirmed <AssetView>. Throws if the PUT is not ok or if the BFF calls fail.
 */
export async function uploadAsset(file: File, visibility: 'PUBLIC' | 'PRIVATE', onProgress?: (percent: number) => void): Promise<AssetView> {
  const ticket = await api.post<UploadTicket>('tenant/assets/uploads', { filename: file.name, contentType: file.type, sizeBytes: file.size, visibility });
  onProgress?.(10);
  const put = await fetch(ticket.uploadUrl, { method: 'PUT', headers: ticket.headers, body: file });
  if (!put.ok) throw new Error(`upload failed: ${put.status}`);
  onProgress?.(90);
  const asset = await api.post<AssetView>(`tenant/assets/${encodeURIComponent(ticket.assetId)}/complete`);
  onProgress?.(100);
  return asset;
}
