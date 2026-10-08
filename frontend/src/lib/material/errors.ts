import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';

type T = (key: string, values?: Record<string, string | number>) => string;

/** El navegador ya sabe que el tipo no está permitido: se evita pedir un ticket que el backend rechazaría. */
export class UnsupportedFileTypeError extends Error {
  constructor() { super('unsupported file type'); this.name = 'UnsupportedFileTypeError'; }
}

/** Traduce los errores del material (claves de `material.*`); el resto cae en el mensaje del backend o en `fallback`. */
export function materialErrorMessage(e: unknown, t: T, fallback: string): string {
  if (e instanceof UnsupportedFileTypeError) return t('fileTypeInvalid');
  if (!isApiError(e)) return fallback;
  switch (e.code) {
    // Sin cifra no se inventa «0 B»: mensaje sin número.
    case 'QUOTA_EXCEEDED': return typeof e.problem?.availableBytes === 'number' ? t('quotaExceeded', { available: formatBytes(e.problem.availableBytes) }) : t('quotaExceededGeneric');
    case 'UPLOAD_TOO_LARGE': return typeof e.problem?.maxBytes === 'number' ? t('fileTooLarge', { max: formatBytes(e.problem.maxBytes) }) : t('fileTooLargeGeneric');
    case 'LINK_INVALID': return t('linkInvalid');
    // El backend también usa ASSET_INVALID para tamaño, objeto no subido o desajuste: no se afirma que sea el tipo.
    case 'ASSET_INVALID': return t('assetInvalid');
    case 'FORBIDDEN': return t('forbidden');
    case 'CONFLICT': return t('conflict');
    default: return e.message || fallback;
  }
}

/** Como {@link materialErrorMessage}, pero en la ruta de programar un VALIDATION significa «la fecha no es futura». */
export function scheduleErrorMessage(e: unknown, t: T, fallback: string): string {
  if (isApiError(e) && e.code === 'VALIDATION') return t('scheduleInvalid');
  return materialErrorMessage(e, t, fallback);
}
