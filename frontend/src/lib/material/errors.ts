import { isApiError } from '@/lib/api/problem';
import { formatBytes } from '@/lib/utils/datetime';
import { UnsupportedFileTypeError } from './unsupported-file-type';

export { UnsupportedFileTypeError };

type T = (key: string, values?: Record<string, string | number>) => string;

/** Translates material errors (`material.*` keys); the rest falls back to the backend message or to `fallback`. */
export function materialErrorMessage(e: unknown, t: T, fallback: string): string {
  if (e instanceof UnsupportedFileTypeError) return t('fileTypeInvalid');
  if (!isApiError(e)) return fallback;
  // `quota: 'video'` in the problem tells the video quota/size apart from the file one.
  const video = (e.problem as { quota?: string } | undefined)?.quota === 'video';
  switch (e.code) {
    // Without a figure, «0 B» is not made up: message without a number.
    case 'QUOTA_EXCEEDED':
      return typeof e.problem?.availableBytes === 'number'
        ? t(video ? 'videoQuotaExceeded' : 'quotaExceeded', { available: formatBytes(e.problem.availableBytes) })
        : t(video ? 'videoQuotaFull' : 'quotaExceededGeneric');
    case 'UPLOAD_TOO_LARGE':
      return typeof e.problem?.maxBytes === 'number'
        ? t(video ? 'videoTooLarge' : 'fileTooLarge', { max: formatBytes(e.problem.maxBytes) })
        : t(video ? 'videoTooLargeShort' : 'fileTooLargeGeneric');
    case 'LINK_INVALID': return t('linkInvalid');
    // The backend also uses ASSET_INVALID for size, object not uploaded or mismatch: we do not claim it is the type.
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

/** Text for `UploadTask.error` (API code or one of the upload itself: UPLOAD_FAILED, PROCESSING_FAILED, PROCESSING_TIMEOUT, WAITING_CONNECTION). */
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

/** Like {@link materialErrorMessage}, but on the scheduling path a VALIDATION means «the date is not in the future». */
export function scheduleErrorMessage(e: unknown, t: T, fallback: string): string {
  if (isApiError(e) && e.code === 'VALIDATION') return t('scheduleInvalid');
  return materialErrorMessage(e, t, fallback);
}
