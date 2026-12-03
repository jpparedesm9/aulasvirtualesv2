import { api } from '@/lib/api/client';
import type { ItemBlock, MaterialItemDto, UploadTicket } from '@/lib/api/types';
import { UnsupportedFileTypeError } from './unsupported-file-type';
import { contentTypeOf, isAllowedMaterialType, titleFromFilename } from './files';
import { UploadNetworkError, UploadRejectedError } from './upload-errors';

/** `block`: apartado de la unidad; ausente = el que decide el backend (no viaja en el cuerpo). */
export interface UploadOptions { title?: string; onProgress?: (percent: number) => void; signal?: AbortSignal; block?: ItemBlock }

const aborted = () => new DOMException('Aborted', 'AbortError');

/**
 * PUT del archivo con progreso. Sin límite de tiempo: un archivo grande o una conexión lenta siguen mientras el navegador
 * no informe un fallo real. `onSent` avisa cuando el navegador entregó todos los bytes (queda esperar la respuesta).
 * Rechaza con {@link UploadNetworkError} si la conexión se corta o la respuesta no llega, con {@link UploadRejectedError}
 * si el almacenamiento responde fuera de 2xx, y con AbortError si `signal` se dispara.
 */
export function putWithProgress(url: string, headers: Record<string, string>, body: Blob, onProgress?: (percent: number) => void, signal?: AbortSignal, onSent?: () => void): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) { reject(aborted()); return; }
    const xhr = new XMLHttpRequest();
    xhr.open('PUT', url);
    for (const [k, v] of Object.entries(headers)) xhr.setRequestHeader(k, v);
    xhr.upload.onprogress = (e) => { if (e.lengthComputable && onProgress) onProgress(Math.round((e.loaded / e.total) * 100)); };
    xhr.upload.onload = () => onSent?.();
    const onAbort = () => xhr.abort();
    signal?.addEventListener('abort', onAbort, { once: true });
    const done = (finish: () => void) => () => { signal?.removeEventListener('abort', onAbort); finish(); };
    xhr.onload = done(() => (xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new UploadRejectedError(xhr.status))));
    xhr.onerror = done(() => reject(new UploadNetworkError()));
    xhr.onabort = done(() => reject(aborted()));
    xhr.send(body);
  });
}

/** Ticket (permiso + cuota) → PUT a R2 → crear el ítem FILE (el backend hace HEAD y recomprueba la cuota). */
export async function uploadMaterialFile({ courseId, sectionId, file, title, onProgress, signal, block }: UploadOptions & { courseId: string; sectionId: string; file: File }): Promise<MaterialItemDto> {
  const enc = encodeURIComponent;
  const contentType = contentTypeOf(file);
  if (!isAllowedMaterialType(contentType)) throw new UnsupportedFileTypeError();
  if (signal?.aborted) throw aborted();
  const ticket = await api.post<UploadTicket>(`tenant/courses/${enc(courseId)}/material/uploads`, { filename: file.name, contentType, sizeBytes: file.size });
  onProgress?.(0);
  // Una respuesta perdida (UploadNetworkError) no prueba que falte el objeto: el backend lo comprueba (HEAD) al crear el ítem.
  let lost: UploadNetworkError | null = null;
  try {
    await putWithProgress(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  } catch (e) {
    if (!(e instanceof UploadNetworkError)) throw e;
    lost = e;
  }
  // Cancelar justo al terminar la subida NO debe crear el ítem.
  if (signal?.aborted) throw aborted();
  const body = { kind: 'FILE', assetId: ticket.assetId, title: title?.trim() || titleFromFilename(file.name), ...(block ? { block } : {}) };
  const created = lost === null
    ? await api.post<MaterialItemDto>(`tenant/sections/${enc(sectionId)}/items`, body)
    : await api.post<MaterialItemDto>(`tenant/sections/${enc(sectionId)}/items`, body).catch(() => { throw lost; });
  onProgress?.(100);
  return created;
}
