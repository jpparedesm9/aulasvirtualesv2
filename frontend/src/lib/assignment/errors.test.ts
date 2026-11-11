import { ApiError } from '@/lib/api/problem';
import { assignmentErrorMessage } from './errors';

const t = (k: string, v?: Record<string, string | number>) => `t:${k}${v ? JSON.stringify(v) : ''}`;

describe('assignmentErrorMessage', () => {
  it('traduce COURSE_READ_ONLY (el periodo del curso se cerró con la pantalla abierta)', () => {
    expect(assignmentErrorMessage(new ApiError(409, 'COURSE_READ_ONLY', 'x'), t)).toBe('t:COURSE_READ_ONLY');
  });
  it('maps ASSIGNMENT_CLOSED and ASSIGNMENT_LOCKED to friendly keys', () => {
    expect(assignmentErrorMessage(new ApiError(409, 'ASSIGNMENT_CLOSED', 'x'), t)).toBe('t:ASSIGNMENT_CLOSED');
    expect(assignmentErrorMessage(new ApiError(409, 'ASSIGNMENT_LOCKED', 'x'), t)).toBe('t:ASSIGNMENT_LOCKED');
  });
  it('shows the size cap when the backend sends it', () => {
    const e = new ApiError(422, 'UPLOAD_TOO_LARGE', 'x', {}, { maxBytes: 2_097_152 } as never);
    expect(assignmentErrorMessage(e, t)).toBe('t:UPLOAD_TOO_LARGE{"max":"2.0 MB"}');
    expect(assignmentErrorMessage(new ApiError(422, 'UPLOAD_TOO_LARGE', 'x'), t)).toBe('t:UPLOAD_TOO_LARGE_GENERIC');
  });
  it('maps CONFLICT, QUOTA_EXCEEDED and ASSET_INVALID', () => {
    for (const code of ['CONFLICT', 'QUOTA_EXCEEDED', 'ASSET_INVALID']) expect(assignmentErrorMessage(new ApiError(409, code, 'x'), t)).toBe(`t:${code}`);
  });
  it('never shows the raw backend text and falls back to generic', () => {
    expect(assignmentErrorMessage(new ApiError(400, 'VALIDATION', 'raw'), t)).toBe('t:VALIDATION');
    expect(assignmentErrorMessage(new ApiError(500, 'WHATEVER', 'x'), t)).toBe('t:generic');
    expect(assignmentErrorMessage(new Error('x'), t)).toBe('t:generic');
  });
});
