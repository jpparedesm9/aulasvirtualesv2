import { ApiError } from '@/lib/api/problem';
import { materialErrorMessage, scheduleErrorMessage, UnsupportedFileTypeError, uploadErrorText } from './errors';

const t = (key: string, values?: Record<string, string | number>) => `${key}${values ? JSON.stringify(values) : ''}`;

describe('materialErrorMessage', () => {
  it('traduce COURSE_READ_ONLY (el periodo del curso se cerró con la pantalla abierta)', () => {
    expect(materialErrorMessage(new ApiError(409, 'COURSE_READ_ONLY', 'detalle del servidor'), t, 'f')).toBe('courseReadOnly');
  });

  it('translates quota, size and link problems with their data', () => {
    const quota = new ApiError(409, 'QUOTA_EXCEEDED', 'x', {}, { status: 409, code: 'QUOTA_EXCEEDED', availableBytes: 2048, limitBytes: 4096 });
    expect(materialErrorMessage(quota, t, 'f')).toBe('quotaExceeded{"available":"2.0 KB"}');
    const big = new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { status: 422, code: 'UPLOAD_TOO_LARGE', maxBytes: 1048576 });
    expect(materialErrorMessage(big, t, 'f')).toBe('fileTooLarge{"max":"1.0 MB"}');
    expect(materialErrorMessage(new ApiError(422, 'LINK_INVALID', 'x'), t, 'f')).toBe('linkInvalid');
    expect(materialErrorMessage(new ApiError(422, 'ASSET_INVALID', 'x'), t, 'f')).toBe('assetInvalid');
    expect(materialErrorMessage(new ApiError(403, 'FORBIDDEN', 'x'), t, 'f')).toBe('forbidden');
    expect(materialErrorMessage(new ApiError(409, 'CONFLICT', 'x'), t, 'f')).toBe('conflict');
    expect(materialErrorMessage(new ApiError(422, 'VALIDATION', 'título vacío'), t, 'f')).toBe('título vacío');
    expect(materialErrorMessage(new ApiError(422, 'VALIDATION', ''), t, 'f')).toBe('f');
    expect(materialErrorMessage(new ApiError(500, 'BOOM', 'detalle'), t, 'f')).toBe('detalle');
    expect(materialErrorMessage(new Error('red'), t, 'f')).toBe('f');
  });

  it('does not invent a figure when the problem lacks it', () => {
    expect(materialErrorMessage(new ApiError(409, 'QUOTA_EXCEEDED', 'x'), t, 'f')).toBe('quotaExceededGeneric');
    expect(materialErrorMessage(new ApiError(422, 'UPLOAD_TOO_LARGE', 'x'), t, 'f')).toBe('fileTooLargeGeneric');
  });

  it('explains a file type the client already refuses', () => {
    expect(materialErrorMessage(new UnsupportedFileTypeError(), t, 'f')).toBe('fileTypeInvalid');
  });

  it('scheduleErrorMessage maps VALIDATION to the future-date message and delegates the rest', () => {
    expect(scheduleErrorMessage(new ApiError(422, 'VALIDATION', 'must be in the future'), t, 'f')).toBe('scheduleInvalid');
    expect(scheduleErrorMessage(new ApiError(409, 'CONFLICT', 'x'), t, 'f')).toBe('conflict');
  });
});

describe('video errors', () => {
  it('explains video formats that cannot go to S3', () => {
    expect(materialErrorMessage(new ApiError(422, 'VIDEO_FORMAT_UNSUPPORTED', 'x'), t, 'f')).toBe('videoFormatUnsupported');
  });

  it('distinguishes video quota and size from file quota and size', () => {
    const quota = new ApiError(409, 'QUOTA_EXCEEDED', 'x', {}, { status: 409, code: 'QUOTA_EXCEEDED', availableBytes: 1024, quota: 'video' } as never);
    expect(materialErrorMessage(quota, t, 'f')).toBe('videoQuotaExceeded{"available":"1.0 KB"}');
    const big = new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { status: 422, code: 'UPLOAD_TOO_LARGE', maxBytes: 1048576, quota: 'video' } as never);
    expect(materialErrorMessage(big, t, 'f')).toBe('videoTooLarge{"max":"1.0 MB"}');
    expect(materialErrorMessage(new ApiError(409, 'QUOTA_EXCEEDED', 'x', {}, { status: 409, code: 'QUOTA_EXCEEDED', quota: 'video' } as never), t, 'f')).toBe('videoQuotaFull');
    expect(materialErrorMessage(new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { status: 422, code: 'UPLOAD_TOO_LARGE', quota: 'video' } as never), t, 'f')).toBe('videoTooLargeShort');
    expect(materialErrorMessage(new ApiError(409, 'MEDIA_NOT_CONFIGURED', 'x'), t, 'f')).toBe('videoUnavailable');
    expect(materialErrorMessage(new ApiError(409, 'VIDEO_NOT_READY', 'x'), t, 'f')).toBe('videoNotReady');
    expect(materialErrorMessage(new ApiError(502, 'MEDIA_PROVIDER_ERROR', 'x'), t, 'f')).toBe('videoProviderError');
  });

  it('names ComputeHub blocks of the video service on upload', () => {
    expect(uploadErrorText('VIDEO_SERVICE_SUSPENDED', t)).toBe('videoServiceSuspended');
    expect(uploadErrorText('VIDEO_SERVICE_DISABLED', t)).toBe('videoServiceDisabled');
    expect(uploadErrorText('VIDEO_SERVICE_BUDGET_EXCEEDED', t)).toBe('videoServiceBudget');
  });

  it('turns upload task codes into messages', () => {
    expect(uploadErrorText('MEDIA_NOT_CONFIGURED', t)).toBe('videoUnavailable');
    expect(uploadErrorText('QUOTA_EXCEEDED', t)).toBe('videoQuotaFull');
    expect(uploadErrorText('UPLOAD_TOO_LARGE', t)).toBe('videoTooLargeShort');
    expect(uploadErrorText('PROCESSING_FAILED', t)).toBe('videoFailedBody');
    expect(uploadErrorText('MEDIA_PROVIDER_ERROR', t)).toBe('videoProviderError');
    expect(uploadErrorText('VIDEO_FORMAT_UNSUPPORTED', t)).toBe('videoFormatUnsupported');
    expect(uploadErrorText('ASSET_INVALID', t)).toBe('assetInvalid');
    expect(uploadErrorText('UPLOAD_FAILED', t)).toBe('uploadFailed');
    expect(uploadErrorText('PROCESSING_TIMEOUT', t)).toBe('videoProcessingTimeout');
    expect(uploadErrorText(undefined, t)).toBe('uploadFailed');
  });
});
