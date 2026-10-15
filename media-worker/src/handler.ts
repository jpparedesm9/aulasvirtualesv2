import { CHUNK_BYTES, chunkPlan, parseRange } from './range';
import { KEY_PATTERN, verify } from './token';
import type { HandlerEnv, ObjectMeta } from './types';

/** Los objetos son inmutables (PUT condicional en la subida): trozos y metadatos se cachean 30 días en el borde. */
const CACHED_HEADERS = { 'cache-control': 'public, max-age=2592000, immutable' };
const EXP_PATTERN = /^\d{1,12}$/;
const SIG_PATTERN = /^[0-9a-f]{64}$/;

/**
 * `GET|HEAD /v/{key}?exp=&sig=`: valida el token, sirve `Range` desde la caché por trozos y nunca cachea con el token.
 * Orden: método → ruta → forma → firma → metadatos → rango → cuerpo en streaming (un trozo por `pull`, sin lectura adelantada).
 */
export async function handle(request: Request, env: HandlerEnv): Promise<Response> {
  if (request.method !== 'GET' && request.method !== 'HEAD') return new Response(null, { status: 405, headers: { allow: 'GET, HEAD' } });
  const url = new URL(request.url);
  if (!url.pathname.startsWith('/v/')) return new Response(null, { status: 404 });
  const key = url.pathname.slice(3);
  const exp = url.searchParams.get('exp') ?? '';
  const sig = url.searchParams.get('sig') ?? '';
  if (!KEY_PATTERN.test(key) || !EXP_PATTERN.test(exp) || !SIG_PATTERN.test(sig)) return new Response(null, { status: 400 });
  if ((await verify(env.signingKey, key, Number(exp), sig, env.now())) !== 'ok') return new Response(null, { status: 403 });

  let meta: ObjectMeta | null;
  try {
    meta = await metadata(key, url.origin, env);
  } catch {
    return new Response(null, { status: 502, headers: { 'cache-control': 'no-store' } });
  }
  if (!meta) return new Response(null, { status: 404 });

  const headers = new Headers({
    'content-type': meta.contentType,
    'accept-ranges': 'bytes',
    etag: meta.etag,
    'content-disposition': 'inline',
    'cache-control': 'private, max-age=3600',
    'x-content-type-options': 'nosniff',
  });
  cors(request.headers.get('origin'), env.allowedOriginSuffix, headers);

  const range = parseRange(request.headers.get('range'), meta.size);
  if (range.kind === 'unsatisfiable') {
    headers.set('content-range', `bytes */${meta.size}`);
    return new Response(null, { status: 416, headers });
  }
  const [start, end, status] = range.kind === 'full' ? [0, meta.size - 1, 200] : [range.start, range.end, 206];
  headers.set('content-length', String(end - start + 1));
  if (status === 206) headers.set('content-range', `bytes ${start}-${end}/${meta.size}`);
  if (request.method === 'HEAD' || meta.size === 0) return new Response(null, { status, headers });
  return new Response(stream(key, url.origin, start, end, meta.size, env), { status, headers });
}

async function metadata(key: string, origin: string, env: HandlerEnv): Promise<ObjectMeta | null> {
  const cacheUrl = `${origin}/_m/${key}`;
  const hit = await env.cache.match(cacheUrl);
  if (hit) return (await hit.json()) as ObjectMeta;
  const meta = await env.bucket.head(key);
  if (meta) env.waitUntil(env.cache.put(cacheUrl, new Response(JSON.stringify(meta), { headers: { ...CACHED_HEADERS, 'content-type': 'application/json' } })));
  return meta;
}

/** Trozo `index` (de `CHUNK_BYTES`) desde la caché o, si no está, desde el bucket (y se guarda en segundo plano). */
async function chunk(key: string, origin: string, index: number, offset: number, length: number, env: HandlerEnv): Promise<ArrayBuffer | null> {
  const cacheUrl = `${origin}/_c/${key}/${index}`;
  const hit = await env.cache.match(cacheUrl);
  if (hit) return hit.arrayBuffer();
  const buf = await env.bucket.getRange(key, offset, length);
  if (buf) env.waitUntil(env.cache.put(cacheUrl, new Response(buf.slice(0), { headers: CACHED_HEADERS })));
  return buf;
}

/** `highWaterMark: 0`: solo se pide un trozo cuando el consumidor lo reclama; cancelar deja de leer el bucket. */
function stream(key: string, origin: string, start: number, end: number, size: number, env: HandlerEnv): ReadableStream<Uint8Array> {
  const plan = chunkPlan(start, end, size);
  let next = 0;
  return new ReadableStream<Uint8Array>({
    async pull(controller) {
      if (next >= plan.length) { controller.close(); return; }
      const c = plan[next++]!;
      try {
        const buf = await chunk(key, origin, c.index, c.offset, c.length, env);
        if (!buf) { controller.error(new Error('object missing')); return; }
        controller.enqueue(new Uint8Array(buf, c.sliceStart, c.sliceEnd - c.sliceStart));
      } catch (e) {
        controller.error(e);
      }
    },
    cancel() { next = plan.length; },
  }, { highWaterMark: 0 });
}

function cors(origin: string | null, suffix: string, headers: Headers): void {
  if (!origin || !suffix) return;
  let host: string;
  try {
    const u = new URL(origin);
    if (u.protocol !== 'https:') return;
    host = u.hostname;
  } catch { return; }
  if (!host.endsWith(suffix)) return;
  headers.set('access-control-allow-origin', origin);
  headers.set('vary', 'Origin');
}

export { CHUNK_BYTES };
