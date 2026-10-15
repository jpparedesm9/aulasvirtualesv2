import { handle } from './handler';
import type { BucketLike, CacheLike } from './types';

/** El secreto no aparece en `wrangler types` (no es una `var`): se declara aquí. */
declare global {
  interface Env { MEDIA_SIGNING_KEY?: string }
}

/** Binding R2 → interfaz mínima del manejador: `head` da tamaño, ETag y tipo guardado; `getRange` lee solo el tramo pedido. */
export function r2Bucket(bucket: R2Bucket): BucketLike {
  return {
    async head(key) {
      const o = await bucket.head(key);
      return o ? { size: o.size, etag: o.httpEtag, contentType: o.httpMetadata?.contentType ?? 'application/octet-stream' } : null;
    },
    async getRange(key, offset, length) {
      const o = await bucket.get(key, { range: { offset, length } });
      return o ? o.arrayBuffer() : null;
    },
  };
}

/** `caches.default` solo acepta `Request`/URL http(s): las claves de caché son URL del propio origen (`/_c/…`, `/_m/…`). */
export function edgeCache(cache: Cache): CacheLike {
  return {
    match: (url) => cache.match(new Request(url)),
    put: (url, response) => cache.put(new Request(url), response),
  };
}

export default {
  async fetch(request: Request, env: Env, ctx: ExecutionContext): Promise<Response> {
    // Desplegado sin el secreto: nada que firmar ni verificar; el backend sigue emitiendo GET prefirmados hasta que se cargue.
    if (!env.MEDIA_SIGNING_KEY) return new Response(null, { status: 503, headers: { 'cache-control': 'no-store' } });
    return handle(request, {
      signingKey: env.MEDIA_SIGNING_KEY,
      allowedOriginSuffix: env.ALLOWED_ORIGIN_SUFFIX,
      bucket: r2Bucket(env.BUCKET),
      cache: edgeCache(caches.default),
      waitUntil: (p) => ctx.waitUntil(p),
      now: () => Math.floor(Date.now() / 1000),
    });
  },
} satisfies ExportedHandler<Env>;
