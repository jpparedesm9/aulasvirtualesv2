import { AwsClient } from 'aws4fetch';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { objectUrl, type S3Config } from '../src/storage-config';
import { s3Bucket } from '../src/s3-bucket';
import { bucketSetup } from './contract-bucket';

/**
 * Contract test against a real S3-compatible store (a local MinIO in CI, a real provider on demand
 * with `make storage-contract`). Skipped unless STORAGE_CONTRACT_ENDPOINT is set; uses a throwaway
 * prefix and cleans up after itself. The bucket is created only on a local MinIO (see contract-bucket.ts).
 */
// The project has no Node typings (Workers types only); Vitest runs in Node, so declare just what is read.
declare const process: { env: Record<string, string | undefined> };
const env = process.env;

describe.skipIf(!env.STORAGE_CONTRACT_ENDPOINT)('s3Bucket contra un S3 real', () => {
  const config: S3Config = {
    endpoint: env.STORAGE_CONTRACT_ENDPOINT ?? '',
    region: env.STORAGE_CONTRACT_REGION ?? '',
    bucket: env.STORAGE_CONTRACT_BUCKET ?? '',
    accessKeyId: env.STORAGE_CONTRACT_ACCESS_KEY ?? '',
    secretAccessKey: env.STORAGE_CONTRACT_SECRET_KEY ?? '',
    pathStyle: env.STORAGE_CONTRACT_PATH_STYLE !== 'false',
  };
  const client = new AwsClient({ accessKeyId: config.accessKeyId, secretAccessKey: config.secretAccessKey, service: 's3', region: config.region });
  const prefix = `_contract/${crypto.randomUUID()}`;
  const key = `${prefix}/Módulo 1/intro (v2)+a.html`;
  const content = Uint8Array.from({ length: 30 }, (_, i) => i);
  const bucket = s3Bucket(config);

  beforeAll(async () => {
    // HEAD first: the bucket is created only on a local MinIO; a real provider's bucket must already exist
    const bucketUrl = objectUrl(config, '').replace(/\/$/, '');
    const head = await client.fetch(bucketUrl, { method: 'HEAD' });
    await head.body?.cancel();
    const setup = bucketSetup(new URL(config.endpoint).hostname, head.status);
    if (setup === 'missing') throw new Error(`The bucket "${config.bucket}" must exist: this test never creates a bucket on a real provider`);
    if (setup === 'error') throw new Error(`HEAD of the bucket "${config.bucket}" answered HTTP ${head.status}`);
    if (setup === 'create') {
      const created = await client.fetch(bucketUrl, { method: 'PUT' });
      expect([200, 409]).toContain(created.status);
      await created.body?.cancel();
    }
    const put = await client.fetch(objectUrl(config, key), { method: 'PUT', body: content, headers: { 'content-type': 'text/html' } });
    expect(put.status).toBe(200);
    await put.body?.cancel();
  });

  afterAll(async () => {
    const deleted = await client.fetch(objectUrl(config, key), { method: 'DELETE' });
    await deleted.body?.cancel();
  });

  it('head devuelve tamaño 30 y un ETag', async () => {
    const meta = await bucket.head(key);
    expect(meta?.size).toBe(30);
    expect(meta?.etag).toBeTruthy();
  });

  it('get entero devuelve los 30 bytes', async () => {
    const got = await bucket.get(key);
    expect(got?.size).toBe(30);
    expect(new Uint8Array(await new Response(got!.body).arrayBuffer())).toEqual(content);
  });

  it('get con { offset: 10, length: 5 } devuelve 5 bytes y size 30', async () => {
    const got = await bucket.get(key, { offset: 10, length: 5 });
    expect(got?.size).toBe(30);
    expect(Array.from(new Uint8Array(await new Response(got!.body).arrayBuffer()))).toEqual(Array.from(content.slice(10, 15)));
  });

  it('una clave inexistente es null en head y en get', async () => {
    expect(await bucket.head(`${prefix}/no-existe`)).toBeNull();
    expect(await bucket.get(`${prefix}/no-existe`)).toBeNull();
  });
});
