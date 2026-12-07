import { NextResponse, type NextRequest } from 'next/server';
import { isPlatformHost, normalizeHost } from '@/lib/tenant/host';
import { buildCsp, originOf, randomNonce } from '@/lib/security/csp';
import { COOKIE } from '@/lib/auth/cookies';
import { isExpired } from '@/lib/auth/jwt';
import { applyCookies, clearSessionCookies } from '@/lib/auth/session';
import { hasRetryMark, stripMarks } from '@/lib/auth/retry-mark';
import { DEFAULT_PAGOPLUX_ORIGINS, isPaymentPath } from '@/lib/pagoplux/origins';

/**
 * File: proxy.ts
 *
 * Next proxy (formerly middleware): entry point of every page request. Resolves the institution (multi-institution by host),
 * sets the CSP and applies the session guards. It does no I/O: it never calls the backend.
 *
 * About:
 *
 *  1. host → kind (platform|tenant) → rewrite to the internal segment /platform or /tenant (route groups
 *     do not work: their name is not part of the path and both would define `/`). A direct request to
 *     /tenant/x is rewritten to /<kind>/tenant/x, which does not exist → 404.
 *  2. CSP with a nonce per response (platform S3 origins from STORAGE_ORIGINS, read from process.env)
 *  3. session guards (the tenant root is the public landing page and is only refreshed softly, see below): protected routes without a valid av_at → /login; if it is a tenant and av_kind=USER (cookie Path=/,
 *     av_rt is not visible here: Path=/bff/auth) → /bff/auth/refresh. Exceptions: prefetches (Next-Router-Prefetch,
 *     Purpose/Sec-Purpose: prefetch) get a 401 without redirecting (so they do not rotate the refresh token in parallel), and a URL with
 *     `r=1` (we already came back from a rejected refresh) without a valid av_at closes the session through /bff/auth/logout instead of refreshing.
 *
 * Headers it sets on the request for the Server Components (read with <tenantRequest> and in the layouts):
 *
 *    x-tenant-host - Normalized host (<normalizeHost>).
 *    x-tenant-kind - `platform` or `tenant`.
 *    x-nonce       - CSP nonce of this response.
 *    x-pathname    - Requested path with query (layouts do not see the URL and use it for `next`).
 *    x-preview     - `1` if the URL carries `preview=1` (preview mode: the layouts omit the shell).
 *
 * See Also:
 *
 *    <buildCsp>, <safeNext>, <hasRetryMark>
 */

/**
 * Constant: PASSTHROUGH
 *
 * Routes that are neither rewritten nor go through the session guards (BFF, route API, Next statics, brand, landing, favicon and
 * `theme.css`). They still receive nonce, CSP and security headers.
 */
const PASSTHROUGH = [/^\/bff\//, /^\/api\//, /^\/_next\//, /^\/brand\//, /^\/landing\//, /^\/favicon\.ico$/, /^\/theme\.css$/];
/**
 * Constant: PROTECTED_TENANT
 *
 * Routes of an institution that require a valid `av_at`. The root `/` is not here on purpose: it is the public landing page (see the soft
 * protection of the root in <proxy>).
 */
const PROTECTED_TENANT = [/^\/admin(\/|$)/, /^\/profile(\/|$)/, /^\/design(\/|$)/, /^\/meet(\/|$)/];
/**
 * Constant: PROTECTED_PLATFORM
 *
 * Platform-domain routes that require a platform session (`av_kind=PLATFORM`). The root is the public landing page.
 */
const PROTECTED_PLATFORM = [/^\/console(\/|$)/];
/**
 * Constant: SSO_CALLBACK
 *
 * Central SSO return: it only exists on the main domain (on an institution it is 404; the admin portal does not serve it).
 */
const SSO_CALLBACK = /^\/sso\/callback(\/|$)/;
/**
 * Constant: PLATFORM_LEGAL
 *
 * Privacy and terms: public pages of the main domain only (on an institution they are 404; the institution's login links to the main domain).
 */
const PLATFORM_LEGAL = /^\/(privacidad|terminos)(\/|$)/;

/**
 * Type: AppMode
 *
 * Deployment mode: `all` (dev/Docker, everything on one host), `public` (public Worker, no platform console) or `admin` (superadmin
 * portal). Same set as `APP_MODE` in <env>.
 */
type AppMode = 'all' | 'public' | 'admin';
/**
 * Function: appMode
 *
 * Reads `APP_MODE` from process.env (like STORAGE_ORIGINS): the proxy does not use env().
 *
 * Returns:
 *
 *    `public` or `admin` if the value matches; any other value (or absent) is `all`.
 */
function appMode(): AppMode {
  const m = process.env.APP_MODE;
  return m === 'public' || m === 'admin' ? m : 'all';
}
/**
 * Constant: PLATFORM_ONLY
 *
 * Superadmin portal routes as the browser sees them (the proxy rewrites them to /platform/...). In `public` mode they are 404 and in
 * `admin` mode they are the only ones served.
 */
const PLATFORM_ONLY = [/^\/login$/, /^\/console(\/|$)/];

/**
 * Function: isPrefetch
 *
 * Detects a Next/browser prefetch by `Next-Router-Prefetch`, `Purpose: prefetch` or a `Sec-Purpose` that contains `prefetch`.
 *
 * Parameters:
 *
 *    request - Incoming request.
 *
 * Returns:
 *
 *    `true` if it is a prefetch (the guards answer it with 401 instead of redirecting).
 */
function isPrefetch(request: NextRequest): boolean {
  const h = request.headers;
  return h.has('next-router-prefetch') || h.get('purpose') === 'prefetch' || (h.get('sec-purpose') ?? '').includes('prefetch');
}

/**
 * Function: proxy
 *
 * Entry point of the Next proxy (the complete flow is in the file comment).
 *
 * Order of decisions: kind by host (`admin` forces `platform`; <isPlatformHost> with `APP_BASE_DOMAIN`, `localhost` by default) →
 * internal headers and CSP → 404 for SSO/legal on an institution → restrictions by mode → session guards → rewrite to
 * `/<kind>/...` (or `next()` if passthrough) → security headers.
 *
 * Non-obvious rules:
 *
 *  - The CSP only grants extra origins per route: `/meet/*` (RealtimeKit, camera and microphone), `/design?preview=1` (self-framing),
 *    `/admin/certificates` (`blob:` in frame-src), `/pagar` (PagoPlux, plus `Cache-Control: no-store`). `blob:` in media-src goes on
 *    every institution page because the CSP is the document's and the upload dialog opens after client-side navigation.
 *  - With a `PLATFORM` session on an institution (or without `PLATFORM` on the platform) a protected route redirects to /login.
 *  - Dead cookies at the root are cleaned only after a refresh has already been attempted (`r=1`), so the trip is not repeated on every visit.
 *  - A prefetch without a valid session gets a 401 with `cache-control: no-store`.
 *
 * Parameters:
 *
 *    request - Incoming Next request.
 *
 * Returns:
 *
 *    Rewrite, redirect, 401/404 without a body, or `next()` if passthrough; always with CSP, `X-Content-Type-Options`, `Referrer-Policy` and `Permissions-Policy` (except the 401/404 and early redirects).
 */
export function proxy(request: NextRequest) {
  const url = request.nextUrl;
  const host = normalizeHost(request.headers.get('host'));
  const baseDomain = process.env.APP_BASE_DOMAIN || 'localhost';
  const mode = appMode();
  const kind: 'platform' | 'tenant' = mode === 'admin' || isPlatformHost(host, baseDomain) ? 'platform' : 'tenant';
  const nonce = randomNonce();

  const requestHeaders = new Headers(request.headers);
  requestHeaders.set('x-tenant-host', host);
  requestHeaders.set('x-tenant-kind', kind);
  requestHeaders.set('x-nonce', nonce);
  // Requested path (with query) and preview mode: the layouts do not see the URL and use them for `next` and to omit the shell.
  requestHeaders.set('x-pathname', url.pathname + (url.search || ''));
  requestHeaders.set('x-preview', url.searchParams.get('preview') === '1' ? '1' : '0');

  // Only well-formed origins (originOf discards garbage, `;` and quotes); 'null' is the opaque origin of data:/blob:.
  const parseOrigins = (raw: string | undefined) => (raw ?? '').split(/[\s,]+/).map(originOf).filter((o) => o && o !== 'null');
  const origins = parseOrigins(process.env.STORAGE_ORIGINS);
  // Bunny CDN (thumbnails): https only, with a host of letters, digits, dots and hyphens (URL admits e.g. quotes in the host).
  const strictHttps = (o: string) => /^https:\/\/[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:\d{1,5})?$/i.test(o);
  const mediaCdn = parseOrigins(process.env.MEDIA_CDN_ORIGINS).filter(strictHttps);
  // Own video service: the browser's PUT to the bucket (connect-src) and the embedded player (frame-src only, never media-src).
  const videoService = parseOrigins(process.env.VIDEO_SERVICE_ORIGINS);
  // Bucket of the video service's storage profile when it is not on a STORAGE_ORIGINS host (e.g. ComputeHub's OVH storage): the
  // browser PUTs the file straight to its presigned URL. connect-src only, strict https only: never img, frame, media or script.
  const videoUpload = parseOrigins(process.env.VIDEO_UPLOAD_ORIGINS).filter(strictHttps);
  // The video poster is served from the same delivery origin: img-src only (never media-src or script-src), and strict https only.
  const videoServiceImg = videoService.filter(strictHttps);
  // Only the meeting room (`/meet/*`, never another host or route) receives the RealtimeKit and Nexora origins and the camera/microphone permission. They are CSP source expressions, not URLs (they admit `*.` at the start of the host), so they do not go through originOf: strict https/wss host only. `script-src` never takes them: Nexora's script is inserted by the page's own nonce-trusted code (`strict-dynamic`).
  const inMeeting = kind === 'tenant' && url.pathname.startsWith('/meet/');
  const realtimeSource = (s: string) => /^(https|wss):\/\/(\*\.)?[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:\d{1,5})?$/i.test(s);
  const realtimeOrigins = inMeeting ? `${process.env.REALTIMEKIT_ORIGINS ?? ''} ${process.env.NEXORA_ORIGINS ?? ''}`.split(/[\s,]+/).filter(realtimeSource) : [];
  // The theme editor preview (/design?preview=1) is embedded by the app itself in a same-origin iframe; everything else still cannot be framed.
  const selfFraming = kind === 'tenant' && url.pathname === '/design' && requestHeaders.get('x-preview') === '1';
  // The certificate template preview shows the PDF in an <iframe> with a `blob:` URL: only that screen can frame `blob:`.
  const blobFrames = kind === 'tenant' && url.pathname === '/admin/certificates';
  // The material upload dialog opens the chosen video in a <video> with a `blob:` URL (codec and duration probe). It goes on every page
  // of the institution, not just /courses/*: the CSP is the document's and the dialog opens after client-side navigation from any of them.
  const blobMedia = kind === 'tenant';
  // SCORM content (SCORM_CONTENT_ORIGIN): the player embeds the content Worker's container. frame-src only and on every page of the
  // institution (the player is reached by client-side navigation from the classroom); never script-src, connect-src, img-src or media-src.
  const scormContent = kind === 'tenant' ? parseOrigins(process.env.SCORM_CONTENT_ORIGIN) : [];
  // PagoPlux payment page (`/pagar` exactly or `/pagar/…`, only on an institution): the Paybox and jQuery plus PAGOPLUX_ORIGINS (strict https
  // only). It is entered with a full navigation: the CSP is the document's, so no other page ever inherits it (spec §7).
  const inPayment = kind === 'tenant' && isPaymentPath(url.pathname);
  const paymentOrigins = inPayment ? [...DEFAULT_PAGOPLUX_ORIGINS, ...parseOrigins(process.env.PAGOPLUX_ORIGINS).filter(strictHttps)] : [];
  const csp = buildCsp(nonce, { imgOrigins: origins, connectOrigins: [...origins, ...videoService, ...videoUpload], frameOrigins: origins, mediaImgOrigins: [...mediaCdn, ...videoServiceImg], frameOnlyOrigins: [...videoService, ...scormContent], ...(realtimeOrigins.length > 0 ? { realtimeOrigins } : {}), ...(paymentOrigins.length > 0 ? { paymentOrigins } : {}) }, { dev: process.env.NODE_ENV === 'development', selfFraming, blobFrames, blobMedia });
  // Next reads the nonce from the *request's* CSP to sign its inline scripts.
  requestHeaders.set('Content-Security-Policy', csp);

  const path = url.pathname;
  const passthrough = PASSTHROUGH.some((re) => re.test(path));

  if (!passthrough && kind === 'tenant' && (SSO_CALLBACK.test(path) || PLATFORM_LEGAL.test(path))) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });

  if (!passthrough) {
    const platformOnly = PLATFORM_ONLY.some((re) => re.test(path));
    // Public Worker: the platform console and login do not exist (the admin portal serves them).
    if (mode === 'public' && kind === 'platform' && platformOnly) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });
    // Admin portal: only login and console; the root leads to the console and everything else to the login.
    if (mode === 'admin' && !platformOnly) return NextResponse.redirect(new URL(path === '/' ? '/console' : '/login', url.origin));
  }

  if (!passthrough) {
    const access = request.cookies.get(COOKIE.access)?.value ?? null;
    const sessionKind = request.cookies.get(COOKIE.kind)?.value ?? null;
    // The tenant root is the public landing page: it does not require a session (nor does the platform root, which is the landing).
    const isProtected = kind === 'tenant'
      ? PROTECTED_TENANT.some((re) => re.test(path))
      : PROTECTED_PLATFORM.some((re) => re.test(path));
    const requested = path + (url.search || '');
    const next = encodeURIComponent(requested);
    const toLogin = () => NextResponse.redirect(new URL(`/login?next=${next}`, url.origin));
    const toRefresh = () => NextResponse.redirect(new URL(`/bff/auth/refresh?next=${next}`, url.origin));
    const noAccess = !access || isExpired(access);
    // Soft protection of the tenant root: a student with a session (av_kind=USER) and an expired access is refreshed to see their dashboard;
    // whoever has no session (or the cookie is a platform one) sees the public landing page.
    if (kind === 'tenant' && path === '/' && sessionKind === 'USER' && noAccess) {
      // A prefetch never rotates the refresh token nor should it cache the visitor variant for someone who has a session.
      if (isPrefetch(request)) return new Response(null, { status: 401, headers: { 'cache-control': 'no-store' } });
      if (!hasRetryMark(requested)) return toRefresh();
      // The refresh was already attempted and there is no valid access: the dead cookies are cleaned (otherwise every visit would repeat the trip) and it goes back to the clean root, now as a visitor.
      return applyCookies(NextResponse.redirect(new URL(stripMarks(requested), url.origin)), clearSessionCookies(process.env.COOKIE_SECURE !== 'false')) as NextResponse;
    }

    if (isProtected) {
      if (noAccess) {
        if (isPrefetch(request)) return new Response(null, { status: 401, headers: { 'cache-control': 'no-store' } });
        if (hasRetryMark(requested)) return NextResponse.redirect(new URL(`/bff/auth/logout?next=${encodeURIComponent(stripMarks(requested))}`, url.origin));
        return kind === 'tenant' && sessionKind === 'USER' ? toRefresh() : toLogin();
      }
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
  // The room needs camera, microphone and screen sharing from its own origin; on the rest of the routes they remain disabled.
  // The payment page carries the payer's billing data: neither the browser nor an intermediary stores it (spec §5).
  if (inPayment) response.headers.set('Cache-Control', 'no-store');
  response.headers.set('Permissions-Policy', inMeeting ? 'camera=(self), microphone=(self), display-capture=(self), geolocation=()' : 'camera=(), microphone=(), geolocation=()');
  return response;
}

/**
 * Constant: config
 *
 * Next matcher: the proxy runs on everything except `_next/static`, `_next/image`, `favicon.ico`, `robots.txt`, `sitemap.xml`, `brand/`,
 * `landing/` and `payments/`.
 */
export const config = {
  matcher: ['/((?!_next/static|_next/image|favicon.ico|robots.txt|sitemap.xml|brand/|landing/|payments/).*)'],
};
