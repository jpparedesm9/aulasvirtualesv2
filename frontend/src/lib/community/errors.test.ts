import { ApiError } from '@/lib/api/problem';
import { communityErrorMessage } from './errors';

const t = (k: string) => `t:${k}`;

describe('communityErrorMessage', () => {
  it('translates FORUM_READ_ONLY', () => { expect(communityErrorMessage(new ApiError(409, 'FORUM_READ_ONLY', 'x'), t)).toBe('t:FORUM_READ_ONLY'); });
  it('always shows the translated VALIDATION text, never the backend message', () => {
    expect(communityErrorMessage(new ApiError(400, 'VALIDATION', 'raw backend detail'), t)).toBe('t:VALIDATION');
  });
  it('falls back to the generic message', () => {
    expect(communityErrorMessage(new ApiError(500, 'WHATEVER', 'x'), t)).toBe('t:generic');
    expect(communityErrorMessage(new Error('x'), t)).toBe('t:generic');
  });
});
