import { isApiError } from '@/lib/api/problem';

type T = (key: string, values?: Record<string, string | number>) => string;

/**
 * File: user-import/errors.ts
 *
 * Traducción de los errores de la carga masiva de usuarios.
 */

/**
 * Constant: FILE_REASONS
 *
 * Motivos de `IMPORT_FILE_INVALID` (propiedad `reason`) con texto en `userImport.fileReasons`.
 */
const FILE_REASONS = new Set(['too-large', 'too-many-rows', 'not-utf8', 'no-header', 'no-email-column', 'no-valid-rows']);

/**
 * Function: userImportErrorMessage
 *
 * Traduce los errores de la carga de usuarios (claves de `userImport.*`); el resto cae en el mensaje del backend o en `fallback`. `IMPORT_EXCEEDS_PLAN` da las cifras de cuentas nuevas y cupos libres solo si el servidor las envió.
 */
export function userImportErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  const p = e.problem as { newAccounts?: unknown; freeSeats?: unknown; reason?: unknown } | undefined;
  switch (e.code) {
    case 'IMPORT_BUSY': return t('errors.busy');
    // Sin cifras no se inventan números.
    case 'IMPORT_EXCEEDS_PLAN':
      return typeof p?.newAccounts === 'number' && typeof p.freeSeats === 'number'
        ? t('errors.exceedsPlan', { newAccounts: p.newAccounts, freeSeats: p.freeSeats })
        : t('errors.exceedsPlanGeneric');
    case 'IMPORT_FILE_INVALID':
      return typeof p?.reason === 'string' && FILE_REASONS.has(p.reason)
        ? t('errors.fileInvalid', { reason: t(`fileReasons.${p.reason}`) })
        : t('errors.fileInvalidGeneric');
    case 'FORBIDDEN': return t('errors.forbidden');
    default: return e.message || fallback;
  }
}
