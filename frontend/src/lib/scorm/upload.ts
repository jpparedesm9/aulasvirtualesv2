import { contentTypeOf } from '@/lib/material/files';
import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { putWithProgress } from '@/lib/material/upload';
import { scormApi } from './api';
import type { ScormPackage } from './types';

/** Tipos del `.zip` (backend `AssetTypePolicy.SCORM_PACKAGE`). */
export const SCORM_CONTENT_TYPES: ReadonlySet<string> = new Set(['application/zip', 'application/x-zip-compressed']);

export const isScormZip = (file: Pick<File, 'name' | 'type'>): boolean => SCORM_CONTENT_TYPES.has(contentTypeOf(file));

/** Comprobación antes de subir; el backend vuelve a comprobarlo todo. `maxBytes`: «máximo por archivo» de la institución. */
export function packageProblem(file: Pick<File, 'name' | 'type' | 'size'>, maxBytes?: number): 'type' | 'size' | null {
  if (!isScormZip(file)) return 'type';
  if (maxBytes !== undefined && file.size > maxBytes) return 'size';
  return null;
}

export interface ScormUploadOptions { onProgress?: (percent: number) => void; signal?: AbortSignal; put?: typeof putWithProgress }

const aborted = () => new DOMException('Aborted', 'AbortError');

/** Como un archivo de tarea: ticket (permiso + cuota) → PUT a S3 con progreso → cerrar la subida (el backend hace HEAD y deja el paquete `PROCESSING`). */
export async function uploadScormPackage(courseId: string, itemId: string, file: File, { onProgress, signal, put = putWithProgress }: ScormUploadOptions = {}): Promise<ScormPackage> {
  const contentType = contentTypeOf(file);
  if (!SCORM_CONTENT_TYPES.has(contentType)) throw new UnsupportedFileTypeError();
  if (signal?.aborted) throw aborted();
  const ticket = await scormApi.requestUpload(courseId, itemId, { filename: file.name, contentType, sizeBytes: file.size });
  onProgress?.(0);
  await put(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  // Cancelar justo al terminar la subida NO debe cerrarla.
  if (signal?.aborted) throw aborted();
  const done = await scormApi.completeUpload(courseId, itemId, ticket.assetId);
  onProgress?.(100);
  return done;
}
