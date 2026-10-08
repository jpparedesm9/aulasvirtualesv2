import { ApiError } from '@/lib/api/problem';
import { materialErrorMessage, UnsupportedFileTypeError } from './errors';

const t = (key: string, values?: Record<string, string | number>) => `${key}${values ? JSON.stringify(values) : ''}`;

describe('materialErrorMessage', () => {
  it('translates quota, size and link problems with their data', () => {
    const quota = new ApiError(409, 'QUOTA_EXCEEDED', 'x', {}, { status: 409, code: 'QUOTA_EXCEEDED', availableBytes: 2048, limitBytes: 4096 });
    expect(materialErrorMessage(quota, t, 'f')).toBe('quotaExceeded{"available":"2.0 KB"}');
    const big = new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { status: 422, code: 'UPLOAD_TOO_LARGE', maxBytes: 1048576 });
    expect(materialErrorMessage(big, t, 'f')).toBe('fileTooLarge{"max":"1.0 MB"}');
    expect(materialErrorMessage(new ApiError(422, 'LINK_INVALID', 'x'), t, 'f')).toBe('linkInvalid');
    expect(materialErrorMessage(new ApiError(422, 'ASSET_INVALID', 'x'), t, 'f')).toBe('assetInvalid');
    expect(materialErrorMessage(new ApiError(403, 'FORBIDDEN', 'x'), t, 'f')).toBe('forbidden');
    expect(materialErrorMessage(new ApiError(409, 'CONFLICT', 'x'), t, 'f')).toBe('conflict');
    expect(materialErrorMessage(new ApiError(422, 'VALIDATION', 'must be in the future'), t, 'f')).toBe('scheduleInvalid');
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
});
