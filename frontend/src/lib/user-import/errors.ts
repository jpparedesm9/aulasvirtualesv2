import { isApiError } from '@/lib/api/problem';

type T = (key: string, values?: Record<string, string | number>) => string;

/**
 * File: user-import/errors.ts
 *
 * Translation of the bulk user-upload errors.
 */

/**
 * Constant: FILE_REASONS
 *
 * Reasons of `IMPORT_FILE_INVALID` (`reason` property) with text in `userImport.fileReasons`.
 */
const FILE_REASONS = new Set(['too-large', 'too-many-rows', 'not-utf8', 'no-header', 'no-email-column', 'no-valid-rows']);

/**
 * Function: userImportErrorMessage
 *
 * Translates the user-upload errors (keys of `userImport.*`); the rest falls back to the backend's message or to `fallback`. `IMPORT_EXCEEDS_PLAN` gives the figures of new accounts and free seats only if the server sent them.
 */
export function userImportErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  const p = e.problem as { newAccounts?: unknown; freeSeats?: unknown; reason?: unknown } | undefined;
  switch (e.code) {
    case 'IMPORT_BUSY': return t('errors.busy');
    // Without figures no numbers are invented.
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
