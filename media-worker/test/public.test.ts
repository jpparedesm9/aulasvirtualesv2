import { describe, expect, it } from 'vitest';
import { handle } from '../src/handler';
import { s3Bucket } from '../src/s3-bucket';
import { KEY, ORIGIN, body, env, pattern, sameBytes, url } from './fakes';

const PUB = 't/00000000-0000-0000-0000-000000000001/pub/2026/00000000-0000-0000-0000-000000000002';
const PH = 'https://s3.aulasvirtuales.cloud';
const get = (u: string, method = 'GET') => new Request(u, { method });

describe('handlePublic', () => {
  it('sirve un objeto público sin token, con sus cabeceras', async () => {
    const e = env(); e.bucket.put(PUB, pattern(100), 'image/png');
    const r = await handle(get(`${PH}/${PUB}`), e);
    expect(r.status).toBe(200);
    expect(r.headers.get('content-type')).toBe('image/png');
    expect(r.headers.get('cache-control')).toBe('public, max-age=3600');
    expect(r.headers.get('x-content-type-options')).toBe('nosniff');
    expect(r.headers.get('access-control-allow-origin')).toBe('*');
    expect(r.headers.get('content-security-policy')).toBe("default-src 'none'; sandbox");
    expect(sameBytes(await body(r), pattern(100))).toBe(true);
  });

  it('la segunda petición sale de la caché (/_p/) sin leer el bucket', async () => {
    const e = env(); e.bucket.put(PUB, pattern(100), 'image/png');
    await handle(get(`${PH}/${PUB}`), e);
    await Promise.all(e.pending);
    expect(e.cache.keys()).toEqual([`${PH}/_p/${PUB}`]);
    const heads = e.bucket.heads; const reads = e.bucket.reads.length;
    const r = await handle(get(`${PH}/${PUB}`), e);
    expect(r.status).toBe(200);
    expect(r.headers.get('content-type')).toBe('image/png');
    expect(r.headers.get('cache-control')).toBe('public, max-age=3600');
    expect(sameBytes(await body(r), pattern(100))).toBe(true);
    expect(e.bucket.heads).toBe(heads);
    expect(e.bucket.reads.length).toBe(reads);
  });

  it('HEAD devuelve cabeceras y content-length sin cuerpo', async () => {
    const e = env(); e.bucket.put(PUB, pattern(100), 'image/png');
    const r = await handle(get(`${PH}/${PUB}`, 'HEAD'), e);
    expect(r.status).toBe(200);
    expect(r.headers.get('content-length')).toBe('100');
    expect(r.headers.get('content-type')).toBe('image/png');
    expect((await body(r)).byteLength).toBe(0);
  });

  it('un objeto vacío se sirve con 200 y sin pedir el rango', async () => {
    const e = env(); e.bucket.put(PUB, new Uint8Array(0), 'image/png');
    const r = await handle(get(`${PH}/${PUB}`), e);
    expect(r.status).toBe(200);
    expect((await body(r)).byteLength).toBe(0);
    expect(e.bucket.reads.length).toBe(0);
  });

  it.each([
    `/${KEY}`,
    `/t/00000000-0000-0000-0000-000000000001/scorm/x/index.html`,
    `/${PUB}/../../prv/2026/x`, `/${PUB.replace('/pub/', '/pub/../prv/')}`,
    `/${PUB.replace('pub', '%70ub')}`, `/${PUB}%2e%2e`, `//${PUB}`, `/${PUB.toUpperCase()}`, `/${PUB}/`, '/', '/v/' + PUB,
  ])('404 sin tocar el bucket: %s', async (path) => {
    const e = env();
    expect((await handle(get(PH + path), e)).status).toBe(404);
    expect(e.bucket.heads + e.bucket.reads.length).toBe(0);
  });

  it('405 con POST', async () => {
    const e = env(); e.bucket.put(PUB, pattern(10));
    const r = await handle(get(`${PH}/${PUB}`, 'POST'), e);
    expect(r.status).toBe(405);
    expect(e.bucket.heads).toBe(0);
  });

  it('404 si el objeto no existe', async () => {
    expect((await handle(get(`${PH}/${PUB}`), env())).status).toBe(404);
  });

  it('404 si pesa más de 32 MiB', async () => {
    const e = env();
    e.bucket.head = async () => ({ size: 32 * 1024 * 1024 + 1, etag: '"x"', contentType: 'image/png' });
    expect((await handle(get(`${PH}/${PUB}`), e)).status).toBe(404);
    expect(e.bucket.reads.length).toBe(0);
  });

  it('502 no-store si el bucket falla', async () => {
    const e = env(); e.bucket.put(PUB, pattern(10)); e.bucket.failing = true;
    const r = await handle(get(`${PH}/${PUB}`), e);
    expect(r.status).toBe(502);
    expect(r.headers.get('cache-control')).toBe('no-store');
    await Promise.all(e.pending);
    expect(e.cache.keys()).toEqual([]);
  });

  it('502 no-store y nada en caché si el S3 responde al HEAD sin content-length', async () => {
    const noLength = (async () => new Response(null, { status: 200, headers: { etag: '"e"', 'content-type': 'image/png' } })) as unknown as typeof fetch;
    const store = s3Bucket({ endpoint: 'https://store.storage.invalid', region: 'us-east-1', bucket: 'b', accessKeyId: 'AK', secretAccessKey: 'SK', pathStyle: true }, noLength);
    const e = env({ bucket: store });
    const r = await handle(get(`${PH}/${PUB}`), e);
    expect(r.status).toBe(502);
    expect(r.headers.get('cache-control')).toBe('no-store');
    await Promise.all(e.pending);
    expect(e.cache.keys()).toEqual([]);
  });

  it('el host público no acepta /v/<clave> con token, y el host de media no sirve claves públicas sin token', async () => {
    const e = env(); e.bucket.put(PUB, pattern(10)); e.bucket.put(KEY, pattern(10));
    expect((await handle(get(`${PH}/v/${KEY}?exp=1&sig=${'a'.repeat(64)}`), e)).status).toBe(404);
    expect((await handle(get(await url(KEY).then((u) => u.replace(ORIGIN, PH))), e)).status).toBe(404);
    expect((await handle(get(`${ORIGIN}/${PUB}`), e)).status).toBe(404);
    expect((await handle(get(`${ORIGIN}/v/${PUB}`), e)).status).toBe(400);
    expect(e.bucket.heads + e.bucket.reads.length).toBe(0);
  });

  it('sin PUBLIC_HOST configurado no hay host público', async () => {
    const e = env({ publicHost: '' }); e.bucket.put(PUB, pattern(10));
    expect((await handle(get(`${PH}/${PUB}`), e)).status).toBe(404);
  });
});
