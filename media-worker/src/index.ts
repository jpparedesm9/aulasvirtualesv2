import { handle } from './handler';
import { s3Bucket } from './s3-bucket';
import { parseStorageConfig } from './storage-config';
import type { CacheLike } from './types';

/** Secrets are not `vars`, so `wrangler types` does not emit them: they are declared here. */
declare global {
  interface Env { MEDIA_SIGNING_KEY?: string; STORAGE_S3?: string }
}

/**
 * Function: edgeCache
 *
 * Adapts `caches.default` to `CacheLike`. The Cache API only accepts `Request`/http(s) URLs, so cache
 * keys are URLs on our own origin (`/_c/…`, `/_m/…`).
 *
 * Parameters:
 *
 *    cache - The Workers Cache API instance.
 *
 * Returns:
 *
 *    The minimal cache interface used by the handler.
 */
export function edgeCache(cache: Cache): CacheLike {
  return {
    match: (url) => cache.match(new Request(url)),
    put: (url, response) => cache.put(new Request(url), response),
  };
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    // Deployed without a secret (or with an unusable STORAGE_S3): nothing to sign, verify or read, so answer 503 before any network call.
    // The backend keeps issuing presigned GETs until both secrets are loaded.
    const storage = parseStorageConfig(env.STORAGE_S3);
    if (!env.MEDIA_SIGNING_KEY || !storage) return new Response(null, { status: 503, headers: { 'cache-control': 'no-store' } });
    return handle(request, {
      signingKey: env.MEDIA_SIGNING_KEY,
      allowedOriginSuffix: env.ALLOWED_ORIGIN_SUFFIX,
      publicHost: env.PUBLIC_HOST ?? '',
      bucket: s3Bucket(storage),
      cache: edgeCache(caches.default),
      waitUntil: (p) => ctx.waitUntil(p),
      now: () => Math.floor(Date.now() / 1000),
    });
  },
} satisfies ExportedHandler<Env>;
