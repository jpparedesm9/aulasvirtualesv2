import { isApiError } from '@/lib/api/problem';
import { UnsupportedFileTypeError } from '@/lib/material/unsupported-file-type';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/**
 * File: scorm/errors.ts
 *
 * Traducción de los errores de SCORM a claves de mensaje de `scorm.errors.*`.
 */

/**
 * Interface: FieldProblem
 *
 * Un error de un 422 `VALIDATION`: el campo y el motivo (`length`, `range`, `beforeOpen`, `invalid`…).
 */
export interface FieldProblem { field: string; reason: string }

const problemOf = (e: unknown): Record<string, unknown> | null => (isApiError(e) && e.problem ? (e.problem as unknown as Record<string, unknown>) : null);

/**
 * Function: fieldProblems
 *
 * Los errores de campo de un 422 (`errors[]`); descarta los que no traen `field` y `reason` como texto.
 */
export function fieldProblems(e: unknown): FieldProblem[] {
  const errors = problemOf(e)?.errors;
  return Array.isArray(errors) ? (errors as FieldProblem[]).filter((x) => x && typeof x.field === 'string' && typeof x.reason === 'string') : [];
}

const CODES = new Set([
  'SCORM_UNAVAILABLE', 'SCORM_NOT_READY', 'SCORM_NOT_OPEN', 'SCORM_NO_ATTEMPTS_LEFT', 'SCORM_STALE_COMMIT', 'SCORM_ATTEMPT_FINISHED',
  'COURSE_READ_ONLY', 'ASSET_INVALID', 'QUOTA_EXCEEDED', 'FORBIDDEN', 'NOT_FOUND', 'VALIDATION',
]);

/**
 * Function: scormErrorMessage
 *
 * Traduce un error de SCORM (claves de `scorm.errors.*`, espejo de `error.scorm.*` del backend); un código desconocido cae en el
 * mensaje genérico: nunca se muestra el texto crudo del servidor. Un `CONFLICT` con `reason=processing` es «ya hay un paquete en proceso».
 */
export function scormErrorMessage(e: unknown, t: T): string {
  if (e instanceof UnsupportedFileTypeError) return t('notZip');
  if (!isApiError(e)) return t('generic');
  if (e.code === 'CONFLICT') return problemOf(e)?.reason === 'processing' ? t('processing') : t('CONFLICT');
  if (e.code === 'UPLOAD_TOO_LARGE') {
    const max = problemOf(e)?.maxBytes;
    return typeof max === 'number' ? t('UPLOAD_TOO_LARGE', { max: formatBytes(max) }) : t('UPLOAD_TOO_LARGE_GENERIC');
  }
  return CODES.has(e.code) ? t(e.code) : t('generic');
}

/**
 * Constant: FAILURE_REASONS
 *
 * Motivos de un paquete `FAILED` (backend `PackageFailure`), en el orden del backend.
 */
export const FAILURE_REASONS = ['not-zip', 'too-large', 'too-many-files', 'unsafe-path', 'no-manifest', 'bad-manifest', 'no-launch', 'unsupported', 'quota', 'storage'] as const;

/**
 * Function: failureReasonText
 *
 * El texto del motivo del fallo (`scorm.failure.*`); un código desconocido cae en el genérico.
 */
export function failureReasonText(code: string | null | undefined, t: T): string {
  return code && (FAILURE_REASONS as readonly string[]).includes(code) ? t(code) : t('unknown');
}
