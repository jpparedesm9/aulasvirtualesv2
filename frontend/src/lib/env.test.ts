import { __resetEnvForTests, env } from './env';

const KEYS = ['API_BASE_URL', 'BFF_PROXY_TOKEN', 'APP_BASE_DOMAIN', 'CLIENT_IP_HEADER', 'COOKIE_SECURE', 'SSO_APP_RETURN_SCHEME', 'STORAGE_ORIGINS', 'MEDIA_CDN_ORIGINS', 'VIDEO_SERVICE_ORIGINS', 'SCORM_CONTENT_ORIGIN', 'PAGOPLUX_ORIGINS', 'APP_MODE', 'ADMIN_URL', 'CF_ACCESS_CLIENT_ID', 'CF_ACCESS_CLIENT_SECRET'] as const;

beforeEach(() => {
  for (const k of KEYS) vi.stubEnv(k, undefined as unknown as string);
  __resetEnvForTests();
});
afterEach(() => {
  vi.unstubAllEnvs();
  __resetEnvForTests();
});

describe('env', () => {
  it('applies defaults when nothing is set', () => {
    expect(env()).toEqual({
      API_BASE_URL: 'http://localhost:8080',
      BFF_PROXY_TOKEN: '',
      APP_BASE_DOMAIN: 'localhost',
      CLIENT_IP_HEADER: 'x-forwarded-for',
      STORAGE_ORIGINS: '',
      MEDIA_CDN_ORIGINS: '',
      VIDEO_SERVICE_ORIGINS: '',
      SCORM_CONTENT_ORIGIN: '',
      PAGOPLUX_ORIGINS: '',
      COOKIE_SECURE: true,
      SSO_APP_RETURN_SCHEME: 'aulasvirtuales',
      APP_MODE: 'all',
      ADMIN_URL: '',
      CF_ACCESS_CLIENT_ID: '',
      CF_ACCESS_CLIENT_SECRET: '',
    });
  });
  it('accepts the three app modes and rejects anything else', () => {
    vi.stubEnv('APP_MODE', 'admin');
    expect(env().APP_MODE).toBe('admin');
    __resetEnvForTests();
    vi.stubEnv('APP_MODE', 'weird');
    expect(() => env()).toThrow();
  });
  it('reads the Cloudflare Access service token', () => {
    vi.stubEnv('CF_ACCESS_CLIENT_ID', 'id.access');
    vi.stubEnv('CF_ACCESS_CLIENT_SECRET', 'sec');
    expect(env().CF_ACCESS_CLIENT_ID).toBe('id.access');
    expect(env().CF_ACCESS_CLIENT_SECRET).toBe('sec');
  });
  it('treats empty strings as unset', () => {
    for (const k of KEYS) vi.stubEnv(k, '');
    expect(env().API_BASE_URL).toBe('http://localhost:8080');
    expect(env().APP_BASE_DOMAIN).toBe('localhost');
    expect(env().CLIENT_IP_HEADER).toBe('x-forwarded-for');
    expect(env().COOKIE_SECURE).toBe(true);
    expect(env().STORAGE_ORIGINS).toBe('');
  });
  it('reads STORAGE_ORIGINS as a raw space-separated string', () => {
    vi.stubEnv('STORAGE_ORIGINS', 'https://s3.a https://s3.b');
    expect(env().STORAGE_ORIGINS).toBe('https://s3.a https://s3.b');
  });
  it('reads PAGOPLUX_ORIGINS as a raw string (the proxy filters it)', () => {
    vi.stubEnv('PAGOPLUX_ORIGINS', 'https://a.pagoplux.com, https://b.example');
    expect(env().PAGOPLUX_ORIGINS).toBe('https://a.pagoplux.com, https://b.example');
  });
  it('strips trailing slashes from API_BASE_URL', () => {
    vi.stubEnv('API_BASE_URL', 'https://api.example.com//');
    expect(env().API_BASE_URL).toBe('https://api.example.com');
  });
  it('parses COOKIE_SECURE=false and valid CLIENT_IP_HEADER', () => {
    vi.stubEnv('COOKIE_SECURE', 'false');
    vi.stubEnv('CLIENT_IP_HEADER', 'cf-connecting-ip');
    expect(env().COOKIE_SECURE).toBe(false);
    expect(env().CLIENT_IP_HEADER).toBe('cf-connecting-ip');
  });
  it('rejects an invalid CLIENT_IP_HEADER', () => {
    vi.stubEnv('CLIENT_IP_HEADER', 'x-evil');
    expect(() => env()).toThrow();
  });
  it('accepts a custom URL scheme for the mobile app', () => {
    vi.stubEnv('SSO_APP_RETURN_SCHEME', 'cloud.aulas-virtuales+app2');
    expect(env().SSO_APP_RETURN_SCHEME).toBe('cloud.aulas-virtuales+app2');
  });
  // With `http` or `https` every web SSO return would be taken for the app's.
  it.each(['http', 'https', 'HTTPS', 'aulasvirtuales://', 'aulas virtuales', '1aulas'])('rejects %j as the scheme of the mobile app', (value) => {
    vi.stubEnv('SSO_APP_RETURN_SCHEME', value);
    expect(() => env()).toThrow();
  });
  it('caches until reset', () => {
    vi.stubEnv('APP_BASE_DOMAIN', 'a.test');
    expect(env().APP_BASE_DOMAIN).toBe('a.test');
    vi.stubEnv('APP_BASE_DOMAIN', 'b.test');
    expect(env().APP_BASE_DOMAIN).toBe('a.test');
    __resetEnvForTests();
    expect(env().APP_BASE_DOMAIN).toBe('b.test');
  });
});
