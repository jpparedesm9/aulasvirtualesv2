/**
 * File: types.ts
 *
 * Minimal interfaces of the bucket and the cache. `index.ts` adapts the S3 API bucket reader (`s3Bucket`) and `caches.default` to
 * them; the tests use in-memory doubles.
 */

/**
 * Interface: ObjectHead
 *
 * Metadata of a stored object: `size` in bytes and its `etag`.
 */
export interface ObjectHead { size: number; etag: string }

/**
 * Interface: StoredObject
 *
 * An object with a streamed body.
 */
export interface StoredObject extends ObjectHead { body: ReadableStream<Uint8Array> }

/**
 * Interface: ByteRange
 *
 * A span of an object: first byte `offset` and number of bytes `length`.
 */
export interface ByteRange { offset: number; length: number }

/**
 * Interface: BucketLike
 *
 * Read access to the bucket, implemented over the S3 API (signed `HEAD` and `GET` requests), so any S3-compatible store works.
 */
export interface BucketLike {
  /** Metadata of the object, or null when it does not exist; any other failure throws. */
  head(key: string): Promise<ObjectHead | null>;
  /** The whole object or, with `range`, only that span (`size` is still the total). */
  get(key: string, range?: ByteRange): Promise<StoredObject | null>;
}

/**
 * Interface: CacheLike
 *
 * The subset of the Cache API the handler uses.
 */
export interface CacheLike {
  match(url: string): Promise<Response | undefined>;
  put(url: string, response: Response): Promise<void>;
}

/**
 * Interface: HandlerEnv
 *
 * Everything the handler needs, injected so the tests can use doubles.
 *
 * Fields:
 *
 *    signingKey - `SCORM_SIGNING_KEY`; empty means the Worker was deployed without the secret (503).
 *    bucket     - Read access to the package files.
 *    cache      - Edge cache.
 *    playerHtml - The player page (`generated/player.html`).
 *    waitUntil  - Keeps background work (cache writes) alive after the response.
 *    now        - Current time in epoch seconds.
 */
export interface HandlerEnv {
  signingKey: string;
  bucket: BucketLike;
  cache: CacheLike;
  playerHtml: string;
  waitUntil(p: Promise<unknown>): void;
  now(): number;
}
