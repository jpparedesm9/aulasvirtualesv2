import { describe, expect, it } from 'vitest';
import { bucketSetup } from './contract-bucket';

describe('bucketSetup (bucket of the S3 integration test)', () => {
  it('an existing bucket is used as it is, on any host', () => {
    expect(bucketSetup('127.0.0.1', 200)).toBe('ready');
    expect(bucketSetup('s3.bhs.io.cloud.ovh.net', 200)).toBe('ready');
  });

  it('a missing bucket is created only on a local MinIO', () => {
    expect(bucketSetup('localhost', 404)).toBe('create');
    expect(bucketSetup('127.0.0.1', 404)).toBe('create');
  });

  it('a missing bucket on any other host fails: the test never creates a bucket on a real provider', () => {
    expect(bucketSetup('s3.bhs.io.cloud.ovh.net', 404)).toBe('missing');
    expect(bucketSetup('acct.r2.cloudflarestorage.com', 404)).toBe('missing');
    expect(bucketSetup('localhost.example.invalid', 404)).toBe('missing');
  });

  it('any other answer to the HEAD is an error, never a reason to create', () => {
    expect(bucketSetup('s3.bhs.io.cloud.ovh.net', 403)).toBe('error');
    expect(bucketSetup('127.0.0.1', 403)).toBe('error');
    expect(bucketSetup('127.0.0.1', 500)).toBe('error');
  });
});
