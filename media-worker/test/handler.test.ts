import { describe, expect, it } from 'vitest';
import { handle } from '../src/handler';
import { CHUNK_BYTES as C } from '../src/range';
import { EXP, KEY, ORIGIN, body, env, pattern, url } from './fakes';

const get = (u: string, headers: Record<string, string> = {}, method = 'GET') => new Request(u, { method, headers });

describe('handle — validación', () => {
  it('405 en POST, 404 fuera de /v/, 400 con clave, exp o sig mal formados', async () => {
    const e = env();
    expect((await handle(get(await url(), {}, 'POST'), e)).status).toBe(405);
    expect((await handle(get(`${ORIGIN}/otra`), e)).status).toBe(404);
    expect((await handle(get(await url(KEY.replace('/prv/', '/pub/'))), e)).status).toBe(400);
    expect((await handle(get(`${ORIGIN}/v/${KEY}?exp=abc&sig=${'a'.repeat(64)}`), e)).status).toBe(400);
    expect((await handle(get(await url(KEY, EXP, 'abcdef0123')), e)).status).toBe(400);
    expect(e.bucket.heads).toBe(0);
  });

  it('403 sin cuerpo con firma caducada o alterada', async () => {
    const e = env({ now: () => EXP });
    const expired = await handle(get(await url()), e);
    expect(expired.status).toBe(403);
    expect(await expired.text()).toBe('');
    const fresh = env();
    const altered = (await url()).replace(/sig=1a/, 'sig=e5');   // hex válido pero distinto: pasa la forma, falla la firma
    expect((await handle(get(altered), fresh)).status).toBe(403);
    expect(e.bucket.heads + fresh.bucket.heads).toBe(0);
  });

  it('404 si el objeto no existe en el bucket', async () => {
    expect((await handle(get(await url()), env())).status).toBe(404);
  });
});

describe('handle — cuerpo', () => {
  async function withObject(n: number) {
    const e = env();
    e.bucket.put(KEY, pattern(n));
    return e;
  }

  it('200 completo con las cabeceras del cliente', async () => {
    const e = await withObject(100);
    const r = await handle(get(await url()), e);
    expect(r.status).toBe(200);
    expect(r.headers.get('content-length')).toBe('100');
    expect(r.headers.get('accept-ranges')).toBe('bytes');
    expect(r.headers.get('content-type')).toBe('video/mp4');
    expect(r.headers.get('etag')).toBe('"etag-1"');
    expect(r.headers.get('content-disposition')).toBe('inline');
    expect(r.headers.get('cache-control')).toBe('private, max-age=3600');
    expect(r.headers.get('x-content-type-options')).toBe('nosniff');
    expect(r.headers.get('access-control-allow-origin')).toBeNull();
    expect(await body(r)).toEqual(pattern(100));
  });

  it('206 con bytes=a-b, bytes=a- y bytes=-n y Content-Range correcto', async () => {
    const e = await withObject(100);
    const all = pattern(100);
    const cases: Array<[string, number, number]> = [['bytes=10-19', 10, 19], ['bytes=90-', 90, 99], ['bytes=-5', 95, 99]];
    for (const [range, start, end] of cases) {
      const r = await handle(get(await url(), { range }), e);
      expect(r.status, range).toBe(206);
      expect(r.headers.get('content-range'), range).toBe(`bytes ${start}-${end}/100`);
      expect(r.headers.get('content-length'), range).toBe(String(end - start + 1));
      expect(await body(r), range).toEqual(all.slice(start, end + 1));
    }
  });

  it('206 recortado cuando el final supera el tamaño; 416 con Content-Range bytes */size cuando no es satisfacible', async () => {
    const e = await withObject(10);
    const clipped = await handle(get(await url(), { range: 'bytes=0-999999999' }), e);
    expect(clipped.status).toBe(206);
    expect(clipped.headers.get('content-range')).toBe('bytes 0-9/10');
    const bad = await handle(get(await url(), { range: 'bytes=10-' }), e);
    expect(bad.status).toBe(416);
    expect(bad.headers.get('content-range')).toBe('bytes */10');
  });

  it('un rango que cruza trozos devuelve los bytes correctos', async () => {
    const n = 2 * C + 100;
    const e = await withObject(n);
    const r = await handle(get(await url(), { range: `bytes=${C - 1}-${2 * C + 5}` }), e);
    expect(r.status).toBe(206);
    expect(Buffer.from(await body(r)).equals(Buffer.from(pattern(n).slice(C - 1, 2 * C + 6)))).toBe(true);   // toEqual sobre 16 MiB tarda un minuto
    expect(e.bucket.reads.map((x) => x.offset)).toEqual([0, C, 2 * C]);
  });

  it('HEAD devuelve cabeceras y cuerpo vacío sin leer trozos', async () => {
    const e = await withObject(100);
    const r = await handle(get(await url(), {}, 'HEAD'), e);
    expect(r.status).toBe(200);
    expect(r.headers.get('content-length')).toBe('100');
    expect(await r.text()).toBe('');
    expect(e.bucket.reads).toHaveLength(0);
    expect(e.bucket.heads).toBe(1);
  });
});

describe('handle — caché', () => {
  it('el segundo acceso al mismo rango no toca el bucket y los metadatos se cachean', async () => {
    const e = env();
    e.bucket.put(KEY, pattern(100));
    const first = await handle(get(await url(), { range: 'bytes=0-9' }), e);
    await body(first);
    await Promise.all(e.pending);
    const reads = e.bucket.reads.length;
    const heads = e.bucket.heads;
    const second = await handle(get(await url(), { range: 'bytes=5-9' }), e);
    expect(await body(second)).toEqual(pattern(100).slice(5, 10));
    expect(e.bucket.reads.length).toBe(reads);
    expect(e.bucket.heads).toBe(heads);
    expect(e.cache.keys()).toEqual(expect.arrayContaining([`${ORIGIN}/_c/${KEY}/0`, `${ORIGIN}/_m/${KEY}`]));
    for (const k of e.cache.keys()) expect(e.cache.entries.get(k)!.headers['cache-control']).toBe('public, max-age=2592000, immutable');
  });

  it('la clave de caché no incluye el token', async () => {
    const e = env();
    e.bucket.put(KEY, pattern(100));
    await body(await handle(get(await url(KEY, EXP)), e));
    await Promise.all(e.pending);
    const keys = e.cache.keys();
    await body(await handle(get(await url(KEY, EXP + 500)), e));
    await Promise.all(e.pending);
    expect(e.cache.keys()).toEqual(keys);
    expect(e.bucket.reads).toHaveLength(1);
  });

  it('cancelar el consumidor tras el primer trozo no lee los demás', async () => {
    const e = env();
    e.bucket.put(KEY, pattern(3 * C));
    const r = await handle(get(await url(), { range: 'bytes=0-' }), e);
    const reader = r.body!.getReader();
    const { value } = await reader.read();
    expect(value!.byteLength).toBe(C);
    await reader.cancel();
    expect(e.bucket.reads).toHaveLength(1);
  });

  it('un 5xx del bucket responde 502 con no-store y no cachea', async () => {
    const e = env();
    e.bucket.failing = true;
    const r = await handle(get(await url()), e);
    expect(r.status).toBe(502);
    expect(r.headers.get('cache-control')).toBe('no-store');
    await Promise.all(e.pending);
    expect(e.cache.keys()).toHaveLength(0);
  });
});

describe('handle — CORS', () => {
  it('refleja el Origin permitido con Vary y omite los demás', async () => {
    const e = env();
    e.bucket.put(KEY, pattern(10));
    const ok = await handle(get(await url(), { origin: 'https://demo.aulasvirtuales.cloud' }), e);
    expect(ok.headers.get('access-control-allow-origin')).toBe('https://demo.aulasvirtuales.cloud');
    expect(ok.headers.get('vary')).toBe('Origin');
    const no = await handle(get(await url(), { origin: 'https://evil.example' }), e);
    expect(no.headers.get('access-control-allow-origin')).toBeNull();
    expect(no.headers.get('vary')).toBeNull();
  });
});
