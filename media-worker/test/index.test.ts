import { afterEach, describe, expect, it, vi } from 'vitest';
import worker from '../src/index';
import { SECRET } from './fakes';

const VALID_STORAGE = JSON.stringify({ endpoint: 'https://s3.example.net', region: 'r', bucket: 'b', accessKeyId: 'AK', secretAccessKey: 'SK', pathStyle: true });
const { bucket: _omitted, ...WITHOUT_BUCKET } = JSON.parse(VALID_STORAGE);

const ctx = { waitUntil: () => undefined, passThroughOnException: () => undefined } as unknown as ExecutionContext;
const request = () => new Request('https://media.aulasvirtuales.cloud/v/t/x/prv/2026/y?exp=1&sig=' + 'a'.repeat(64));

afterEach(() => { vi.unstubAllGlobals(); });

describe('worker.fetch — configuración incompleta', () => {
  it.each([
    ['sin STORAGE_S3', { MEDIA_SIGNING_KEY: SECRET }],
    ['con STORAGE_S3 = «{»', { MEDIA_SIGNING_KEY: SECRET, STORAGE_S3: '{' }],
    ['con STORAGE_S3 sin bucket', { MEDIA_SIGNING_KEY: SECRET, STORAGE_S3: JSON.stringify(WITHOUT_BUCKET) }],
    ['con STORAGE_S3 válido pero sin MEDIA_SIGNING_KEY', { STORAGE_S3: VALID_STORAGE }],
  ])('503 con no-store y sin tocar la red %s', async (_name, secrets) => {
    const spy = vi.fn(async () => new Response(null, { status: 200 }));
    vi.stubGlobal('fetch', spy);
    const response = await worker.fetch(request(), { ALLOWED_ORIGIN_SUFFIX: '.aulasvirtuales.cloud', ...secrets } as unknown as Env, ctx);
    expect(response.status).toBe(503);
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(spy).not.toHaveBeenCalled();
  });
});
