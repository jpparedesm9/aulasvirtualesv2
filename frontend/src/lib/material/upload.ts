import { api } from '@/lib/api/client';
import type { MaterialItemDto, UploadTicket } from '@/lib/api/types';
import { UnsupportedFileTypeError } from './errors';
import { contentTypeOf, isAllowedMaterialType, titleFromFilename } from './files';

export interface UploadOptions { title?: string; onProgress?: (percent: number) => void; signal?: AbortSignal }

const aborted = () => new DOMException('Aborted', 'AbortError');

/** PUT directo a S3 con TODAS las cabeceras firmadas y progreso real (fetch no informa del progreso de subida). */
export function putWithProgress(url: string, headers: Record<string, string>, body: Blob, onProgress?: (percent: number) => void, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) { reject(aborted()); return; }
    const xhr = new XMLHttpRequest();
    xhr.open('PUT', url);
    for (const [k, v] of Object.entries(headers)) xhr.setRequestHeader(k, v);
    xhr.upload.onprogress = (e) => { if (e.lengthComputable && onProgress) onProgress(Math.round((e.loaded / e.total) * 100)); };
    const onAbort = () => xhr.abort();
    signal?.addEventListener('abort', onAbort, { once: true });
    const settled = () => signal?.removeEventListener('abort', onAbort);
    const done = (finish: () => void) => () => { settled(); finish(); };
    xhr.onload = done(() => (xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new Error(`upload failed: ${xhr.status}`))));
    xhr.onerror = done(() => reject(new Error('upload failed: network')));
    xhr.onabort = done(() => reject(aborted()));
    xhr.send(body);
  });
}

/** Ticket (permiso + cuota) → PUT a R2 → crear el ítem FILE (el backend hace HEAD y recomprueba la cuota). */
export async function uploadMaterialFile({ courseId, sectionId, file, title, onProgress, signal }: UploadOptions & { courseId: string; sectionId: string; file: File }): Promise<MaterialItemDto> {
  const enc = encodeURIComponent;
  const contentType = contentTypeOf(file);
  if (!isAllowedMaterialType(contentType)) throw new UnsupportedFileTypeError();
  if (signal?.aborted) throw aborted();
  const ticket = await api.post<UploadTicket>(`tenant/courses/${enc(courseId)}/material/uploads`, { filename: file.name, contentType, sizeBytes: file.size });
  onProgress?.(0);
  await putWithProgress(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  // Cancelar justo al terminar la subida NO debe crear el ítem.
  if (signal?.aborted) throw aborted();
  const created = await api.post<MaterialItemDto>(`tenant/sections/${enc(sectionId)}/items`, { kind: 'FILE', assetId: ticket.assetId, title: title?.trim() || titleFromFilename(file.name) });
  onProgress?.(100);
  return created;
}
