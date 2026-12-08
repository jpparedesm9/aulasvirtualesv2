/**
 * File: types.ts
 *
 * Minimal bucket and cache interfaces: `index.ts` adapts the S3 client and `caches.default` to them;
 * tests use in-memory fakes.
 */
export interface ObjectMeta { size: number; etag: string; contentType: string }

export interface BucketLike {
  head(key: string): Promise<ObjectMeta | null>;
  getRange(key: string, offset: number, length: number): Promise<ArrayBuffer | null>;
}

export interface CacheLike {
  match(url: string): Promise<Response | undefined>;
  put(url: string, response: Response): Promise<void>;
}

export interface HandlerEnv {
  signingKey: string;
  allowedOriginSuffix: string;
  /** Hostname serving public assets without a token; empty means there is no public host. */
  publicHost: string;
  bucket: BucketLike;
  cache: CacheLike;
  waitUntil(p: Promise<unknown>): void;
  /** Epoch seconds. */
  now(): number;
}
