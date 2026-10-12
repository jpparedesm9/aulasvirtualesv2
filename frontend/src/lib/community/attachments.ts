import { putWithProgress } from '@/lib/material/upload';
import { contentTypeOf } from '@/lib/material/files';
import { forumApi } from './api';
import { ATTACHMENT_TYPES, MAX_ATTACHMENTS, MAX_ATTACHMENT_BYTES } from './constants';
import type { CompletedAttachment } from './types';

export { MAX_ATTACHMENTS, MAX_ATTACHMENT_BYTES };

/** `type`: no admitido (vídeo, SVG…); `size`: vacío o por encima del tope. `null` = válido. */
export function checkAttachment(file: Pick<File, 'name' | 'type' | 'size'>): 'type' | 'size' | null {
  if (!ATTACHMENT_TYPES.has(contentTypeOf(file))) return 'type';
  if (file.size <= 0 || file.size > MAX_ATTACHMENT_BYTES) return 'size';
  return null;
}

export interface ForumUploadOptions { onProgress?: (percent: number) => void; signal?: AbortSignal; /** Espacio de una actividad; sin él, el muro. */ spaceId?: string; put?: typeof putWithProgress }

/** Ticket (permiso) → PUT a S3 con progreso → cerrar la subida (el backend hace HEAD). Devuelve el adjunto listo para enviarse con el mensaje. */
export async function uploadForumAttachment(courseId: string, file: File, { onProgress, signal, spaceId, put = putWithProgress }: ForumUploadOptions = {}): Promise<CompletedAttachment> {
  const invalid = checkAttachment(file);
  if (invalid) throw new Error(`attachment rejected: ${invalid}`);
  const ticket = await forumApi.requestAttachment(courseId, { filename: file.name, contentType: contentTypeOf(file), sizeBytes: file.size }, spaceId);
  onProgress?.(0);
  await put(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  const done = await forumApi.completeAttachment(courseId, ticket.assetId, spaceId);
  onProgress?.(100);
  return done;
}
