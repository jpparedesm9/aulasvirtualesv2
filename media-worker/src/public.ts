/**
 * File: public.ts
 *
 * Serves public assets (logos, avatars) on the storage public host, with no token. Only keys of the
 * form `t/<uuid>/pub/<year>/<uuid>` are ever served; everything else is a 404 before any bucket read.
 */
import type { HandlerEnv } from './types';

/** Only these keys are public: tenant, `pub` area, year, object id. Matched against the raw (undecoded) path. */
export const PUBLIC_KEY_PATTERN = /^t\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\/pub\/\d{4}\/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** Largest public object served; bigger ones are treated as missing. */
export const PUBLIC_MAX_BYTES = 32 * 1024 * 1024;

const BROWSER_CACHE = 'public, max-age=3600';
const EDGE_CACHE = 'public, max-age=86400';

/**
 * Function: handlePublic
 *
 * Handles `GET|HEAD /{key}` on the public host. The key is the pathname exactly as received (no decoding)
 * and is validated against `PUBLIC_KEY_PATTERN` before the cache or the bucket are touched. The whole
 * object (at most `PUBLIC_MAX_BYTES`) is read and cached at the edge under `${origin}/_p/${key}`; the
 * cache entry carries no per-request headers.
 *
 * Parameters:
 *
 *    request - The incoming request.
 *    env - Handler dependencies (bucket, cache, waitUntil).
 *
 * Returns:
 *
 *    The asset response, 404 for a rejected path, a missing or oversized object, 405 for other methods, or 502 no-store when the bucket fails.
 */
export async function handlePublic(request: Request, env: HandlerEnv): Promise<Response> {
  if (request.method !== 'GET' && request.method !== 'HEAD') return new Response(null, { status: 405, headers: { allow: 'GET, HEAD' } });
  const url = new URL(request.url);
  const key = url.pathname.slice(1);
  if (!PUBLIC_KEY_PATTERN.test(key)) return new Response(null, { status: 404 });
  const head = request.method === 'HEAD';

  const cacheUrl = `${url.origin}/_p/${key}`;
  const hit = await env.cache.match(cacheUrl);
  if (hit) {
    const bytes = await hit.arrayBuffer();
    return respond(hit.headers.get('content-type') ?? 'application/octet-stream', bytes.byteLength, head ? null : bytes);
  }

  try {
    const meta = await env.bucket.head(key);
    if (!meta || meta.size > PUBLIC_MAX_BYTES) return new Response(null, { status: 404 });
    if (head) return respond(meta.contentType, meta.size, null);
    // A zero-length range cannot be expressed, so an empty object is served without reading it.
    const bytes = meta.size === 0 ? new ArrayBuffer(0) : await env.bucket.getRange(key, 0, meta.size);
    if (!bytes) return new Response(null, { status: 404 });
    env.waitUntil(env.cache.put(cacheUrl, new Response(bytes.slice(0), { headers: { 'content-type': meta.contentType, 'cache-control': EDGE_CACHE } })));
    return respond(meta.contentType, bytes.byteLength, bytes);
  } catch {
    return new Response(null, { status: 502, headers: { 'cache-control': 'no-store' } });
  }
}

function respond(contentType: string, size: number, bytes: ArrayBuffer | null): Response {
  return new Response(bytes, {
    status: 200,
    headers: {
      'content-type': contentType,
      'content-length': String(size),
      'cache-control': BROWSER_CACHE,
      'x-content-type-options': 'nosniff',
      'access-control-allow-origin': '*',
      'content-security-policy': "default-src 'none'; sandbox",
    },
  });
}
