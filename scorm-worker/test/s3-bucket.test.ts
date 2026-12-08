import { describe, expect, it } from 'vitest';
import { s3Bucket } from '../src/s3-bucket';

const OK = { endpoint: 'https://s3.bhs.io.cloud.ovh.net', region: 'bhs', bucket: 'aulas', accessKeyId: 'AK', secretAccessKey: 'SK-very-secret', pathStyle: true };

interface Call { method: string; url: string; headers: Headers }

/** Fake fetch: records every request and answers with the programmed response. */
function fakeFetch(response: Response) {
  const calls: Call[] = [];
  const fetch = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const request = input instanceof Request ? input : new Request(input, init);
    calls.push({ method: request.method, url: request.url, headers: request.headers });
    return response.clone();
  }) as typeof globalThis.fetch;
  return { fetch, calls };
}

const bytes = (n: number, start = 0) => Uint8Array.from({ length: n }, (_, i) => start + i);

describe('s3Bucket.get', () => {
  it('get sin rango: 200 → cuerpo en streaming, size de content-length y ETag', async () => {
    const f = fakeFetch(new Response(bytes(10), { status: 200, headers: { 'content-length': '10', etag: '"e1"' } }));
    const got = await s3Bucket(OK, f.fetch).get('t/a');
    expect(got).toMatchObject({ size: 10, etag: '"e1"' });
    expect(got!.body).toBeInstanceOf(ReadableStream);
    expect(new Uint8Array(await new Response(got!.body).arrayBuffer())).toEqual(bytes(10));
    expect(f.calls[0]).toMatchObject({ method: 'GET', url: 'https://s3.bhs.io.cloud.ovh.net/aulas/t/a' });
    expect(f.calls[0].headers.get('range')).toBeNull();
    expect(f.calls[0].headers.get('authorization')).toMatch(/^AWS4-HMAC-SHA256 Credential=AK\/\d{8}\/bhs\/s3\/aws4_request/);
  });
  it('get con rango {offset:4,length:6}: envía Range: bytes=4-9; con 206 y Content-Range "bytes 4-9/100" → size 100', async () => {
    const f = fakeFetch(new Response(bytes(6, 4), { status: 206, headers: { 'content-range': 'bytes 4-9/100', 'content-length': '6', etag: '"e2"' } }));
    const got = await s3Bucket(OK, f.fetch).get('k', { offset: 4, length: 6 });
    expect(f.calls[0].headers.get('range')).toBe('bytes=4-9');
    expect(got).toMatchObject({ size: 100, etag: '"e2"' });
    expect(new Uint8Array(await new Response(got!.body).arrayBuffer())).toEqual(bytes(6, 4));
  });
  it('get con rango: un 200 (Range ignorado) lanza', async () => {
    const f = fakeFetch(new Response(bytes(20), { status: 200, headers: { 'content-length': '20' } }));
    await expect(s3Bucket(OK, f.fetch).get('k', { offset: 4, length: 6 })).rejects.toThrow(/get.*200/);
  });
  it('get con rango: un 206 sin Content-Range numérico lanza (no informa tamaño 0)', async () => {
    for (const headers of [{} as Record<string, string>, { 'content-range': 'bytes 4-9/*' }]) {
      const f = fakeFetch(new Response(bytes(6), { status: 206, headers }));
      await expect(s3Bucket(OK, f.fetch).get('k', { offset: 4, length: 6 })).rejects.toThrow(/get/);
    }
  });
  it('get sin rango: un 200 sin Content-Length numérico lanza', async () => {
    const f = fakeFetch(new Response(bytes(3), { status: 200, headers: { 'transfer-encoding': 'chunked' } }));
    // Response may synthesize no content-length for a stream; strip to model the S3 answer.
    const stripped = (async (...args: Parameters<typeof fetch>) => {
      const r = await f.fetch(...args);
      const h = new Headers(r.headers);
      h.delete('content-length');
      return new Response(r.body, { status: r.status, headers: h });
    }) as typeof fetch;
    await expect(s3Bucket(OK, stripped).get('k')).rejects.toThrow(/get/);
  });
  it('claves con espacios, +, paréntesis y Unicode se codifican por segmento', async () => {
    const f = fakeFetch(new Response('x', { status: 200, headers: { 'content-length': '1', etag: '"e"' } }));
    await s3Bucket(OK, f.fetch).get('t/x/scorm/p/Módulo 1/intro (v2)+a.html');
    expect(f.calls[0].url).toBe('https://s3.bhs.io.cloud.ovh.net/aulas/t/x/scorm/p/M%C3%B3dulo%201/intro%20%28v2%29%2Ba.html');
  });
});

describe('s3Bucket.head', () => {
  it('head: 200 → size y ETag; pide HEAD firmado', async () => {
    const f = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': '10', etag: '"e1"' } }));
    expect(await s3Bucket(OK, f.fetch).head('t/a')).toEqual({ size: 10, etag: '"e1"' });
    expect(f.calls[0]).toMatchObject({ method: 'HEAD', url: 'https://s3.bhs.io.cloud.ovh.net/aulas/t/a' });
    expect(f.calls[0].headers.get('authorization')).toMatch(/^AWS4-HMAC-SHA256 Credential=AK\//);
  });
  it('head: sin Content-Length numérico lanza', async () => {
    const bare = (async () => new Response(null, { status: 200, headers: { etag: '"e"' } })) as unknown as typeof fetch;
    await expect(s3Bucket(OK, bare).head('k')).rejects.toThrow(/head/);
  });
});

describe('s3Bucket — 404, errores y secretos', () => {
  it('get y head: 404 → null', async () => {
    const bucket = s3Bucket(OK, fakeFetch(new Response('<Error/>', { status: 404 })).fetch);
    expect(await bucket.get('k')).toBeNull();
    expect(await bucket.get('k', { offset: 0, length: 4 })).toBeNull();
    expect(await bucket.head('k')).toBeNull();
  });
  it.each([403, 500, 503])('head y get lanzan con %i (no es «no existe»)', async (status) => {
    const bucket = s3Bucket(OK, fakeFetch(new Response('<Error/>', { status })).fetch);
    await expect(bucket.head('k')).rejects.toThrow(new RegExp(`head.*${status}`));
    await expect(bucket.get('k')).rejects.toThrow(new RegExp(`get.*${status}`));
    await expect(bucket.get('k', { offset: 0, length: 4 })).rejects.toThrow(new RegExp(`get.*${status}`));
  });
  it('la Authorization nunca contiene la clave secreta y la URL no lleva firma', async () => {
    const f = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': '1', etag: '"e"' } }));
    await s3Bucket(OK, f.fetch).head('k');
    expect(f.calls[0].headers.get('authorization')).not.toContain(OK.secretAccessKey);
    expect(f.calls[0].url).not.toContain(OK.secretAccessKey);
    expect(f.calls[0].url).not.toContain('X-Amz-Signature');
  });
  it('los mensajes de error no contienen credenciales', async () => {
    const bucket = s3Bucket(OK, fakeFetch(new Response('<Error/>', { status: 403 })).fetch);
    const error = await bucket.head('k').catch((e: Error) => e);
    expect((error as Error).message).not.toMatch(/AK|very-secret/);
  });
});
