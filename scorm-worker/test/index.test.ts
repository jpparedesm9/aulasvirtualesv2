import { afterEach, describe, expect, it, vi } from 'vitest';
import worker from '../src/index';
import { SECRET } from './fakes';

// Wrangler bundles the player page as text; Vitest has no such rule, so stand in for it.
vi.mock('../generated/player.html', () => ({ default: '<!doctype html>' }));

const VALID_STORAGE = JSON.stringify({ endpoint: 'https://s3.example.net', region: 'r', bucket: 'b', accessKeyId: 'AK', secretAccessKey: 'SK', pathStyle: true });
const { bucket: _omitted, ...WITHOUT_BUCKET } = JSON.parse(VALID_STORAGE);

const ctx = { waitUntil: () => undefined, passThroughOnException: () => undefined } as unknown as ExecutionContext;
const request = () => new Request('https://aulas-contenido.kiwikoders.com/p/v1.x/index.html');

afterEach(() => { vi.unstubAllGlobals(); });

describe('worker.fetch — configuración incompleta', () => {
  it.each([
    ['sin STORAGE_S3', { SCORM_SIGNING_KEY: SECRET }],
    ['con STORAGE_S3 = «{»', { SCORM_SIGNING_KEY: SECRET, STORAGE_S3: '{' }],
    ['con STORAGE_S3 sin bucket', { SCORM_SIGNING_KEY: SECRET, STORAGE_S3: JSON.stringify(WITHOUT_BUCKET) }],
    ['con STORAGE_S3 válido pero sin SCORM_SIGNING_KEY', { STORAGE_S3: VALID_STORAGE }],
  ])('503 con no-store y sin tocar la red %s', async (_name, secrets) => {
    const spy = vi.fn(async () => new Response(null, { status: 200 }));
    vi.stubGlobal('fetch', spy);
    const response = await worker.fetch(request(), secrets as unknown as Env, ctx);
    expect(response.status).toBe(503);
    expect(response.headers.get('cache-control')).toBe('no-store');
    expect(spy).not.toHaveBeenCalled();
  });
});
