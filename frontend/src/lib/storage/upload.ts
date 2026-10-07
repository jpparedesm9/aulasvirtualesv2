import { api } from '@/lib/api/client';
import type { AssetView, UploadTicket } from '@/lib/api/types';

/** Ticket prefirmado → PUT directo a S3 con TODAS las cabeceras firmadas → complete. Progreso por fases (archivos ≤ 1 MB). */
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
