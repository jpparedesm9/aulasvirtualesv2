/** Interfaces mínimas del bucket y de la caché: `index.ts` las adapta al binding R2 y a `caches.default`; las pruebas usan dobles en memoria. */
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
  bucket: BucketLike;
  cache: CacheLike;
  waitUntil(p: Promise<unknown>): void;
  /** Segundos epoch. */
  now(): number;
}
