/**
 * File: s3-bucket.ts
 *
 * Read-only bucket adapter over the S3 API: `BucketLike` implemented with SigV4-signed `HEAD` and
 * ranged `GET` requests. Works against any S3-compatible store (path style or virtual-host style).
 * The signature travels in the `Authorization` header, never in the URL, and error messages carry
 * only the step and the HTTP status so credentials cannot leak into logs.
 */
import { AwsClient } from 'aws4fetch';
import { objectUrl, type S3Config } from './storage-config';
import type { BucketLike } from './types';

const DEFAULT_CONTENT_TYPE = 'application/octet-stream';

/** Releases the connection of a response whose body is not going to be read; does not wait for the cancellation to settle. */
function discard(response: Response): void {
  response.body?.cancel().catch(() => undefined);
}

/** Parses a non-negative integer header value; null when it is missing or not a plain number. */
function toSize(value: string | null): number | null {
  return value !== null && /^\d+$/.test(value.trim()) ? Number(value) : null;
}

/**
 * Function: s3Bucket
 *
 * Creates a read-only `BucketLike` backed by the S3 API.
 *
 * Parameters:
 *
 *    config  - Validated storage configuration (see parseStorageConfig).
 *    fetcher - Transport used to send the signed requests; defaults to the global `fetch`.
 *
 * Returns:
 *
 *    A bucket whose `head` and `getRange` return null when the object does not exist (HTTP 404).
 *
 * Throws:
 *
 *    Error - From `head` and `getRange` on any other failure: a non-success status, a `HEAD` without
 *    a numeric `Content-Length`, a ranged read answered with 200 (Range ignored) or with a body of
 *    the wrong length. The message names the step and the status only.
 */
export function s3Bucket(config: S3Config, fetcher: typeof fetch = fetch): BucketLike {
  const client = new AwsClient({ accessKeyId: config.accessKeyId, secretAccessKey: config.secretAccessKey, service: 's3', region: config.region });

  async function send(key: string, method: 'HEAD' | 'GET', headers: Record<string, string> = {}): Promise<Response> {
    const signed = await client.sign(objectUrl(config, key), { method, headers });
    return fetcher(signed);
  }

  return {
    async head(key) {
      const response = await send(key, 'HEAD');
      discard(response);
      if (response.status === 404) return null;
      if (!response.ok) throw new Error(`S3 head failed: HTTP ${response.status}`);
      // never size 0 for a missing header: an empty object is served and cached as such
      const size = toSize(response.headers.get('content-length'));
      if (size === null) throw new Error(`S3 head failed: HTTP ${response.status} without a numeric content-length`);
      return {
        size,
        etag: response.headers.get('etag') ?? '',
        contentType: response.headers.get('content-type') ?? DEFAULT_CONTENT_TYPE,
      };
    },

    async getRange(key, offset, length) {
      const response = await send(key, 'GET', { range: `bytes=${offset}-${offset + length - 1}` });
      if (response.status === 404) {
        discard(response);
        return null;
      }
      if (response.status !== 206) {
        discard(response);
        throw new Error(`S3 getRange failed: HTTP ${response.status}`);
      }
      const body = await response.arrayBuffer();
      if (body.byteLength !== length) throw new Error(`S3 getRange failed: HTTP 206 with ${body.byteLength} of ${length} bytes`);
      return body;
    },
  };
}
