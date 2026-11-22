import { apiFetch } from '@/lib/api/client';
import type { UploadTicket } from '@/lib/api/types';

/**
 * File: calendar/cover.ts
 *
 * Validación y subida de la portada de un evento.
 */

/**
 * Constants: COVER_TYPES, COVER_MAX_BYTES
 *
 * Tipos y tope de la portada: los de las imágenes de la portada del sitio (el backend los impone con `EVENT_COVER`).
 */
export const COVER_TYPES: readonly string[] = ['image/jpeg', 'image/png', 'image/webp', 'image/avif'];
export const COVER_MAX_BYTES = 5 * 1024 * 1024;

/**
 * Function: checkCover
 *
 * `type`: no es JPG/PNG/WebP/AVIF; `size`: vacía o por encima de 5 MB. `null` = válida.
 */
export function checkCover(file: Pick<File, 'type' | 'size'>): 'type' | 'size' | null {
  if (!COVER_TYPES.includes(file.type)) return 'type';
  if (file.size <= 0 || file.size > COVER_MAX_BYTES) return 'size';
  return null;
}

/**
 * Function: uploadEventCover
 *
 * Ticket (permiso: editar el curso, o `event:manage` sin curso) → PUT directo a S3 con las cabeceras firmadas del ticket → cerrar la subida
 * (el backend hace HEAD). Devuelve el asset listo para `coverAssetId`. La portada pesa poco: sin progreso, `fetch` basta.
 */
export async function uploadEventCover(file: File, courseId: string | null, signal?: AbortSignal): Promise<{ assetId: string }> {
  const body = { courseId, filename: file.name, contentType: file.type, sizeBytes: file.size };
  const ticket = await apiFetch<UploadTicket>('tenant/events/cover', { method: 'POST', body, signal });
  const put = await fetch(ticket.uploadUrl, { method: 'PUT', headers: ticket.headers, body: file, signal });
  if (!put.ok) throw new Error(`upload failed: ${put.status}`);
  await apiFetch(`tenant/events/cover/${encodeURIComponent(ticket.assetId)}/complete`, { method: 'POST', body: {}, signal });
  return { assetId: ticket.assetId };
}
