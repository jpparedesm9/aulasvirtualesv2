import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { contentTypeOf } from '@/lib/material/files';
import { putWithProgress } from '@/lib/material/upload';
import { assignmentApi } from './api';
import { SUBMISSION_CONTENT_TYPES } from './rules';
import type { CompletedSubmissionFile } from './types';

const aborted = () => new DOMException('Aborted', 'AbortError');

export interface AssignmentUploadOptions { onProgress?: (percent: number) => void; signal?: AbortSignal; put?: typeof putWithProgress }

/** Ticket (permiso) → PUT a S3 con progreso → cerrar la subida (el backend hace HEAD). Devuelve el archivo listo para enviarse con la entrega. */
export async function uploadSubmissionFile(courseId: string, itemId: string, file: File, { onProgress, signal, put = putWithProgress }: AssignmentUploadOptions = {}): Promise<CompletedSubmissionFile> {
  const contentType = contentTypeOf(file);
  if (!SUBMISSION_CONTENT_TYPES.has(contentType)) throw new UnsupportedFileTypeError();
  if (signal?.aborted) throw aborted();
  const ticket = await assignmentApi.requestUpload(courseId, itemId, { filename: file.name, contentType, sizeBytes: file.size });
  onProgress?.(0);
  await put(ticket.uploadUrl, ticket.headers, file, (p) => onProgress?.(Math.min(99, p)), signal);
  // Cancelar justo al terminar la subida NO debe cerrarla (completar) ni dejar el archivo en la entrega.
  if (signal?.aborted) throw aborted();
  const done = await assignmentApi.completeUpload(courseId, itemId, ticket.assetId);
  onProgress?.(100);
  return done;
}
