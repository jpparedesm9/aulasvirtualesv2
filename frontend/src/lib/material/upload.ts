import { api } from '@/lib/api/client';
import type { MaterialItemDto, UploadTicket } from '@/lib/api/types';
import { contentTypeOf, titleFromFilename } from './files';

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
    xhr.onload = () => (xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new Error(`upload failed: ${xhr.status}`)));
    xhr.onerror = () => reject(new Error('upload failed: network'));
    xhr.onabort = () => reject(aborted());
    signal?.addEventListener('abort', () => xhr.abort(), { once: true });
    xhr.send(body);
  });
}

/** Ticket (permiso + cuota) → PUT a R2 → crear el ítem FILE (el backend hace HEAD y recomprueba la cuota). */
export async function uploadMaterialFile({ courseId, sectionId, file, title, onProgress, signal }: UploadOptions & { courseId: string; sectionId: string; file: File }): Promise<MaterialItemDto> {
  const enc = encodeURIComponent;
  const ticket = await api.post<UploadTicket>(`tenant/courses/${enc(courseId)}/material/uploads`, { filename: file.name, contentType: contentTypeOf(file), sizeBytes: file.size });
  onProgress?.(0);
  await putWithProgress(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  const created = await api.post<MaterialItemDto>(`tenant/sections/${enc(sectionId)}/items`, { kind: 'FILE', assetId: ticket.assetId, title: title?.trim() || titleFromFilename(file.name) });
  onProgress?.(100);
  return created;
}
