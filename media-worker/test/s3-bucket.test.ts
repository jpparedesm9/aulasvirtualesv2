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

describe('s3Bucket.head', () => {
  it('head: 200 → tamaño, ETag y tipo; pide HEAD a la URL del objeto, firmado', async () => {
    const f = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': '10', etag: '"e1"', 'content-type': 'video/mp4' } }));
    expect(await s3Bucket(OK, f.fetch).head('t/a')).toEqual({ size: 10, etag: '"e1"', contentType: 'video/mp4' });
    expect(f.calls[0]).toMatchObject({ method: 'HEAD', url: 'https://s3.bhs.io.cloud.ovh.net/aulas/t/a' });
    expect(f.calls[0].headers.get('authorization')).toMatch(/^AWS4-HMAC-SHA256 Credential=AK\/\d{8}\/bhs\/s3\/aws4_request/);
  });
  it('head: sin content-type usa application/octet-stream; 404 → null', async () => {
    const noType = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': '3', etag: '"e2"' } }));
    // A bodiless Response may still get a default content-type from the runtime; strip it to model the S3 answer.
    const stripped = (async (...args: Parameters<typeof fetch>) => {
      const r = await noType.fetch(...args);
      const h = new Headers(r.headers);
      h.delete('content-type');
      return new Response(null, { status: r.status, headers: h });
    }) as typeof fetch;
    expect(await s3Bucket(OK, stripped).head('k')).toEqual({ size: 3, etag: '"e2"', contentType: 'application/octet-stream' });
    expect(await s3Bucket(OK, fakeFetch(new Response(null, { status: 404 })).fetch).head('k')).toBeNull();
  });
  it('head: un 200 sin content-length numérico lanza (nunca tamaño 0)', async () => {
    // A bodiless Response gets no content-length from the runtime: this models a store that omits the header.
    const missing = fakeFetch(new Response(null, { status: 200, headers: { etag: '"e3"' } }));
    await expect(s3Bucket(OK, missing.fetch).head('k')).rejects.toThrow(/head failed: HTTP 200 without a numeric content-length/);
    const garbled = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': 'abc', etag: '"e4"' } }));
    await expect(s3Bucket(OK, garbled.fetch).head('k')).rejects.toThrow(/content-length/);
  });
});

describe('s3Bucket.getRange', () => {
  it('getRange: envía Range: bytes=8-15 y devuelve los 8 bytes de un 206', async () => {
    const f = fakeFetch(new Response(bytes(8, 8), { status: 206, headers: { 'content-range': 'bytes 8-15/20' } }));
    const got = await s3Bucket(OK, f.fetch).getRange('k', 8, 8);
    expect(new Uint8Array(got!)).toEqual(bytes(8, 8));
    expect(f.calls[0].method).toBe('GET');
    expect(f.calls[0].headers.get('range')).toBe('bytes=8-15');
  });
  it('getRange: 404 → null', async () => {
    expect(await s3Bucket(OK, fakeFetch(new Response('<Error/>', { status: 404 })).fetch).getRange('k', 0, 4)).toBeNull();
  });
  it('getRange: un 200 (Range ignorado) lanza', async () => {
    const f = fakeFetch(new Response(bytes(20), { status: 200 }));
    await expect(s3Bucket(OK, f.fetch).getRange('k', 8, 8)).rejects.toThrow(/getRange.*200/);
  });
  it('getRange: un 206 con menos bytes de los pedidos lanza', async () => {
    const f = fakeFetch(new Response(bytes(5), { status: 206 }));
    await expect(s3Bucket(OK, f.fetch).getRange('k', 8, 8)).rejects.toThrow(/getRange/);
  });
});

describe('s3Bucket — errores y secretos', () => {
  it.each([403, 500, 503])('head y getRange lanzan con %i (no es «no existe»)', async (status) => {
    const bucket = s3Bucket(OK, fakeFetch(new Response('<Error/>', { status })).fetch);
    await expect(bucket.head('k')).rejects.toThrow(new RegExp(`head.*${status}`));
    await expect(bucket.getRange('k', 0, 4)).rejects.toThrow(new RegExp(`getRange.*${status}`));
  });
  it('la Authorization nunca contiene la clave secreta', async () => {
    const f = fakeFetch(new Response(null, { status: 200, headers: { 'content-length': '1', etag: '"e"' } }));
    await s3Bucket(OK, f.fetch).head('k');
    const auth = f.calls[0].headers.get('authorization')!;
    expect(auth).not.toContain(OK.secretAccessKey);
    expect(f.calls[0].url).not.toContain(OK.secretAccessKey);
    expect(f.calls[0].url).not.toContain('X-Amz-Signature');
  });
  it('los mensajes de error no contienen credenciales', async () => {
    const bucket = s3Bucket(OK, fakeFetch(new Response('<Error/>', { status: 403 })).fetch);
    const error = await bucket.head('k').catch((e: Error) => e);
    expect((error as Error).message).not.toMatch(/AK|very-secret/);
  });
});
