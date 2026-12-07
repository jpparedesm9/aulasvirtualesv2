// @vitest-environment node
import { NextRequest } from 'next/server';
import { config, proxy } from './proxy';

const b64url = (s: string) => btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
const jwt = (exp: number) => `${b64url('{"alg":"RS256"}')}.${b64url(JSON.stringify({ exp }))}.sig`;
const rewrittenTo = (res: Response) => res.headers.get('x-middleware-rewrite') ?? '';
const redirectedTo = (res: Response) => res.headers.get('location') ?? '';
const requestHeader = (res: Response, name: string) => res.headers.get(`x-middleware-request-${name}`) ?? '';

const originalBaseDomain = process.env.APP_BASE_DOMAIN;
beforeAll(() => { process.env.APP_BASE_DOMAIN = 'aulasvirtuales.cloud'; });
afterAll(() => {
  if (originalBaseDomain === undefined) delete process.env.APP_BASE_DOMAIN;
  else process.env.APP_BASE_DOMAIN = originalBaseDomain;
});
const future = () => Math.floor(Date.now() / 1000) + 600;
const tenantReq = (path: string, cookie?: string) =>
  new NextRequest(`https://inst.aulasvirtuales.cloud${path}`, { headers: { host: 'inst.aulasvirtuales.cloud', ...(cookie ? { cookie } : {}) } });
const platformReq = (path: string, cookie?: string) =>
  new NextRequest(`https://aulasvirtuales.cloud${path}`, { headers: { host: 'aulasvirtuales.cloud', ...(cookie ? { cookie } : {}) } });

describe('proxy', () => {
  it('rewrites platform host to the /platform segment and sets tenant headers + CSP', async () => {
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/register', { headers: { host: 'AulasVirtuales.cloud:443' } }));
    expect(rewrittenTo(res)).toContain('/platform/register');
    expect(requestHeader(res, 'x-tenant-host')).toBe('aulasvirtuales.cloud');
    expect(requestHeader(res, 'x-tenant-kind')).toBe('platform');
    expect(requestHeader(res, 'x-pathname')).toBe('/register');
    expect(requestHeader(res, 'x-preview')).toBe('0');
    expect(res.headers.get('content-security-policy')).toContain("script-src 'self' 'nonce-");
  });

  it('sets x-pathname with the query and x-preview only for ?preview=1', async () => {
    const on = await proxy(tenantReq('/design?preview=1', `av_at=${jwt(future())}; av_kind=USER`));
    expect(requestHeader(on, 'x-pathname')).toBe('/design?preview=1');
    expect(requestHeader(on, 'x-preview')).toBe('1');
    const off = await proxy(tenantReq('/design?preview=0', `av_at=${jwt(future())}; av_kind=USER`));
    expect(requestHeader(off, 'x-preview')).toBe('0');
  });

  it('passes /theme.css through without rewriting, keeping the tenant host header', async () => {
    const res = await proxy(tenantReq('/theme.css?v=3'));
    expect(rewrittenTo(res)).toBe('');
    expect(requestHeader(res, 'x-tenant-host')).toBe('inst.aulasvirtuales.cloud');
    expect(redirectedTo(res)).toBe('');
  });

  it("allows same-origin framing only for /design?preview=1", async () => {
    const cookie = `av_at=${jwt(future())}; av_kind=USER`;
    expect((await proxy(tenantReq('/design?preview=1', cookie))).headers.get('content-security-policy')).toContain("frame-ancestors 'self'");
    expect((await proxy(tenantReq('/design', cookie))).headers.get('content-security-policy')).toContain("frame-ancestors 'none'");
    expect((await proxy(tenantReq('/admin/theme?preview=1', cookie))).headers.get('content-security-policy')).toContain("frame-ancestors 'none'");
    expect((await proxy(platformReq('/design?preview=1'))).headers.get('content-security-policy')).toContain("frame-ancestors 'none'");
  });

  it('overwrites spoofed x-pathname / x-preview request headers', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/login', { headers: { host: 'inst.aulasvirtuales.cloud', 'x-pathname': '/evil', 'x-preview': '1' } }));
    expect(requestHeader(res, 'x-pathname')).toBe('/login');
    expect(requestHeader(res, 'x-preview')).toBe('0');
  });

  it('rewrites tenant host to the /tenant segment', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/login', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toContain('/tenant/login');
  });

  it('redirects protected tenant routes without session to /login?next=', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/admin/users', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fadmin%2Fusers');
  });

  it('redirects expired access with av_kind=USER (no av_rt visible) to /bff/auth/refresh?next=', async () => {
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(1)}; av_kind=USER` },
    });
    expect(redirectedTo(await proxy(req))).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile');
  });

  it.each([
    ['next-router-prefetch', { 'next-router-prefetch': '1' }],
    ['purpose: prefetch', { purpose: 'prefetch' }],
    ['sec-purpose: prefetch;prerender', { 'sec-purpose': 'prefetch;prerender' }],
  ])('answers 401 no-store (no redirect, no refresh) to a prefetch (%s) without a valid session', async (_n, extra) => {
    for (const cookie of [undefined, `av_at=${jwt(1)}; av_kind=USER`]) {
      const req = new NextRequest('https://inst.aulasvirtuales.cloud/admin/users', { headers: { host: 'inst.aulasvirtuales.cloud', ...extra, ...(cookie ? { cookie } : {}) } });
      const res = await proxy(req);
      expect(res.status).toBe(401);
      expect(res.headers.get('cache-control')).toBe('no-store');
      expect(redirectedTo(res)).toBe('');
    }
  });

  it('does not block a prefetch that carries a valid session', async () => {
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', 'next-router-prefetch': '1', cookie: `av_at=${jwt(future())}; av_kind=USER` },
    });
    expect(rewrittenTo(await proxy(req))).toContain('/tenant/profile');
  });

  it('with r=1 and an expired access, logs out (next without r/b) instead of refreshing again', async () => {
    const res = await proxy(tenantReq('/profile?x=1&r=1&b=1', `av_at=${jwt(1)}; av_kind=USER`));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/bff/auth/logout?next=%2Fprofile%3Fx%3D1');
  });

  it('with r=1 and no access cookie at all, logs out too', async () => {
    const res = await proxy(tenantReq('/admin/users?r=1', 'av_kind=USER'));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/bff/auth/logout?next=%2Fadmin%2Fusers');
  });

  it('with r=1 and a valid access, lets the request through (requireSession decides)', async () => {
    const res = await proxy(tenantReq('/profile?r=1', `av_at=${jwt(future())}; av_kind=USER`));
    expect(rewrittenTo(res)).toContain('/tenant/profile');
  });

  it('with only b=1 and expired access, still refreshes (the bounce is how av_rt arrives)', async () => {
    const res = await proxy(tenantReq('/profile?b=1', `av_at=${jwt(1)}; av_kind=USER`));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fprofile%3Fb%3D1');
  });

  it('redirects expired access without av_kind to /login', async () => {
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(1)}` },
    });
    expect(redirectedTo(await proxy(req))).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fprofile');
  });

  it('never refreshes on platform hosts (expired PLATFORM session -> /login)', async () => {
    const res = await proxy(platformReq('/console', `av_at=${jwt(1)}; av_kind=PLATFORM`));
    expect(redirectedTo(res)).toBe('https://aulasvirtuales.cloud/login?next=%2Fconsole');
  });

  it('lets a valid session through', async () => {
    const future = Math.floor(Date.now() / 1000) + 600;
    const req = new NextRequest('https://inst.aulasvirtuales.cloud/profile', {
      headers: { host: 'inst.aulasvirtuales.cloud', cookie: `av_at=${jwt(future)}; av_kind=USER` },
    });
    expect(rewrittenTo(await proxy(req))).toContain('/tenant/profile');
  });

  it('requires PLATFORM kind for console', async () => {
    const future = Math.floor(Date.now() / 1000) + 600;
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/console/tenants', {
      headers: { host: 'aulasvirtuales.cloud', cookie: `av_at=${jwt(future)}; av_kind=USER` },
    }));
    expect(redirectedTo(res)).toBe('https://aulasvirtuales.cloud/login?next=%2Fconsole%2Ftenants');
  });

  it('adds STORAGE_ORIGINS to img-src and connect-src, and nothing when unset', async () => {
    const req = () => new NextRequest('https://aulasvirtuales.cloud/register', { headers: { host: 'aulasvirtuales.cloud' } });
    try {
      process.env.STORAGE_ORIGINS = 'https://s3.example';
      const csp = (await proxy(req())).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("img-src 'self' data: https://s3.example");
      expect(csp).toContain("connect-src 'self' https://s3.example https://video.bunnycdn.com;");
      expect(csp).toContain("frame-src 'self' https://s3.example https://www.youtube-nocookie.com https://player.mediadelivery.net;");
      expect(csp).toContain("media-src 'self' https://s3.example;");
      delete process.env.STORAGE_ORIGINS;
      const bare = (await proxy(req())).headers.get('content-security-policy') ?? '';
      expect(bare).toContain("img-src 'self' data: https://i.ytimg.com;");
    } finally {
      delete process.env.STORAGE_ORIGINS;
    }
  });

  it('addsEveryStorageOriginIncludingTheEdgeToMediaSrc', async () => {
    try {
      process.env.STORAGE_ORIGINS = 'https://s3.example https://media.example';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("media-src 'self' https://s3.example https://media.example;");
      expect(csp).toContain("connect-src 'self' https://s3.example https://media.example https://video.bunnycdn.com;");
    } finally {
      delete process.env.STORAGE_ORIGINS;
    }
  });

  it('ignores malformed STORAGE_ORIGINS entries and keeps only the origin', async () => {
    try {
      process.env.STORAGE_ORIGINS = 'https://s3.example/path x;y';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("img-src 'self' data: https://s3.example https://i.ytimg.com;");
      expect(csp).toContain("connect-src 'self' https://s3.example https://video.bunnycdn.com;");
      expect(csp).not.toContain('x;y');
      expect(csp).not.toContain('/path');
    } finally {
      delete process.env.STORAGE_ORIGINS;
    }
  });

  it('adds MEDIA_CDN_ORIGINS to img-src only, ignoring malformed entries', async () => {
    try {
      process.env.MEDIA_CDN_ORIGINS = 'https://vz-test.b-cdn.net/ruta basura;x http://inseguro.example https://a.b-cdn.net"y';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("img-src 'self' data: https://i.ytimg.com https://vz-test.b-cdn.net;");
      expect(csp).toContain("connect-src 'self' https://video.bunnycdn.com;");
      expect(csp).not.toContain('basura');
      expect(csp).not.toContain('inseguro');
    } finally {
      delete process.env.MEDIA_CDN_ORIGINS;
    }
  });

  it('adds VIDEO_SERVICE_ORIGINS (comma or space separated) to connect-src and frame-src, never to media-src', async () => {
    try {
      process.env.VIDEO_SERVICE_ORIGINS = 'https://video.example.test, https://acct.r2.example.test/ruta;basura';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      expect(csp).toContain("connect-src 'self' https://video.example.test https://acct.r2.example.test https://video.bunnycdn.com;");
      expect(csp).toContain("frame-src 'self' https://video.example.test https://acct.r2.example.test https://www.youtube-nocookie.com");
      expect(csp).not.toMatch(/media-src[^;]*video\.example\.test/);
      expect(csp).not.toContain('basura');
    } finally {
      delete process.env.VIDEO_SERVICE_ORIGINS;
    }
  });

  it('adds VIDEO_SERVICE_ORIGINS to img-src (poster), dropping non-https origins, and keeps them out of media-src and script-src', async () => {
    try {
      process.env.VIDEO_SERVICE_ORIGINS = 'https://video.example.test http://inseguro.example https://a.example.test"y';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      const directive = (name: string) => csp.split('; ').find((d) => d.startsWith(`${name} `)) ?? '';
      expect(directive('img-src')).toContain('https://video.example.test');
      expect(directive('img-src')).not.toContain('inseguro');
      expect(directive('media-src')).not.toContain('video.example.test');
      expect(directive('script-src')).not.toContain('video.example.test');
    } finally {
      delete process.env.VIDEO_SERVICE_ORIGINS;
    }
  });

  it('adds VIDEO_UPLOAD_ORIGINS (strict https) only to connect-src: the browser PUT to the video bucket, never img, frame, media or script', async () => {
    try {
      process.env.VIDEO_UPLOAD_ORIGINS = 'https://s3.bhs.example.test, http://inseguro.example https://b.example.test/ruta;basura';
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      const directive = (name: string) => csp.split('; ').find((d) => d.startsWith(`${name} `)) ?? '';
      expect(directive('connect-src')).toContain('https://s3.bhs.example.test');
      expect(directive('connect-src')).toContain('https://b.example.test');
      for (const name of ['img-src', 'frame-src', 'media-src', 'script-src']) expect(directive(name)).not.toContain('s3.bhs.example.test');
      expect(csp).not.toContain('inseguro');
      expect(csp).not.toContain('basura');
    } finally {
      delete process.env.VIDEO_UPLOAD_ORIGINS;
    }
  });

  it('frameSrcIncludesTheScormContentOrigin', async () => {
    const cookie = `av_at=${jwt(future())}; av_kind=USER`;
    const directive = (csp: string, name: string) => csp.split(';').map((d) => d.trim()).find((d) => d.startsWith(`${name} `)) ?? '';
    try {
      process.env.SCORM_CONTENT_ORIGIN = 'https://aulas-contenido.kiwikoders.com/ruta;basura';
      const tenant = (await proxy(tenantReq('/courses/c1/scorm/i1', cookie))).headers.get('content-security-policy') ?? '';
      expect(directive(tenant, 'frame-src')).toContain('https://aulas-contenido.kiwikoders.com');
      expect(tenant).not.toContain('basura');
      // Solo el marco: ni scripts, ni conexiones, ni medios, ni imágenes.
      for (const d of ['script-src', 'connect-src', 'media-src', 'img-src']) expect(directive(tenant, d)).not.toContain('aulas-contenido');
      // En toda página de la institución (se llega al reproductor navegando en el cliente), nunca en la plataforma.
      expect(directive((await proxy(tenantReq('/courses/c1', cookie))).headers.get('content-security-policy') ?? '', 'frame-src')).toContain('https://aulas-contenido.kiwikoders.com');
      expect((await proxy(platformReq('/register'))).headers.get('content-security-policy')).not.toContain('aulas-contenido');
      // El espejo de desarrollo y la e2e sirven la contenedora desde el backend (http://localhost:8080).
      process.env.SCORM_CONTENT_ORIGIN = 'http://localhost:8080';
      expect(directive((await proxy(tenantReq('/courses/c1/scorm/i1', cookie))).headers.get('content-security-policy') ?? '', 'frame-src')).toContain('http://localhost:8080');
    } finally {
      delete process.env.SCORM_CONTENT_ORIGIN;
    }
    expect(directive((await proxy(tenantReq('/courses/c1/scorm/i1', cookie))).headers.get('content-security-policy') ?? '', 'frame-src')).not.toContain('localhost:8080');
  });

  it('leaves img-src unchanged without VIDEO_SERVICE_ORIGINS', async () => {
    delete process.env.VIDEO_SERVICE_ORIGINS;
    const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
    expect(csp).toContain("img-src 'self' data: https://i.ytimg.com;");
  });

  it('keeps the platform root public', async () => {
    expect(new URL(rewrittenTo(await proxy(platformReq('/')))).pathname).toBe('/platform');
  });

  it('keeps the tenant /maintenance screen public (visitors reach it)', async () => {
    expect(rewrittenTo(await proxy(tenantReq('/maintenance')))).toContain('/tenant/maintenance');
  });
  it('keeps the tenant /accesibilidad statement public (no login redirect)', async () => {
    expect(rewrittenTo(await proxy(tenantReq('/accesibilidad')))).toContain('/tenant/accesibilidad');
  });
  it('keeps the certificate verification pages public (no login redirect)', async () => {
    expect(rewrittenTo(await proxy(tenantReq('/verificar')))).toContain('/tenant/verificar');
    expect(rewrittenTo(await proxy(tenantReq('/verificar/ABCD-1234-EF56')))).toContain('/tenant/verificar/ABCD-1234-EF56');
  });
  it('lets the public certificate PDF route through without a session or a rewrite', async () => {
    const res = await proxy(tenantReq('/api/public/certificates/ABCD-1234-EF56/pdf'));
    expect(rewrittenTo(res)).toBe('');
    expect(redirectedTo(res)).toBe('');
  });
  it('protects «Mis certificados» (/profile/certificates) with the profile guard', async () => {
    expect(redirectedTo(await proxy(tenantReq('/profile/certificates')))).toContain('/login?next=%2Fprofile%2Fcertificates');
  });
  it('keeps tenant /login public', async () => {
    expect(rewrittenTo(await proxy(tenantReq('/login')))).toContain('/tenant/login');
  });

  it('redirects platform /console without session to /login?next=', async () => {
    expect(redirectedTo(await proxy(platformReq('/console')))).toBe('https://aulasvirtuales.cloud/login?next=%2Fconsole');
  });

  it('rejects a PLATFORM session on a tenant host', async () => {
    const res = await proxy(tenantReq('/admin', `av_at=${jwt(future())}; av_kind=PLATFORM`));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fadmin');
  });

  it('preserves the query string in next', async () => {
    const res = await proxy(tenantReq('/admin/users?page=2'));
    expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fadmin%2Fusers%3Fpage%3D2');
  });

  it('lets a valid PLATFORM session reach /console/tenants', async () => {
    const res = await proxy(platformReq('/console/tenants', `av_at=${jwt(future())}; av_kind=PLATFORM`));
    expect(rewrittenTo(res)).toContain('/platform/console/tenants');
  });

  it('uses the same nonce in the x-nonce header, the request CSP and the response CSP', async () => {
    const res = await proxy(platformReq('/register'));
    const nonce = requestHeader(res, 'x-nonce');
    expect(nonce).not.toBe('');
    expect(requestHeader(res, 'content-security-policy')).toContain(`'nonce-${nonce}'`);
    expect(res.headers.get('content-security-policy')).toContain(`'nonce-${nonce}'`);
  });

  it('does not expose internal segments: direct /tenant/x is re-prefixed and so unroutable', async () => {
    const res = await proxy(new NextRequest('https://aulasvirtuales.cloud/tenant/login', { headers: { host: 'aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toContain('/platform/tenant/login');
  });

  it('does not rewrite bff routes but still passes tenant headers', async () => {
    const res = await proxy(new NextRequest('https://inst.aulasvirtuales.cloud/bff/public/tenant', { headers: { host: 'inst.aulasvirtuales.cloud' } }));
    expect(rewrittenTo(res)).toBe('');
    expect(requestHeader(res, 'x-tenant-host')).toBe('inst.aulasvirtuales.cloud');
  });
});

describe('proxy app modes', () => {
  const withMode = async (mode: string | undefined, fn: () => Promise<void>) => {
    const previous = process.env.APP_MODE;
    if (mode === undefined) delete process.env.APP_MODE; else process.env.APP_MODE = mode;
    try { await fn(); } finally { if (previous === undefined) delete process.env.APP_MODE; else process.env.APP_MODE = previous; }
  };
  const adminReq = (path: string, cookie?: string) =>
    new NextRequest(`https://admin.aulasvirtuales.cloud${path}`, { headers: { host: 'admin.aulasvirtuales.cloud', ...(cookie ? { cookie } : {}) } });

  it('all (default) keeps the console and the login on the platform host', async () => {
    await withMode(undefined, async () => {
      expect(rewrittenTo(await proxy(platformReq('/login')))).toContain('/platform/login');
      expect(redirectedTo(await proxy(platformReq('/console/tenants')))).toContain('/login?next=');
    });
  });

  it('public hides the console and the platform login but keeps registration, tenants and the theme', async () => {
    await withMode('public', async () => {
      expect((await proxy(platformReq('/console/tenants'))).status).toBe(404);
      expect((await proxy(platformReq('/login'))).status).toBe(404);
      expect(rewrittenTo(await proxy(platformReq('/register')))).toContain('/platform/register');
      expect(rewrittenTo(await proxy(tenantReq('/login')))).toContain('/tenant/login');
      expect(rewrittenTo(await proxy(platformReq('/theme.css')))).toBe('');
    });
  });

  it('admin treats every host as platform and only serves the login and the console', async () => {
    await withMode('admin', async () => {
      const login = await proxy(adminReq('/login'));
      expect(rewrittenTo(login)).toContain('/platform/login');
      expect(requestHeader(login, 'x-tenant-kind')).toBe('platform');
      expect(redirectedTo(await proxy(adminReq('/')))).toContain('/console');
      expect(redirectedTo(await proxy(adminReq('/register')))).toContain('/login');
      expect(redirectedTo(await proxy(adminReq('/admin/users')))).toContain('/login');
      expect(redirectedTo(await proxy(adminReq('/console/tenants')))).toContain('/login?next=');
      const ok = await proxy(adminReq('/console/tenants', `av_at=${jwt(future())}; av_kind=PLATFORM`));
      expect(rewrittenTo(ok)).toContain('/platform/console/tenants');
    });
  });

  describe('tenant root (soft-protected home)', () => {
    it('lets a visitor without cookies through to the public home (rewrite to /tenant)', async () => {
      const res = await proxy(tenantReq('/'));
      expect(redirectedTo(res)).toBe('');
      expect(rewrittenTo(res)).toMatch(/\/tenant(\?|$)/);
    });

    it('refreshes an expired access with av_kind=USER', async () => {
      const res = await proxy(tenantReq('/', `av_at=${jwt(1)}; av_kind=USER`));
      expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2F');
    });

    it('refreshes when av_at is missing but av_kind=USER', async () => {
      const res = await proxy(tenantReq('/', 'av_kind=USER'));
      expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2F');
    });

    it('answers a prefetch of the root 401 no-store when av_kind=USER and the access is invalid (never caches the visitor variant for a signed-in user)', async () => {
      for (const cookie of [`av_at=${jwt(1)}; av_kind=USER`, 'av_kind=USER']) {
        const req = new NextRequest('https://inst.aulasvirtuales.cloud/', { headers: { host: 'inst.aulasvirtuales.cloud', 'next-router-prefetch': '1', cookie } });
        const res = await proxy(req);
        expect(res.status).toBe(401);
        expect(res.headers.get('cache-control')).toBe('no-store');
        expect(redirectedTo(res)).toBe('');
      }
    });

    it('lets a visitor prefetch of the root through', async () => {
      const req = new NextRequest('https://inst.aulasvirtuales.cloud/', { headers: { host: 'inst.aulasvirtuales.cloud', 'next-router-prefetch': '1' } });
      const res = await proxy(req);
      expect(res.status).toBe(200);
      expect(rewrittenTo(res)).toMatch(/\/tenant(\?|$)/);
    });

    it('expired access without av_kind, or with PLATFORM kind, falls through to the public home', async () => {
      for (const cookie of [`av_at=${jwt(1)}`, `av_at=${jwt(1)}; av_kind=PLATFORM`, `av_at=${jwt(future())}; av_kind=PLATFORM`]) {
        const res = await proxy(tenantReq('/', cookie));
        expect(redirectedTo(res)).toBe('');
        expect(rewrittenTo(res)).toMatch(/\/tenant(\?|$)/);
      }
    });

    it('r=1 + expired access + USER (refresh already tried): clears the dead session cookies and redirects to the clean root', async () => {
      const res = await proxy(tenantReq('/?r=1', `av_at=${jwt(1)}; av_kind=USER`));
      expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/');
      const set = res.headers.getSetCookie();
      expect(set.find((c) => c.startsWith('av_at='))).toMatch(/Max-Age=0/);
      expect(set.find((c) => c.startsWith('av_kind='))).toMatch(/Max-Age=0/);
      expect(set.find((c) => c.startsWith('av_rt='))).toMatch(/Path=\/bff\/auth.*Max-Age=0|Max-Age=0.*Path=\/bff\/auth/);
    });

    it('r=1 with a valid access (a concurrent refresh succeeded) passes through untouched', async () => {
      const res = await proxy(tenantReq('/?r=1', `av_at=${jwt(future())}; av_kind=USER`));
      expect(redirectedTo(res)).toBe('');
      expect(res.headers.getSetCookie()).toEqual([]);
      expect(rewrittenTo(res)).toMatch(/\/tenant(\?|$)/);
    });

    it('does not loop: after the cleanup the request has no av_kind and is a plain visitor request', async () => {
      const res = await proxy(tenantReq('/', 'av_at=; '));
      expect(redirectedTo(res)).toBe('');
      expect(res.headers.getSetCookie()).toEqual([]);
    });

    it('lets a valid access through', async () => {
      const res = await proxy(tenantReq('/', `av_at=${jwt(future())}; av_kind=USER`));
      expect(redirectedTo(res)).toBe('');
      expect(rewrittenTo(res)).toMatch(/\/tenant(\?|$)/);
    });

    it('keeps /admin, /profile and /design strictly protected for visitors', async () => {
      for (const p of ['/admin', '/profile', '/design']) {
        expect(redirectedTo(await proxy(tenantReq(p)))).toBe(`https://inst.aulasvirtuales.cloud/login?next=${encodeURIComponent(p)}`);
      }
    });

    it('still applies the retry-mark loop protection on protected routes only', async () => {
      const res = await proxy(tenantReq('/admin?r=1', `av_at=${jwt(1)}; av_kind=USER`));
      expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/bff/auth/logout?next=%2Fadmin');
    });
  });

  describe('certificate template preview (/admin/certificates)', () => {
    const cookie = () => `av_at=${jwt(future())}; av_kind=USER`;
    const csp = async (path: string) => (await proxy(tenantReq(path, cookie()))).headers.get('content-security-policy') ?? '';

    it('lets the page frame blob: URLs (the preview PDF) only under /admin/certificates', async () => {
      expect(await csp('/admin/certificates')).toContain("frame-src 'self' blob:");
      for (const p of ['/admin/periods', '/admin/certificates-x', '/courses/c1', '/profile']) expect(await csp(p)).not.toMatch(/frame-src[^;]*blob:/);
    });
  });

  describe('local video probe (blob: in media-src)', () => {
    const cookie = () => `av_at=${jwt(future())}; av_kind=USER`;
    const directive = (csp: string, name: string) => csp.split(';').map((d) => d.trim()).find((d) => d.startsWith(`${name} `)) ?? '';

    // El diálogo de subida abre el vídeo elegido en un <video> con URL.createObjectURL (sonda de códec y duración). Sin `blob:` en
    // media-src la CSP rechaza la carga con MEDIA_ERR_SRC_NOT_SUPPORTED y la sonda lo toma por un códec no soportado: ninguna subida S3
    // de vídeo pasaba. Va en todas las páginas de la institución: el diálogo se abre tras navegar en el cliente desde cualquiera de ellas.
    it('every tenant page lets <video> load blob: URLs, and nothing else gains blob:', async () => {
      for (const p of ['/', '/courses', '/courses/c1', '/courses/c1/units/u1', '/profile', '/admin/periods']) {
        const csp = (await proxy(tenantReq(p, cookie()))).headers.get('content-security-policy') ?? '';
        expect(directive(csp, 'media-src'), p).toBe("media-src 'self' blob:");
        expect(directive(csp, 'frame-src'), p).not.toContain('blob:');
        expect(csp, p).not.toContain('worker-src');
      }
    });

    it('platform pages keep media-src without blob:', async () => {
      const csp = (await proxy(platformReq('/register'))).headers.get('content-security-policy') ?? '';
      expect(directive(csp, 'media-src')).toBe("media-src 'self'");
    });
  });

  describe('payment page (/pagar)', () => {
    const cookie = () => `av_at=${jwt(future())}; av_kind=USER`;
    const DEFAULTS = ['https://sandbox-paybox.pagoplux.com', 'https://paybox.pagoplux.com', 'https://code.jquery.com'];
    const directive = (policy: string, name: string) => policy.split(';').map((d) => d.trim()).find((d) => d.startsWith(`${name} `)) ?? '';
    const cspOf = (res: Response) => res.headers.get('content-security-policy') ?? '';

    it('pagarRouteGetsPaymentOrigins', async () => {
      for (const path of ['/pagar?purpose=MEMBERSHIP&ref=s1&return=%2Fprofile%2Fmembership', '/pagar', '/pagar/']) {
        const res = await proxy(tenantReq(path));
        expect(rewrittenTo(res)).toContain('/tenant/pagar');
        const csp = cspOf(res);
        for (const name of ['script-src', 'style-src', 'font-src', 'img-src', 'connect-src', 'frame-src', 'form-action']) {
          for (const o of DEFAULTS) expect(directive(csp, name)).toContain(o);
        }
        expect(csp).not.toContain('unsafe-eval');
        // la petición lleva la misma CSP (Next firma sus scripts con ese nonce)
        expect(requestHeader(res, 'content-security-policy')).toBe(csp);
      }
    });

    it('adds well-formed https PAGOPLUX_ORIGINS and drops the rest', async () => {
      process.env.PAGOPLUX_ORIGINS = "https://extra.pagoplux.com, http://plain.example https://a.example'x;script-src basura https://fonts.example/path";
      try {
        const csp = cspOf(await proxy(tenantReq('/pagar')));
        expect(directive(csp, 'frame-src')).toContain('https://extra.pagoplux.com');
        expect(directive(csp, 'font-src')).toContain('https://fonts.example');
        expect(csp).not.toContain('fonts.example/path');
        expect(csp).not.toContain('plain.example');
        expect(csp).not.toContain('a.example');
        expect(csp.match(/script-src /g)).toHaveLength(1);
        // nunca fuera de /pagar
        expect(cspOf(await proxy(tenantReq('/unirse')))).not.toContain('extra.pagoplux.com');
      } finally { delete process.env.PAGOPLUX_ORIGINS; }
    });

    it('otherRoutesDoNotGetPaymentOrigins', async () => {
      for (const path of ['/', '/admin/billing', '/unirse', '/unirse/retorno?sub=x', '/profile/membership', '/pagarx', '/pagar-algo', '/pagar.js', '/x/pagar', '/courses/pagar']) {
        const res = await proxy(tenantReq(path, cookie()));
        expect(redirectedTo(res)).toBe('');
        const csp = cspOf(res);
        expect(csp).toContain("script-src 'self' 'nonce-");
        expect(csp).not.toContain('pagoplux');
        expect(csp).not.toContain('code.jquery.com');
        expect(directive(csp, 'form-action')).toBe("form-action 'self'");
      }
    });

    it('platformHostsNeverGetPaymentOrigins', async () => {
      const csp = cspOf(await proxy(platformReq('/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY')));
      expect(csp).toContain("script-src 'self' 'nonce-");
      expect(csp).not.toContain('pagoplux');
      expect(csp).not.toContain('code.jquery.com');
    });

    it('pagarGetsNoStore', async () => {
      expect((await proxy(tenantReq('/pagar?purpose=PLAN&ref=BASIC%3AMONTHLY'))).headers.get('cache-control')).toBe('no-store');
      expect((await proxy(tenantReq('/pagar/'))).headers.get('cache-control')).toBe('no-store');
      expect((await proxy(tenantReq('/unirse'))).headers.get('cache-control')).toBeNull();
      expect((await proxy(tenantReq('/pagarx'))).headers.get('cache-control')).toBeNull();
    });
  });

  describe('meetings (/meet/*)', () => {
    const cookie = () => `av_at=${jwt(future())}; av_kind=USER`;
    const REALTIME = 'https://*.realtime.example wss://*.realtime.example';
    const withRealtime = async <T,>(fn: () => Promise<T>) => {
      process.env.REALTIMEKIT_ORIGINS = REALTIME;
      try { return await fn(); } finally { delete process.env.REALTIMEKIT_ORIGINS; }
    };

    it('relaxes camera and microphone only under /meet', async () => {
      const meet = await proxy(tenantReq('/meet/e1', cookie()));
      expect(meet.headers.get('permissions-policy')).toBe('camera=(self), microphone=(self), display-capture=(self), geolocation=()');
      for (const p of ['/', '/profile', '/courses/c1', '/meeting/e1', '/meet']) {
        expect((await proxy(tenantReq(p, cookie()))).headers.get('permissions-policy')).toBe('camera=(), microphone=(), geolocation=()');
      }
      expect((await proxy(platformReq('/register'))).headers.get('permissions-policy')).toBe('camera=(), microphone=(), geolocation=()');
    });

    it('redirects anonymous /meet to login', async () => {
      const res = await proxy(tenantReq('/meet/e1'));
      expect(redirectedTo(res)).toBe('https://inst.aulasvirtuales.cloud/login?next=%2Fmeet%2Fe1');
      expect(redirectedTo(await proxy(tenantReq('/meet/e1', `av_at=${jwt(1)}; av_kind=USER`)))).toBe('https://inst.aulasvirtuales.cloud/bff/auth/refresh?next=%2Fmeet%2Fe1');
    });

    it('lets a signed-in user through to the page', async () => {
      expect(rewrittenTo(await proxy(tenantReq('/meet/e1', cookie())))).toContain('/tenant/meet/e1');
    });

    it('adds REALTIMEKIT_ORIGINS (and worker-src, blob media) to the CSP only under /meet', async () => {
      await withRealtime(async () => {
        const csp = (await proxy(tenantReq('/meet/e1', cookie()))).headers.get('content-security-policy') ?? '';
        expect(csp).toContain('https://*.realtime.example wss://*.realtime.example');
        expect(csp).toContain("worker-src 'self' blob:;");
        expect(csp).toContain("media-src 'self' blob:;");
        const other = (await proxy(tenantReq('/profile', cookie()))).headers.get('content-security-policy') ?? '';
        expect(other).not.toContain('realtime.example');
        expect(other).not.toContain('worker-src');
        expect(other).not.toMatch(/(frame-src|worker-src)[^;]*blob:/);
      });
    });

    it('other routes keep camera and microphone disabled and have no worker-src', async () => {
      await withRealtime(async () => {
        const res = await proxy(tenantReq('/courses/c1', cookie()));
        expect(res.headers.get('permissions-policy')).toBe('camera=(), microphone=(), geolocation=()');
        expect(res.headers.get('content-security-policy')).not.toContain('worker-src');
      });
    });

    it('drops malformed REALTIMEKIT_ORIGINS entries', async () => {
      process.env.REALTIMEKIT_ORIGINS = "https://ok.example;script-src http://plain.example https://a.example'x https://*.good.example wss://ws.example";
      try {
        const csp = (await proxy(tenantReq('/meet/e1', cookie()))).headers.get('content-security-policy') ?? '';
        expect(csp).toContain('https://*.good.example wss://*.good.example wss://ws.example');
        expect(csp).not.toContain('plain.example');
        expect(csp).not.toContain('a.example');
        expect(csp).not.toContain('ok.example');
        expect(csp.match(/script-src/g)).toHaveLength(1);
      } finally { delete process.env.REALTIMEKIT_ORIGINS; }
    });

    describe('NEXORA_ORIGINS', () => {
      const NEXORA = 'https://nexora.example';
      const withNexora = async <T,>(value: string, fn: () => Promise<T>) => {
        process.env.NEXORA_ORIGINS = value;
        try { return await fn(); } finally { delete process.env.NEXORA_ORIGINS; }
      };
      const policy = async (path: string) => (await proxy(tenantReq(path, cookie()))).headers.get('content-security-policy') ?? '';
      const directive = (csp: string, name: string) => csp.split(';').map((d) => d.trim()).find((d) => d.startsWith(`${name} `)) ?? '';

      it('nexoraOriginsAddConnectSrcWithWssTwinOnlyInMeet', async () => {
        await withNexora(NEXORA, async () => {
          const csp = await policy('/meet/e1');
          expect(directive(csp, 'connect-src')).toContain(`${NEXORA} wss://nexora.example`);
          expect(csp).toContain("worker-src 'self' blob:;");
          expect(csp).toContain("media-src 'self' blob:;");
          for (const path of ['/profile', '/courses/c1', '/meeting/e1']) {
            const other = await policy(path);
            expect(other).not.toContain('nexora.example');
            expect(other).not.toContain('worker-src');
          }
          expect((await proxy(platformReq('/meet/e1'))).headers.get('content-security-policy')).not.toContain('nexora.example');
        });
      });

      it('scriptSrcUnchanged', async () => {
        const script = async () => directive(await policy('/meet/e1'), 'script-src').replace(/'nonce-[^']+'/, "'nonce-N'");
        const without = await script();
        expect(without).toBe("script-src 'self' 'nonce-N' 'strict-dynamic'");
        await withNexora(NEXORA, async () => {
          expect(await script()).toBe(without);
          // img-src does not change either: AulasVirtuales sends no participant pictures to the element
          expect(directive(await policy('/meet/e1'), 'img-src')).not.toContain('nexora.example');
        });
      });

      it('invalidNexoraOriginDropped', async () => {
        await withNexora("http://plain.example https://bad.example;script-src https://a.example'x https://ok.example", async () => {
          const csp = await policy('/meet/e1');
          expect(directive(csp, 'connect-src')).toContain('https://ok.example wss://ok.example');
          for (const bad of ['plain.example', 'bad.example', 'a.example']) expect(csp).not.toContain(bad);
          expect(csp.match(/script-src/g)).toHaveLength(1);
        });
      });

      it('shares the list with REALTIMEKIT_ORIGINS', async () => {
        await withRealtime(() => withNexora(NEXORA, async () => {
          const connect = directive(await policy('/meet/e1'), 'connect-src');
          expect(connect).toContain('https://*.realtime.example wss://*.realtime.example');
          expect(connect).toContain(`${NEXORA} wss://nexora.example`);
        }));
      });
    });

    it('does not open the meeting policy on platform hosts', async () => {
      const res = await proxy(platformReq('/meet/e1'));
      expect(res.headers.get('permissions-policy')).toBe('camera=(), microphone=(), geolocation=()');
    });
  });

  it('serves the SSO callback on the main domain in both public modes and never on an institution host', async () => {
    for (const mode of [undefined, 'public']) {
      await withMode(mode, async () => {
        expect(rewrittenTo(await proxy(platformReq('/sso/callback/google?code=c&state=s')))).toContain('/platform/sso/callback/google?code=c&state=s');
        const onTenant = await proxy(tenantReq('/sso/callback/google?code=c&state=s'));
        expect(onTenant.status).toBe(404);
        expect(rewrittenTo(onTenant)).toBe('');
      });
    }
  });

  it('serves /privacidad and /terminos on the main domain in all and public modes, never on an institution host', async () => {
    for (const mode of [undefined, 'public']) {
      await withMode(mode, async () => {
        for (const page of ['/privacidad', '/terminos']) {
          const res = await proxy(platformReq(page));
          expect(res.status).toBe(200);
          expect(rewrittenTo(res)).toContain(`/platform${page}`);
          const onTenant = await proxy(tenantReq(page));
          expect(onTenant.status).toBe(404);
          expect(rewrittenTo(onTenant)).toBe('');
        }
      });
    }
  });

  it('admin mode does not serve /privacidad nor /terminos (the admin portal only has login and console)', async () => {
    await withMode('admin', async () => {
      for (const page of ['/privacidad', '/terminos']) {
        const res = await proxy(adminReq(page));
        expect(rewrittenTo(res)).toBe('');
        expect(redirectedTo(res)).toBe('https://admin.aulasvirtuales.cloud/login');
      }
    });
  });

  it('admin mode does not serve the SSO callback', async () => {
    await withMode('admin', async () => {
      const res = await proxy(adminReq('/sso/callback/google?code=c&state=s'));
      expect(rewrittenTo(res)).toBe('');
      expect(redirectedTo(res)).toBe('https://admin.aulasvirtuales.cloud/login');
    });
  });

  it('leaves the static files of public/ to the server: the payment logos of /pagar are not rewritten to the institution', () => {
    // la sintaxis del matcher de Next es la de una expresión regular anclada para este patrón
    const matched = (path: string) => new RegExp(`^${config.matcher[0]}$`).test(path);
    expect(matched('/payments/pagoplux.svg')).toBe(false);
    expect(matched('/payments/paypal.svg')).toBe(false);
    expect(matched('/brand/logo.svg')).toBe(false);
    expect(matched('/pagar')).toBe(true);
    expect(matched('/admin/billing')).toBe(true);
  });
});
