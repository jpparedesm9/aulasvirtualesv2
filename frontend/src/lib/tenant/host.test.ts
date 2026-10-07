import { isPlatformHost, normalizeHost } from './host';

describe('normalizeHost', () => {
  it('lowercases, strips port and trailing dot', () => {
    expect(normalizeHost('Instituto1.AulasVirtuales.cloud:3000.')).toBe('instituto1.aulasvirtuales.cloud');
  });
  it('handles IPv6 literals', () => {
    expect(normalizeHost('[::1]:3000')).toBe('::1');
  });
  it('returns empty string for null', () => {
    expect(normalizeHost(null)).toBe('');
  });
  it('takes the first host of a comma list', () => {
    expect(normalizeHost('a.example, b.example')).toBe('a.example');
  });
});

describe('isPlatformHost', () => {
  it('matches base, www and localhost', () => {
    expect(isPlatformHost('aulasvirtuales.cloud', 'aulasvirtuales.cloud')).toBe(true);
    expect(isPlatformHost('www.aulasvirtuales.cloud', 'aulasvirtuales.cloud')).toBe(true);
    expect(isPlatformHost('localhost', 'localhost')).toBe(true);
    expect(isPlatformHost('127.0.0.1', 'localhost')).toBe(true);
  });
  it('treats subdomains as tenants', () => {
    expect(isPlatformHost('inst.aulasvirtuales.cloud', 'aulasvirtuales.cloud')).toBe(false);
    expect(isPlatformHost('inst.localhost', 'localhost')).toBe(false);
  });
});
