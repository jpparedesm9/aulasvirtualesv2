import { parseCookies } from './session';

describe('parseCookies', () => {
  it('first duplicate wins', () => {
    expect(parseCookies('av_at=first; av_at=second').get('av_at')).toBe('first');
  });
  it('does not throw on malformed percent-encoding', () => {
    expect(parseCookies('a=%E0%A4%A; b=ok').get('b')).toBe('ok');
  });
});
