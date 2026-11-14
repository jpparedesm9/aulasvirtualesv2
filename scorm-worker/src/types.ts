/** Interfaces mínimas del bucket y de la caché: `index.ts` las adapta al binding R2 y a `caches.default`; las pruebas usan dobles en memoria. */
export interface ObjectHead { size: number; etag: string }

export interface StoredObject extends ObjectHead { body: ReadableStream<Uint8Array> }

export interface ByteRange { offset: number; length: number }

export interface BucketLike {
  head(key: string): Promise<ObjectHead | null>;
  /** El objeto entero o, con `range`, solo ese tramo (`size` sigue siendo el total). */
  get(key: string, range?: ByteRange): Promise<StoredObject | null>;
}

export interface CacheLike {
  match(url: string): Promise<Response | undefined>;
  put(url: string, response: Response): Promise<void>;
}

export interface HandlerEnv {
  /** `SCORM_SIGNING_KEY`; vacío = el Worker se desplegó sin el secreto (503). */
  signingKey: string;
  bucket: BucketLike;
  cache: CacheLike;
  /** La contenedora (`generated/player.html`). */
  playerHtml: string;
  waitUntil(p: Promise<unknown>): void;
  /** Segundos epoch. */
  now(): number;
}
