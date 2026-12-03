import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';
import { UnsupportedFileTypeError } from './unsupported-file-type';

export { UnsupportedFileTypeError };

type T = (key: string, values?: Record<string, string | number>) => string;

/** Traduce los errores del material (claves de `material.*`); el resto cae en el mensaje del backend o en `fallback`. */
export function materialErrorMessage(e: unknown, t: T, fallback: string): string {
  if (e instanceof UnsupportedFileTypeError) return t('fileTypeInvalid');
  if (!isApiError(e)) return fallback;
  // `quota: 'video'` en el problema distingue la cuota/tamaño de vídeo (Bunny) de la de archivos.
  const video = (e.problem as { quota?: string } | undefined)?.quota === 'video';
  switch (e.code) {
    // Sin cifra no se inventa «0 B»: mensaje sin número.
    case 'QUOTA_EXCEEDED':
      return typeof e.problem?.availableBytes === 'number'
        ? t(video ? 'videoQuotaExceeded' : 'quotaExceeded', { available: formatBytes(e.problem.availableBytes) })
        : t(video ? 'videoQuotaFull' : 'quotaExceededGeneric');
    case 'UPLOAD_TOO_LARGE':
      return typeof e.problem?.maxBytes === 'number'
        ? t(video ? 'videoTooLarge' : 'fileTooLarge', { max: formatBytes(e.problem.maxBytes) })
        : t(video ? 'videoTooLargeShort' : 'fileTooLargeGeneric');
    case 'LINK_INVALID': return t('linkInvalid');
    // El backend también usa ASSET_INVALID para tamaño, objeto no subido o desajuste: no se afirma que sea el tipo.
    case 'ASSET_INVALID': return t('assetInvalid');
    case 'FORBIDDEN': return t('forbidden');
    case 'CONFLICT': return t('conflict');
    case 'COURSE_READ_ONLY': return t('courseReadOnly');
    case 'MEDIA_NOT_CONFIGURED': return t('videoUnavailable');
    case 'VIDEO_NOT_READY': return t('videoNotReady');
    case 'VIDEO_FORMAT_UNSUPPORTED': return t('videoFormatUnsupported');
    case 'MEDIA_PROVIDER_ERROR': return t('videoProviderError');
    default: return e.message || fallback;
  }
}

/** Texto para `UploadTask.error` (código de la API o de la propia subida: UPLOAD_FAILED, PROCESSING_FAILED, PROCESSING_TIMEOUT, WAITING_CONNECTION). */
export function uploadErrorText(code: string | undefined, t: T): string {
  switch (code) {
    case 'MEDIA_NOT_CONFIGURED': return t('videoUnavailable');
    case 'QUOTA_EXCEEDED': return t('videoQuotaFull');
    case 'UPLOAD_TOO_LARGE': return t('videoTooLargeShort');
    case 'MEDIA_PROVIDER_ERROR': return t('videoProviderError');
    case 'VIDEO_SERVICE_SUSPENDED': return t('videoServiceSuspended');
    case 'VIDEO_SERVICE_DISABLED': return t('videoServiceDisabled');
    case 'VIDEO_SERVICE_BUDGET_EXCEEDED': return t('videoServiceBudget');
    case 'VIDEO_FORMAT_UNSUPPORTED': return t('videoFormatUnsupported');
    case 'ASSET_INVALID': return t('assetInvalid');
    case 'PROCESSING_FAILED': return t('videoFailedBody');
    case 'PROCESSING_TIMEOUT': return t('videoProcessingTimeout');
    case 'WAITING_CONNECTION': return t('uploadWaitingConnection');
    case 'FORBIDDEN': return t('forbidden');
    default: return t('uploadFailed');
  }
}

/** Como {@link materialErrorMessage}, pero en la ruta de programar un VALIDATION significa «la fecha no es futura». */
export function scheduleErrorMessage(e: unknown, t: T, fallback: string): string {
  if (isApiError(e) && e.code === 'VALIDATION') return t('scheduleInvalid');
  return materialErrorMessage(e, t, fallback);
}
