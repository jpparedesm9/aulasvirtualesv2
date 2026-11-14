import playerHtml from '../generated/player.html';
import { handle } from './handler';
import type { BucketLike, CacheLike } from './types';

/** El secreto no aparece en `wrangler types` (no es una `var`): se declara aquí. */
declare global {
  interface Env { SCORM_SIGNING_KEY?: string }
}

/** Binding R2 → interfaz mínima del manejador. */
export function r2Bucket(bucket: R2Bucket): BucketLike {
  return {
    async head(key) {
      const o = await bucket.head(key);
      return o ? { size: o.size, etag: o.httpEtag } : null;
    },
    async get(key, range) {
      const o = await bucket.get(key, range ? { range } : undefined);
      return o ? { size: o.size, etag: o.httpEtag, body: o.body } : null;
    },
  };
}

/** `caches.default` solo acepta `Request`/URL http(s): las claves son URL del propio origen (`/_s/…`). */
export function edgeCache(cache: Cache): CacheLike {
  return {
    match: (url) => cache.match(new Request(url)),
    put: (url, response) => cache.put(new Request(url), response),
  };
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    return handle(request, {
      // Sin el secreto (o en blanco) el manejador responde 503: nada que verificar.
      signingKey: env.SCORM_SIGNING_KEY ?? '',
      bucket: r2Bucket(env.BUCKET),
      cache: edgeCache(caches.default),
      playerHtml,
      waitUntil: (p) => ctx.waitUntil(p),
      now: () => Math.floor(Date.now() / 1000),
    });
  },
} satisfies ExportedHandler<Env>;
