import { apiFetch } from '@/lib/api/client';
import type { UploadTicket } from '@/lib/api/types';

/**
 * File: calendar/cover.ts
 *
 * Validation and upload of an event's cover.
 */

/**
 * Constants: COVER_TYPES, COVER_MAX_BYTES
 *
 * Cover types and cap: those of the site cover images (the backend enforces them with `EVENT_COVER`).
 */
export const COVER_TYPES: readonly string[] = ['image/jpeg', 'image/png', 'image/webp', 'image/avif'];
export const COVER_MAX_BYTES = 5 * 1024 * 1024;

/**
 * Function: checkCover
 *
 * `type`: not JPG/PNG/WebP/AVIF; `size`: empty or above 5 MB. `null` = valid.
 */
export function checkCover(file: Pick<File, 'type' | 'size'>): 'type' | 'size' | null {
  if (!COVER_TYPES.includes(file.type)) return 'type';
  if (file.size <= 0 || file.size > COVER_MAX_BYTES) return 'size';
  return null;
}

/**
 * Function: uploadEventCover
 *
 * Ticket (permission: edit the course, or `event:manage` without a course) → direct PUT to S3 with the ticket's signed headers → close the upload
 * (the backend does HEAD). Returns the asset ready for `coverAssetId`. The cover is small: no progress, `fetch` is enough.
 */
export async function uploadEventCover(file: File, courseId: string | null, signal?: AbortSignal): Promise<{ assetId: string }> {
  const body = { courseId, filename: file.name, contentType: file.type, sizeBytes: file.size };
  const ticket = await apiFetch<UploadTicket>('tenant/events/cover', { method: 'POST', body, signal });
  const put = await fetch(ticket.uploadUrl, { method: 'PUT', headers: ticket.headers, body: file, signal });
  if (!put.ok) throw new Error(`upload failed: ${put.status}`);
  await apiFetch(`tenant/events/cover/${encodeURIComponent(ticket.assetId)}/complete`, { method: 'POST', body: {}, signal });
  return { assetId: ticket.assetId };
}
