import { typeOf } from './mime';
import { cachePath, objectKey } from './paths';
import { ORIGIN, TOKEN_CHARS, check, parse, type Claims } from './token';
import type { HandlerEnv } from './types';

/** Los archivos de un paquete no cambian (un paquete nuevo es otro `packageId`): 30 días en el borde. */
const EDGE_CACHE_CONTROL = 'public, max-age=2592000, immutable';
const BROWSER_CACHE_CONTROL = 'private, max-age=3600';

const empty = (status: number, headers: Record<string, string> = {}) => new Response(null, { status, headers });

/**
 * - `GET|HEAD /p/<token>/<ruta>`: un archivo del paquete firmado (`t/<tenant>/scorm/<packageId>/<ruta>`).
 * - `GET|HEAD /player/<token>`: la contenedora (`generated/player.html`).
 *
 * Orden: secreto (503) → método (405) → ruta (404) → forma del token (400) → firma y caducidad (403) → ruta dentro del paquete (404).
 * Nunca pone cookies. `frame-ancestors` sale del origen firmado y se añade **después** de leer la caché, que no lo guarda.
 */
export async function handle(request: Request, env: HandlerEnv): Promise<Response> {
  // Una clave vacía o solo con espacios es «sin clave», como `isBlank()` en el backend.
  if (!env.signingKey?.trim()) return empty(503, { 'cache-control': 'no-store' });
  const url = new URL(request.url);
  const route = /^\/(p|player)\/([^/]*)(?:\/(.*))?$/s.exec(url.pathname);
  if (!route) return isGetOrHead(request) ? empty(404) : empty(405, { allow: 'GET, HEAD' });
  const [, kind, rawToken, rest] = route as unknown as [string, 'p' | 'player', string, string | undefined];
  if (!isGetOrHead(request)) return empty(405, { allow: 'GET, HEAD' });
  if (kind === 'player' && rest !== undefined) return empty(404);

  const claims = await authorize(rawToken, env);
  if (claims instanceof Response) return claims;
  return kind === 'player' ? player(request, claims, env) : file(request, url, claims, rest ?? '', env);
}

function isGetOrHead(request: Request): boolean {
  return request.method === 'GET' || request.method === 'HEAD';
}

async function authorize(rawToken: string, env: HandlerEnv): Promise<Claims | Response> {
  const parsed = TOKEN_CHARS.test(rawToken) ? parse(rawToken) : null;
  if (!parsed) return empty(400);
  if (!(await check(env.signingKey, parsed, env.now()))) return empty(403);
  // El origen va a una cabecera: solo la forma que firma el backend (AulaOrigin). Igual que la ruta de desarrollo.
  if (!ORIGIN.test(parsed.claims.origin)) return empty(400);
  return parsed.claims;
}

function securityHeaders(frameAncestors: string): Record<string, string> {
  return {
    'x-content-type-options': 'nosniff',
    'referrer-policy': 'no-referrer',
    'content-security-policy': `frame-ancestors ${frameAncestors}`,
  };
}

/** La contenedora; con `HEAD`, las mismas cabeceras sin cuerpo. */
function player(request: Request, claims: Claims, env: HandlerEnv): Response {
  return new Response(request.method === 'HEAD' ? null : env.playerHtml, {
    status: 200,
    headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', ...securityHeaders(claims.origin) },
  });
}

async function file(request: Request, url: URL, claims: Claims, path: string, env: HandlerEnv): Promise<Response> {
  const key = objectKey(claims, path);
  const cacheKey = cachePath(claims, path);
  if (!key || !cacheKey) return empty(404);
  const headers = new Headers({
    'content-type': typeOf(key),
    'cache-control': BROWSER_CACHE_CONTROL,
    'accept-ranges': 'bytes',
    ...securityHeaders(`'self' ${claims.origin}`),
  });
  try {
    const range = request.headers.get('range');
    if (range !== null && request.method === 'GET') {
      const partial = await ranged(key, range, headers, env);
      if (partial) return partial;
    }
    return await whole(request, url.origin + cacheKey, key, headers, env);
  } catch {
    return empty(502, { 'cache-control': 'no-store' });
  }
}

/** Con `Range` (★ decisión 14): un solo tramo leído del bucket, sin caché; `null` si el `Range` no se entiende (se sirve entero). */
async function ranged(key: string, header: string, headers: Headers, env: HandlerEnv): Promise<Response | null> {
  const head = await env.bucket.head(key);
  if (!head) return empty(404);
  const range = parseRange(header, head.size);
  if (range.kind === 'full') return null;
  if (range.kind === 'unsatisfiable') {
    headers.set('content-range', `bytes */${head.size}`);
    return new Response(null, { status: 416, headers });
  }
  const object = await env.bucket.get(key, { offset: range.start, length: range.end - range.start + 1 });
  if (!object) return empty(404);
  headers.set('content-range', `bytes ${range.start}-${range.end}/${object.size}`);
  headers.set('content-length', String(range.end - range.start + 1));
  headers.set('etag', object.etag);
  return new Response(object.body, { status: 206, headers });
}

/** Sin `Range`: desde la caché del borde o, si no está, del bucket, y se guarda en segundo plano (solo el 200 entero, sin cookies). */
async function whole(request: Request, cacheUrl: string, key: string, headers: Headers, env: HandlerEnv): Promise<Response> {
  const hit = await env.cache.match(cacheUrl);
  if (hit) {
    copy(hit.headers, headers, ['etag', 'content-length']);
    if (request.method === 'HEAD') {
      await hit.body?.cancel();
      return new Response(null, { status: 200, headers });
    }
    return new Response(hit.body, { status: 200, headers });
  }
  if (request.method === 'HEAD') {
    const head = await env.bucket.head(key);
    if (!head) return empty(404);
    headers.set('etag', head.etag);
    headers.set('content-length', String(head.size));
    return new Response(null, { status: 200, headers });
  }
  const object = await env.bucket.get(key);
  if (!object) return empty(404);
  headers.set('etag', object.etag);
  headers.set('content-length', String(object.size));
  const [forClient, forCache] = object.body.tee();
  // Lo guardado no lleva cabeceras por persona (frame-ancestors): se añaden al leer.
  const stored = new Headers({ 'content-type': headers.get('content-type')!, 'cache-control': EDGE_CACHE_CONTROL, etag: object.etag,
    'content-length': String(object.size) });
  // Una escritura de caché fallida solo cuesta la siguiente lectura del bucket.
  env.waitUntil(env.cache.put(cacheUrl, new Response(forCache, { status: 200, headers: stored })).catch(() => undefined));
  return new Response(forClient, { status: 200, headers });
}

function copy(from: Headers, to: Headers, names: string[]): void {
  for (const n of names) {
    const v = from.get(n);
    if (v !== null) to.set(n, v);
  }
}

type RangeResult = { kind: 'full' } | { kind: 'partial'; start: number; end: number } | { kind: 'unsatisfiable' };

/**
 * Un solo rango `bytes=a-b`, `bytes=a-` o `bytes=-n`, recortado al tamaño (RFC 9110 §14.1.2), como `media-worker`. Varios rangos o una
 * forma desconocida se ignoran (respuesta entera); un rango imposible es `unsatisfiable` (416).
 */
export function parseRange(header: string, size: number): RangeResult {
  const m = /^bytes=(\d*)-(\d*)$/.exec(header.trim());
  if (!m) return { kind: 'full' };
  const [, first, last] = m as unknown as [string, string, string];
  if (first === '' && last === '') return { kind: 'full' };
  if (size <= 0) return { kind: 'unsatisfiable' };
  if (first === '') {
    const suffix = Number(last);
    if (suffix === 0) return { kind: 'unsatisfiable' };
    return { kind: 'partial', start: Math.max(0, size - suffix), end: size - 1 };
  }
  const start = Number(first);
  if (start >= size) return { kind: 'unsatisfiable' };
  const end = last === '' ? size - 1 : Math.min(Number(last), size - 1);
  if (end < start) return { kind: 'unsatisfiable' };
  return { kind: 'partial', start, end };
}
