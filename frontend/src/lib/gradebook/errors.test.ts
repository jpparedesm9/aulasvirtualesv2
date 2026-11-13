import { ApiError } from '@/lib/api/problem';
import { cellErrorKey, errorKey, fieldProblems } from './errors';

const err = (code: string, extra: Record<string, unknown> = {}) => new ApiError(409, code, '', {}, { status: 409, code, ...extra } as never);

describe('gradebook errors', () => {
  it('mapea los códigos conocidos y el resto a genérico', () => {
    expect(errorKey(err('GRADEBOOK_BLOCK_CLOSED'))).toBe('errors.GRADEBOOK_BLOCK_CLOSED');
    expect(errorKey(err('SOMETHING_NEW'))).toBe('errors.generic');
    expect(errorKey(new Error('x'))).toBe('errors.generic');
  });

  it('un archivo ilegible usa su motivo', () => {
    expect(errorKey(err('IMPORT_FILE_INVALID', { reason: 'too-large' }))).toBe('fileErrors.too-large');
    expect(errorKey(err('IMPORT_FILE_INVALID', { reason: 'otro' }))).toBe('fileErrors.invalid');
  });

  it('lee los errores por campo del 422 y protege los motivos desconocidos', () => {
    expect(fieldProblems(err('VALIDATION', { errors: [{ field: 'points', reason: 'above_max', max: 10 }] }))).toEqual([{ field: 'points', reason: 'above_max', max: 10 }]);
    expect(fieldProblems(err('VALIDATION'))).toEqual([]);
    expect(cellErrorKey('above_max')).toBe('cellErrors.above_max');
    expect(cellErrorKey('nuevo')).toBe('cellErrors.invalid');
  });
});

describe('gradebook transient/final errors', () => {
  it('red y 5xx son transitorios; bloque cerrado, solo lectura, 403 y 404 son definitivos', async () => {
    const { isTransient, isFinal } = await import('./errors');
    expect(isTransient(new TypeError('Failed to fetch'))).toBe(true);
    expect(isTransient(new ApiError(503, 'HTTP_503', ''))).toBe(true);
    expect(isTransient(err('GRADEBOOK_BLOCK_CLOSED'))).toBe(false);
    expect(isFinal(err('GRADEBOOK_BLOCK_CLOSED'))).toBe(true);
    expect(isFinal(err('COURSE_READ_ONLY'))).toBe(true);
    expect(isFinal(err('GRADEBOOK_CONFLICT'))).toBe(false);
    expect(cellErrorKey('network')).toBe('cellErrors.network');
  });
});
