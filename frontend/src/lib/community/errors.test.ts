import { ApiError } from '@/lib/api/problem';
import { communityErrorMessage } from './errors';

const t = (k: string) => `t:${k}`;

describe('communityErrorMessage', () => {
  it('traduce COURSE_READ_ONLY (el periodo del curso se cerró con la pantalla abierta)', () => { expect(communityErrorMessage(new ApiError(409, 'COURSE_READ_ONLY', 'x'), t)).toBe('t:COURSE_READ_ONLY'); });
  it('translates FORUM_READ_ONLY', () => { expect(communityErrorMessage(new ApiError(409, 'FORUM_READ_ONLY', 'x'), t)).toBe('t:FORUM_READ_ONLY'); });
  it('always shows the translated VALIDATION text, never the backend message', () => {
    expect(communityErrorMessage(new ApiError(400, 'VALIDATION', 'raw backend detail'), t)).toBe('t:VALIDATION');
  });
  it('falls back to the generic message', () => {
    expect(communityErrorMessage(new ApiError(500, 'WHATEVER', 'x'), t)).toBe('t:generic');
    expect(communityErrorMessage(new Error('x'), t)).toBe('t:generic');
  });
});

describe('communityErrorMessage — actividades', () => {
  it('translates FORUM_POLICY (409) and FORUM_REPORT_TOO_LARGE (422)', () => {
    expect(communityErrorMessage(new ApiError(409, 'FORUM_POLICY', 'x'), t)).toBe('t:FORUM_POLICY');
    expect(communityErrorMessage(new ApiError(422, 'FORUM_REPORT_TOO_LARGE', 'x'), t)).toBe('t:FORUM_REPORT_TOO_LARGE');
  });
});
