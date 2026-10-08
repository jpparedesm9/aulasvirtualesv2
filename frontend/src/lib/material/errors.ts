import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/** Traduce los errores del material (claves de `material.*`); el resto cae en el mensaje del backend o en `fallback`. */
export function materialErrorMessage(e: unknown, t: T, fallback: string): string {
  if (!isApiError(e)) return fallback;
  switch (e.code) {
    case 'QUOTA_EXCEEDED': return t('quotaExceeded', { available: formatBytes(e.problem?.availableBytes ?? 0) });
    case 'UPLOAD_TOO_LARGE': return t('fileTooLarge', { max: formatBytes(e.problem?.maxBytes ?? 0) });
    case 'LINK_INVALID': return t('linkInvalid');
    case 'ASSET_INVALID': return t('fileTypeInvalid');
    case 'VALIDATION': return t('scheduleInvalid');
    case 'FORBIDDEN': return t('forbidden');
    case 'CONFLICT': return t('conflict');
    default: return e.message || fallback;
  }
}
