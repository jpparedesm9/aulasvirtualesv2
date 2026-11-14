import { contentTypeOf } from '@/lib/material/files';
import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { putWithProgress } from '@/lib/material/upload';
import { bankApi } from './api';
import type { QuestionImage } from './types';

/** Tipos de `QUIZ_IMAGE` (backend `AssetTypePolicy`): imágenes raster, sin SVG. */
export const QUESTION_IMAGE_TYPES = new Set(['image/jpeg', 'image/png', 'image/gif', 'image/webp', 'image/avif']);
/** Tope de imágenes por pregunta (backend `QuestionImages.MAX`). */
export const MAX_QUESTION_IMAGES = 5;

export interface QuestionImageUploadOptions { onProgress?: (percent: number) => void; signal?: AbortSignal; put?: typeof putWithProgress }

const aborted = () => new DOMException('Aborted', 'AbortError');

/** Como los archivos de una tarea: ticket (permiso + cuota) → PUT a S3 con progreso → cerrar la subida (el backend hace HEAD). */
export async function uploadQuestionImage(courseId: string, file: File, { onProgress, signal, put = putWithProgress }: QuestionImageUploadOptions = {}): Promise<QuestionImage> {
  const contentType = contentTypeOf(file);
  if (!QUESTION_IMAGE_TYPES.has(contentType)) throw new UnsupportedFileTypeError();
  if (signal?.aborted) throw aborted();
  const ticket = await bankApi.requestImageUpload(courseId, { filename: file.name, contentType, sizeBytes: file.size });
  onProgress?.(0);
  await put(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  if (signal?.aborted) throw aborted();
  const done = await bankApi.completeImage(courseId, ticket.assetId);
  onProgress?.(100);
  return done;
}
