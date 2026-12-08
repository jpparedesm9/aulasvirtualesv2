import { typeOf } from './mime';
import { cachePath, objectKey } from './paths';
import { ORIGIN, TOKEN_CHARS, check, parse, type Claims } from './token';
import type { HandlerEnv } from './types';

/**
 * Constant: EDGE_CACHE_CONTROL
 *
 * Cache policy stored with the edge copy. The files of a package never change (a new package is a new `packageId`), so they are
 * kept for 30 days.
 */
const EDGE_CACHE_CONTROL = 'public, max-age=2592000, immutable';
const BROWSER_CACHE_CONTROL = 'private, max-age=3600';

const empty = (status: number, headers: Record<string, string> = {}) => new Response(null, { status, headers });

/**
 * Function: handle
 *
 * Serves the SCORM content Worker routes:
 *
 * - `GET|HEAD /p/<token>/<path>`: a file of the signed package (`t/<tenant>/scorm/<packageId>/<path>`), read from the bucket through
 *   the S3 API.
 * - `GET|HEAD /player/<token>`: the player page (`generated/player.html`).
 *
 * Checks run in this order: secret (503), method (405), route (404), token shape (400), signature and expiry (403), path inside the
 * package (404). Never sets cookies. `frame-ancestors` comes from the signed origin and is added *after* reading the cache, which
 * does not store it.
 *
 * Parameters:
 *
 *    request - Incoming request.
 *    env     - Bucket, cache and signing secret the handler runs against.
 *
 * Returns:
 *
 *    The response to send; bucket failures are answered as 502, never thrown.
 */
export async function handle(request: Request, env: HandlerEnv): Promise<Response> {
  // A blank or whitespace-only key means "no key", like `isBlank()` in the backend.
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
  // The origin goes into a header: only the shape the backend signs (AulaOrigin) is accepted, as on the development route.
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

/** The player page; for `HEAD`, the same headers without a body. */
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

/** With `Range`: a single span read from the bucket (via the S3 API) without caching; `null` when the `Range` is not understood (the whole object is served). */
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

/** Without `Range`: from the edge cache or, on a miss, from the bucket, storing it in the background (only the whole 200, no cookies). */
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
  // What is stored carries no per-person headers (frame-ancestors): they are added when reading.
  const stored = new Headers({ 'content-type': headers.get('content-type')!, 'cache-control': EDGE_CACHE_CONTROL, etag: object.etag,
    'content-length': String(object.size) });
  // A failed cache write only costs the next bucket read.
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
 * Function: parseRange
 *
 * Parses a single `bytes=a-b`, `bytes=a-` or `bytes=-n` range, clamped to the size (RFC 9110 section 14.1.2), as `media-worker` does.
 * Several ranges or an unknown form are ignored (whole response); an impossible range is `unsatisfiable` (416).
 *
 * Parameters:
 *
 *    header - Value of the `Range` request header.
 *    size   - Total size of the object in bytes.
 *
 * Returns:
 *
 *    `full`, a `partial` span with inclusive `start` and `end`, or `unsatisfiable`.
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
