import { ApiError } from '@/lib/api/problem';
import { recordingErrorKey } from './recordings-shared';

describe('recordingErrorKey', () => {
  it('traduce COURSE_READ_ONLY (el periodo del curso se cerró con la pantalla abierta)', () => {
    expect(recordingErrorKey(new ApiError(409, 'COURSE_READ_ONLY', 'x'))).toBe('errors.COURSE_READ_ONLY');
  });
  it('conserva los códigos conocidos y cae en el genérico con los demás', () => {
    expect(recordingErrorKey(new ApiError(409, 'RECORDING_PUBLISHED', 'x'))).toBe('errors.RECORDING_PUBLISHED');
    expect(recordingErrorKey(new ApiError(500, 'BOOM', 'x'))).toBe('errors.generic');
    expect(recordingErrorKey(new Error('x'))).toBe('errors.generic');
  });
});
