/**
 * File: contract-bucket.ts
 *
 * Decides what the S3 integration test does with its bucket before it starts. The test runs against
 * a local MinIO in CI (where the container starts without the bucket) and, on demand, against a real
 * provider with a key scoped to one bucket, which may not create buckets. So a bucket is created only
 * on a local MinIO; on any other host a missing bucket is a setup error, never a reason to create one.
 */

/**
 * Type: BucketSetup
 *
 * What to do with the bucket: `ready` (it exists), `create` (missing on a local MinIO), `missing`
 * (missing on a real provider: fail and say it must exist) or `error` (any other answer to the HEAD).
 */
export type BucketSetup = 'ready' | 'create' | 'missing' | 'error';

/** Hosts of a local MinIO, the only place where the test may create its bucket. */
const LOCAL_HOSTS = new Set(['localhost', '127.0.0.1']);

/**
 * Function: bucketSetup
 *
 * Maps the endpoint host and the status of a `HEAD` on the bucket to what the test must do.
 *
 * Parameters:
 *
 *    endpointHost - Host name of the configured endpoint, without port (`new URL(endpoint).hostname`).
 *    headStatus   - HTTP status of the signed `HEAD` on the bucket.
 *
 * Returns:
 *
 *    The decision; see <BucketSetup>.
 */
export function bucketSetup(endpointHost: string, headStatus: number): BucketSetup {
  if (headStatus >= 200 && headStatus < 300) return 'ready';
  if (headStatus !== 404) return 'error';
  return LOCAL_HOSTS.has(endpointHost) ? 'create' : 'missing';
}
