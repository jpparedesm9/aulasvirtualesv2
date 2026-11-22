import { platformAccessHref } from './platform-access';

describe('platformAccessHref', () => {
  it('uses ADMIN_URL when it is https or localhost', () => {
    expect(platformAccessHref('public', 'https://admin.aulasvirtuales.cloud')).toBe('https://admin.aulasvirtuales.cloud');
    expect(platformAccessHref('all', 'http://localhost:3001')).toBe('http://localhost:3001');
  });
  it('hides the link in public mode without ADMIN_URL', () => {
    expect(platformAccessHref('public', '')).toBeNull();
  });
  it('falls back to /login in all and admin modes', () => {
    expect(platformAccessHref('all', '')).toBe('/login');
    expect(platformAccessHref('admin', '')).toBe('/login');
  });
  it('ignores an invalid ADMIN_URL', () => {
    expect(platformAccessHref('public', 'http://evil.example')).toBeNull();
    expect(platformAccessHref('public', 'javascript:alert(1)')).toBeNull();
    expect(platformAccessHref('all', 'admin.example.com')).toBe('/login');
  });
  it('does not treat a host that merely starts with localhost as localhost', () => {
    expect(platformAccessHref('public', 'http://localhost.evil.com')).toBeNull();
    expect(platformAccessHref('public', 'http://localhost@evil.com')).toBeNull();
    expect(platformAccessHref('all', 'http://localhostx:3001')).toBe('/login');
  });
});
