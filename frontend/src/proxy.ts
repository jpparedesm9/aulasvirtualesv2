import { NextResponse, type NextRequest } from 'next/server';
import { isPlatformHost, normalizeHost } from '@/lib/tenant/host';
import { buildCsp, randomNonce } from '@/lib/security/csp';
import { COOKIE } from '@/lib/auth/cookies';
import { isExpired } from '@/lib/auth/jwt';

/**
 * Proxy de Next (antes middleware):
 *  1. host → kind (platform|tenant) → reescritura al segmento interno /platform o /tenant (los route groups
 *     no sirven: su nombre no forma parte de la ruta y ambos definirían `/`). Una petición directa a
 *     /tenant/x se reescribe a /<kind>/tenant/x, que no existe → 404.
 *  2. CSP con nonce por respuesta (orígenes S3 del tenant vía cookie av_csp que fija el layout raíz)
 *  3. guardias de sesión: rutas protegidas sin av_at → /login; access caducado con av_rt → /bff/auth/refresh
 * No hace I/O: nunca llama al backend.
 */
const PASSTHROUGH = [/^\/bff\//, /^\/api\//, /^\/_next\//, /^\/brand\//, /^\/favicon\.ico$/];
const PROTECTED_TENANT = [/^\/admin(\/|$)/, /^\/profile(\/|$)/, /^\/design(\/|$)/];
const PROTECTED_PLATFORM = [/^\/console(\/|$)/];

export function proxy(request: NextRequest) {
  const url = request.nextUrl;
  const host = normalizeHost(request.headers.get('host'));
  const baseDomain = process.env.APP_BASE_DOMAIN || 'localhost';
  const kind: 'platform' | 'tenant' = isPlatformHost(host, baseDomain) ? 'platform' : 'tenant';
  const nonce = randomNonce();

  const requestHeaders = new Headers(request.headers);
  requestHeaders.set('x-tenant-host', host);
  requestHeaders.set('x-tenant-kind', kind);
  requestHeaders.set('x-nonce', nonce);

  const extra = request.cookies.get('av_csp')?.value ?? '';
  const origins = extra.split(' ').filter(Boolean);
  const csp = buildCsp(nonce, { imgOrigins: origins, connectOrigins: origins });
  // Next lee el nonce de la CSP de la *petición* para firmar sus scripts inline.
  requestHeaders.set('Content-Security-Policy', csp);

  const path = url.pathname;
  const passthrough = PASSTHROUGH.some((re) => re.test(path));

  if (!passthrough) {
    const access = request.cookies.get(COOKIE.access)?.value ?? null;
    const refresh = request.cookies.get(COOKIE.refresh)?.value ?? null;
    const sessionKind = request.cookies.get(COOKIE.kind)?.value ?? null;
    // La raíz del tenant (inicio) exige sesión; la raíz de plataforma (landing) no.
    const isProtected = kind === 'tenant'
      ? path === '/' || PROTECTED_TENANT.some((re) => re.test(path))
      : PROTECTED_PLATFORM.some((re) => re.test(path));

    if (isProtected) {
      const next = encodeURIComponent(path + (url.search || ''));
      const toLogin = () => NextResponse.redirect(new URL(`/login?next=${next}`, url.origin));
      const toRefresh = () => NextResponse.redirect(new URL(`/bff/auth/refresh?next=${next}`, url.origin));
      if (!access || isExpired(access)) return refresh && kind === 'tenant' ? toRefresh() : toLogin();
      if (kind === 'platform' && sessionKind !== 'PLATFORM') return toLogin();
      if (kind === 'tenant' && sessionKind === 'PLATFORM') return toLogin();
    }
  }

  const response = passthrough
    ? NextResponse.next({ request: { headers: requestHeaders } })
    : NextResponse.rewrite(new URL(`/${kind}${path === '/' ? '' : path}${url.search}`, url.origin), { request: { headers: requestHeaders } });

  response.headers.set('Content-Security-Policy', csp);
  response.headers.set('X-Content-Type-Options', 'nosniff');
  response.headers.set('Referrer-Policy', 'strict-origin-when-cross-origin');
  response.headers.set('Permissions-Policy', 'camera=(), microphone=(), geolocation=()');
  return response;
}

export const config = {
  matcher: ['/((?!_next/static|_next/image|favicon.ico|brand/).*)'],
};
