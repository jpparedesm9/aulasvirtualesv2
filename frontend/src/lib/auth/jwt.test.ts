import { decodeJwtExp } from './jwt';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const jwt = (payload: object) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify(payload))}.sig`;

describe('decodeJwtExp', () => {
  it('reads exp from the payload without verifying', () => {
    expect(decodeJwtExp(jwt({ exp: 1_700_000_000 }))).toBe(1_700_000_000);
  });
  it('returns null for garbage', () => {
    expect(decodeJwtExp('nope')).toBeNull();
    expect(decodeJwtExp(jwt({}))).toBeNull();
    expect(decodeJwtExp(`${b64url('{}')}.%%%.x`)).toBeNull();
  });
});
