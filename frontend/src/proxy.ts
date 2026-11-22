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
 * Proxy de Next (antes middleware): punto de entrada de toda petición de página. Resuelve la institución (multi-institución por host),
 * fija la CSP y aplica las guardias de sesión. No hace I/O: nunca llama al backend.
 *
 * About:
 *
 *  1. host → kind (platform|tenant) → reescritura al segmento interno /platform o /tenant (los route groups
 *     no sirven: su nombre no forma parte de la ruta y ambos definirían `/`). Una petición directa a
 *     /tenant/x se reescribe a /<kind>/tenant/x, que no existe → 404.
 *  2. CSP con nonce por respuesta (orígenes S3 de la plataforma desde STORAGE_ORIGINS, leído de process.env)
 *  3. guardias de sesión (la raíz del tenant es la portada pública y solo se refresca de forma blanda, ver más abajo): rutas protegidas sin av_at válido → /login; si es un tenant y av_kind=USER (cookie Path=/,
 *     av_rt no es visible aquí: Path=/bff/auth) → /bff/auth/refresh. Excepciones: los prefetch (Next-Router-Prefetch,
 *     Purpose/Sec-Purpose: prefetch) reciben 401 sin redirigir (así no rotan el refresh token en paralelo), y una URL con
 *     `r=1` (ya volvimos de un refresh rechazado) sin av_at válido cierra la sesión por /bff/auth/logout en vez de refrescar.
 *
 * Cabeceras que fija en la petición para los Server Components (se leen con <tenantRequest> y en los layouts):
 *
 *    x-tenant-host - Host normalizado (<normalizeHost>).
 *    x-tenant-kind - `platform` o `tenant`.
 *    x-nonce       - Nonce de la CSP de esta respuesta.
 *    x-pathname    - Ruta solicitada con query (los layouts no ven la URL y la usan para `next`).
 *    x-preview     - `1` si la URL trae `preview=1` (modo vista previa: los layouts omiten el shell).
 *
 * See Also:
 *
 *    <buildCsp>, <safeNext>, <hasRetryMark>
 */

/**
 * Constant: PASSTHROUGH
 *
 * Rutas que no se reescriben ni pasan por las guardias de sesión (BFF, API de rutas, estáticos de Next, marca, landing, favicon y
 * `theme.css`). Siguen recibiendo nonce, CSP y cabeceras de seguridad.
 */
const PASSTHROUGH = [/^\/bff\//, /^\/api\//, /^\/_next\//, /^\/brand\//, /^\/landing\//, /^\/favicon\.ico$/, /^\/theme\.css$/];
/**
 * Constant: PROTECTED_TENANT
 *
 * Rutas de una institución que exigen `av_at` válido. La raíz `/` no está aquí a propósito: es la portada pública (ver la protección
 * blanda de la raíz en <proxy>).
 */
const PROTECTED_TENANT = [/^\/admin(\/|$)/, /^\/profile(\/|$)/, /^\/design(\/|$)/, /^\/meet(\/|$)/];
/**
 * Constant: PROTECTED_PLATFORM
 *
 * Rutas del dominio de plataforma que exigen sesión de plataforma (`av_kind=PLATFORM`). La raíz es la landing pública.
 */
const PROTECTED_PLATFORM = [/^\/console(\/|$)/];
/**
 * Constant: SSO_CALLBACK
 *
 * Regreso central del SSO: solo existe en el dominio principal (en una institución es 404; el portal admin no lo sirve).
 */
const SSO_CALLBACK = /^\/sso\/callback(\/|$)/;
/**
 * Constant: PLATFORM_LEGAL
 *
 * Privacidad y términos: páginas públicas solo del dominio principal (en una institución son 404; el login de la institución enlaza al dominio principal).
 */
const PLATFORM_LEGAL = /^\/(privacidad|terminos)(\/|$)/;

/**
 * Type: AppMode
 *
 * Modo de despliegue: `all` (dev/Docker, todo en un host), `public` (Worker público, sin consola de plataforma) o `admin` (portal
 * superadmin). Mismo conjunto que `APP_MODE` en <env>.
 */
type AppMode = 'all' | 'public' | 'admin';
/**
 * Function: appMode
 *
 * Lee `APP_MODE` de process.env (como STORAGE_ORIGINS): el proxy no usa env().
 *
 * Returns:
 *
 *    `public` o `admin` si el valor coincide; cualquier otro valor (o ausente) es `all`.
 */
function appMode(): AppMode {
  const m = process.env.APP_MODE;
  return m === 'public' || m === 'admin' ? m : 'all';
}
/**
 * Constant: PLATFORM_ONLY
 *
 * Rutas del portal superadmin tal como las ve el navegador (el proxy las reescribe a /platform/...). En modo `public` son 404 y en
 * modo `admin` son las únicas servidas.
 */
const PLATFORM_ONLY = [/^\/login$/, /^\/console(\/|$)/];

/**
 * Function: isPrefetch
 *
 * Detecta un prefetch de Next/navegador por `Next-Router-Prefetch`, `Purpose: prefetch` o `Sec-Purpose` que contenga `prefetch`.
 *
 * Parameters:
 *
 *    request - Petición entrante.
 *
 * Returns:
 *
 *    `true` si es un prefetch (las guardias le responden 401 en vez de redirigir).
 */
function isPrefetch(request: NextRequest): boolean {
  const h = request.headers;
  return h.has('next-router-prefetch') || h.get('purpose') === 'prefetch' || (h.get('sec-purpose') ?? '').includes('prefetch');
}

/**
 * Function: proxy
 *
 * Punto de entrada del proxy de Next (el flujo completo está en el comentario del archivo).
 *
 * Orden de decisiones: kind por host (`admin` fuerza `platform`; <isPlatformHost> con `APP_BASE_DOMAIN`, por defecto `localhost`) →
 * cabeceras internas y CSP → 404 para SSO/legal en una institución → restricciones por modo → guardias de sesión → rewrite a
 * `/<kind>/...` (o `next()` si es passthrough) → cabeceras de seguridad.
 *
 * Reglas no obvias:
 *
 *  - La CSP solo concede orígenes extra por ruta: `/meet/*` (RealtimeKit, cámara y micrófono), `/design?preview=1` (autoenmarcado),
 *    `/admin/certificates` (`blob:` en frame-src), `/pagar` (PagoPlux, además `Cache-Control: no-store`). `blob:` en media-src va en
 *    toda página de institución porque la CSP es la del documento y el diálogo de subida se abre tras navegar en el cliente.
 *  - Con sesión `PLATFORM` en una institución (o sin `PLATFORM` en plataforma) una ruta protegida redirige a /login.
 *  - Las cookies muertas de la raíz se limpian solo tras un refresh ya intentado (`r=1`), para no repetir el viaje en cada visita.
 *  - Un prefetch sin sesión válida recibe 401 con `cache-control: no-store`.
 *
 * Parameters:
 *
 *    request - Petición entrante de Next.
 *
 * Returns:
 *
 *    Rewrite, redirección, 401/404 sin cuerpo, o `next()` si es passthrough; siempre con CSP, `X-Content-Type-Options`, `Referrer-Policy` y `Permissions-Policy` (salvo los 401/404 y redirecciones tempranas).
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
  // Ruta solicitada (con query) y modo vista previa: los layouts no ven la URL y los usan para `next` y para omitir el shell.
  requestHeaders.set('x-pathname', url.pathname + (url.search || ''));
  requestHeaders.set('x-preview', url.searchParams.get('preview') === '1' ? '1' : '0');

  // Solo orígenes bien formados (originOf descarta basura, `;` y comillas); 'null' es el origen opaco de data:/blob:.
  const parseOrigins = (raw: string | undefined) => (raw ?? '').split(/[\s,]+/).map(originOf).filter((o) => o && o !== 'null');
  const origins = parseOrigins(process.env.STORAGE_ORIGINS);
  // CDN de Bunny (miniaturas): solo https con host de letras, dígitos, puntos y guiones (URL admite p. ej. comillas en el host).
  const strictHttps = (o: string) => /^https:\/\/[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:\d{1,5})?$/i.test(o);
  const mediaCdn = parseOrigins(process.env.MEDIA_CDN_ORIGINS).filter(strictHttps);
  // Servicio de vídeo propio: el PUT del navegador al bucket (connect-src) y el reproductor incrustado (solo frame-src, nunca media-src).
  const videoService = parseOrigins(process.env.VIDEO_SERVICE_ORIGINS);
  // El póster del vídeo se sirve desde el mismo origen de entrega: solo img-src (nunca media-src ni script-src), y solo https estricto.
  const videoServiceImg = videoService.filter(strictHttps);
  // Solo la sala de reunión (`/meet/*`, nunca otro host ni otra ruta) recibe los orígenes de RealtimeKit y el permiso de cámara/micrófono. Son expresiones de fuente de CSP, no URL (admiten `*.` al inicio del host), así que no pasan por originOf: solo https/wss con host estricto.
  const inMeeting = kind === 'tenant' && url.pathname.startsWith('/meet/');
  const realtimeSource = (s: string) => /^(https|wss):\/\/(\*\.)?[a-z0-9]([a-z0-9.-]*[a-z0-9])?(:\d{1,5})?$/i.test(s);
  const realtimeOrigins = inMeeting ? (process.env.REALTIMEKIT_ORIGINS ?? '').split(/[\s,]+/).filter(realtimeSource) : [];
  // La vista previa del editor de tema (/design?preview=1) la incrusta la propia app en un iframe del mismo origen; el resto sigue sin poder enmarcarse.
  const selfFraming = kind === 'tenant' && url.pathname === '/design' && requestHeaders.get('x-preview') === '1';
  // La vista previa de las plantillas de certificado muestra el PDF en un <iframe> con una URL `blob:`: solo esa pantalla puede enmarcar `blob:`.
  const blobFrames = kind === 'tenant' && url.pathname === '/admin/certificates';
  // El diálogo de subida de material abre el vídeo elegido en un <video> con una URL `blob:` (sonda de códec y duración). Va en toda página
  // de la institución, no solo en /courses/*: la CSP es la del documento y el diálogo se abre tras navegar en el cliente desde cualquiera.
  const blobMedia = kind === 'tenant';
  // Contenido SCORM (SCORM_CONTENT_ORIGIN): el reproductor incrusta la contenedora del Worker de contenido. Solo frame-src y en toda página de la
  // institución (se llega al reproductor navegando en el cliente desde el aula); nunca script-src, connect-src, img-src ni media-src.
  const scormContent = kind === 'tenant' ? parseOrigins(process.env.SCORM_CONTENT_ORIGIN) : [];
  // Página de pago de PagoPlux (`/pagar` exacto o `/pagar/…`, solo en una institución): el Paybox y jQuery más PAGOPLUX_ORIGINS (solo https
  // estricto). Se entra con navegación completa: la CSP es la del documento, así que el resto de páginas nunca la heredan (spec §7).
  const inPayment = kind === 'tenant' && isPaymentPath(url.pathname);
  const paymentOrigins = inPayment ? [...DEFAULT_PAGOPLUX_ORIGINS, ...parseOrigins(process.env.PAGOPLUX_ORIGINS).filter(strictHttps)] : [];
  const csp = buildCsp(nonce, { imgOrigins: origins, connectOrigins: [...origins, ...videoService], frameOrigins: origins, mediaImgOrigins: [...mediaCdn, ...videoServiceImg], frameOnlyOrigins: [...videoService, ...scormContent], ...(realtimeOrigins.length > 0 ? { realtimeOrigins } : {}), ...(paymentOrigins.length > 0 ? { paymentOrigins } : {}) }, { dev: process.env.NODE_ENV === 'development', selfFraming, blobFrames, blobMedia });
  // Next lee el nonce de la CSP de la *petición* para firmar sus scripts inline.
  requestHeaders.set('Content-Security-Policy', csp);

  const path = url.pathname;
  const passthrough = PASSTHROUGH.some((re) => re.test(path));

  if (!passthrough && kind === 'tenant' && (SSO_CALLBACK.test(path) || PLATFORM_LEGAL.test(path))) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });

  if (!passthrough) {
    const platformOnly = PLATFORM_ONLY.some((re) => re.test(path));
    // Worker público: la consola y el login de plataforma no existen (los sirve el portal admin).
    if (mode === 'public' && kind === 'platform' && platformOnly) return new Response(null, { status: 404, headers: { 'cache-control': 'no-store' } });
    // Portal admin: solo login y consola; la raíz lleva a la consola y todo lo demás al login.
    if (mode === 'admin' && !platformOnly) return NextResponse.redirect(new URL(path === '/' ? '/console' : '/login', url.origin));
  }

  if (!passthrough) {
    const access = request.cookies.get(COOKIE.access)?.value ?? null;
    const sessionKind = request.cookies.get(COOKIE.kind)?.value ?? null;
    // La raíz del tenant es la portada pública: no exige sesión (ni la raíz de plataforma, que es la landing).
    const isProtected = kind === 'tenant'
      ? PROTECTED_TENANT.some((re) => re.test(path))
      : PROTECTED_PLATFORM.some((re) => re.test(path));
    const requested = path + (url.search || '');
    const next = encodeURIComponent(requested);
    const toLogin = () => NextResponse.redirect(new URL(`/login?next=${next}`, url.origin));
    const toRefresh = () => NextResponse.redirect(new URL(`/bff/auth/refresh?next=${next}`, url.origin));
    const noAccess = !access || isExpired(access);
    // Protección blanda de la raíz del tenant: un alumno con sesión (av_kind=USER) y el access caducado se refresca para ver su panel;
    // quien no tiene sesión (o la cookie es de plataforma) ve la portada pública.
    if (kind === 'tenant' && path === '/' && sessionKind === 'USER' && noAccess) {
      // Un prefetch nunca rota el refresh token ni debe cachear la variante de visitante para quien tiene sesión.
      if (isPrefetch(request)) return new Response(null, { status: 401, headers: { 'cache-control': 'no-store' } });
      if (!hasRetryMark(requested)) return toRefresh();
      // Ya se intentó el refresh y no hay access válido: se limpian las cookies muertas (si no, cada visita repetiría el viaje) y se vuelve a la raíz limpia, ya como visitante.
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
  // La sala necesita cámara, micrófono y compartir pantalla del propio origen; en el resto de rutas siguen desactivados.
  // La página de pago lleva datos de facturación del pagador: ni el navegador ni un intermediario la guardan (spec §5).
  if (inPayment) response.headers.set('Cache-Control', 'no-store');
  response.headers.set('Permissions-Policy', inMeeting ? 'camera=(self), microphone=(self), display-capture=(self), geolocation=()' : 'camera=(), microphone=(), geolocation=()');
  return response;
}

/**
 * Constant: config
 *
 * Matcher de Next: el proxy corre en todo salvo `_next/static`, `_next/image`, `favicon.ico`, `robots.txt`, `sitemap.xml`, `brand/`,
 * `landing/` y `payments/`.
 */
export const config = {
  matcher: ['/((?!_next/static|_next/image|favicon.ico|robots.txt|sitemap.xml|brand/|landing/|payments/).*)'],
};
