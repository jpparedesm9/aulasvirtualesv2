/**
 * File: storage-config.ts
 *
 * Connection settings for the S3-compatible bucket, read from the `STORAGE_S3` Worker secret (a JSON
 * object). Parsing is strict and never reports what was wrong with the value: the secret holds
 * credentials, so callers only learn "valid" or "not valid".
 */

/**
 * Interface: S3Config
 *
 * Everything needed to sign and address object requests against one bucket.
 *
 * Fields:
 *
 *    endpoint        - Origin of the S3 API (scheme, host and optional port; no path, no trailing slash).
 *    region          - SigV4 signing region.
 *    bucket          - Bucket name.
 *    accessKeyId     - Read-only access key id.
 *    secretAccessKey - Secret of the access key.
 *    pathStyle       - True for `https://host/bucket/key`, false for `https://bucket.host/key`.
 */
export interface S3Config {
  endpoint: string;
  region: string;
  bucket: string;
  accessKeyId: string;
  secretAccessKey: string;
  pathStyle: boolean;
}

const LOCAL_HTTP_HOSTS = new Set(['localhost', '127.0.0.1']);

function nonEmpty(value: unknown): value is string {
  return typeof value === 'string' && value.trim() !== '';
}

/** Returns the normalized origin when the endpoint is `https://host[:port]` (plain http only for local hosts), else null. */
function normalizeEndpoint(raw: string): string | null {
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    return null;
  }
  const secure = url.protocol === 'https:';
  const local = url.protocol === 'http:' && LOCAL_HTTP_HOSTS.has(url.hostname);
  if (!secure && !local) return null;
  if (url.username || url.password || url.search || url.hash || url.pathname !== '/') return null;
  return url.origin;
}

/**
 * Function: parseStorageConfig
 *
 * Parses and validates the `STORAGE_S3` secret.
 *
 * Parameters:
 *
 *    raw - Raw secret value; undefined when the secret is not set.
 *
 * Returns:
 *
 *    The validated configuration with the endpoint normalized (no trailing slash), or null when the
 *    value is missing, is not a JSON object or any of the six fields is missing or malformed.
 */
export function parseStorageConfig(raw: string | undefined): S3Config | null {
  if (!raw || raw.trim() === '') return null;
  let value: unknown;
  try {
    value = JSON.parse(raw);
  } catch {
    return null;
  }
  if (typeof value !== 'object' || value === null || Array.isArray(value)) return null;
  const v = value as Record<string, unknown>;
  if (!nonEmpty(v.endpoint) || !nonEmpty(v.region) || !nonEmpty(v.bucket) || !nonEmpty(v.accessKeyId) || !nonEmpty(v.secretAccessKey)) return null;
  if (typeof v.pathStyle !== 'boolean') return null;
  const endpoint = normalizeEndpoint(v.endpoint);
  if (!endpoint) return null;
  return { endpoint, region: v.region, bucket: v.bucket, accessKeyId: v.accessKeyId, secretAccessKey: v.secretAccessKey, pathStyle: v.pathStyle };
}

/**
 * Function: encodeKey
 *
 * Percent-encodes an object key for the request path, segment by segment, following strict RFC 3986
 * (`!'()*` are encoded too, as SigV4 canonicalization requires). Slashes are kept.
 *
 * Parameters:
 *
 *    key - Object key, e.g. `t/<tenant>/prv/2026/<id>`.
 *
 * Returns:
 *
 *    The encoded key, safe to append to a URL path.
 */
export function encodeKey(key: string): string {
  return key
    .split('/')
    .map((segment) => encodeURIComponent(segment).replace(/[!'()*]/g, (c) => '%' + c.charCodeAt(0).toString(16).toUpperCase()))
    .join('/');
}

/**
 * Function: objectUrl
 *
 * Builds the URL of one object, in path style or virtual-host style according to the configuration.
 *
 * Parameters:
 *
 *    config - Validated storage configuration.
 *    key    - Object key (unencoded).
 *
 * Returns:
 *
 *    The absolute object URL.
 */
export function objectUrl(config: S3Config, key: string): string {
  const encoded = encodeKey(key);
  if (config.pathStyle) return `${config.endpoint}/${config.bucket}/${encoded}`;
  const url = new URL(config.endpoint);
  return `${url.protocol}//${config.bucket}.${url.host}/${encoded}`;
}
