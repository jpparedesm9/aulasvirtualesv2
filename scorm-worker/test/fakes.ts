import { sign } from '../src/token';
import type { BucketLike, ByteRange, CacheLike, HandlerEnv, ObjectHead, StoredObject } from '../src/types';

export const SECRET = 'test-scorm-key';
export const EXP = 1760000000;
export const TENANT = '00000000-0000-0000-0000-000000000001';
export const PKG = '00000000-0000-0000-0000-000000000002';
export const ANA = '00000000-0000-0000-0000-000000000003';
export const LUIS = '00000000-0000-0000-0000-000000000004';
export const ACME = 'https://acme.aulasvirtuales.cloud';
export const OTRA = 'https://otra.aulasvirtuales.cloud';
export const HOST = 'https://aulas-contenido.kiwikoders.com';
export const PREFIX = `t/${TENANT}/scorm/${PKG}/`;
export const PLAYER_HTML = '<!doctype html><title>contenedora</title>';

export class FakeBucket implements BucketLike {
  objects = new Map<string, { bytes: Uint8Array; etag: string }>();
  heads = 0;
  gets: Array<{ key: string; range?: ByteRange }> = [];
  failing = false;

  put(key: string, bytes: Uint8Array | string, etag = '"etag-1"') {
    this.objects.set(key, { bytes: typeof bytes === 'string' ? new TextEncoder().encode(bytes) : bytes, etag });
  }

  async head(key: string): Promise<ObjectHead | null> {
    if (this.failing) throw new Error('r2 down');
    this.heads++;
    const o = this.objects.get(key);
    return o ? { size: o.bytes.byteLength, etag: o.etag } : null;
  }

  async get(key: string, range?: ByteRange): Promise<StoredObject | null> {
    if (this.failing) throw new Error('r2 down');
    this.gets.push(range ? { key, range } : { key });
    const o = this.objects.get(key);
    if (!o) return null;
    const bytes = range ? o.bytes.slice(range.offset, range.offset + range.length) : o.bytes;
    return { size: o.bytes.byteLength, etag: o.etag, body: new Response(bytes).body! };
  }
}

export class FakeCache implements CacheLike {
  entries = new Map<string, { status: number; headers: Record<string, string>; body: ArrayBuffer }>();
  hits = 0;

  async match(url: string): Promise<Response | undefined> {
    const e = this.entries.get(url);
    if (!e) return undefined;
    this.hits++;
    return new Response(e.body.slice(0), { status: e.status, headers: e.headers });
  }

  async put(url: string, response: Response): Promise<void> {
    // Como la Cache API: no guarda respuestas parciales ni con Set-Cookie.
    if (response.status === 206 || response.headers.has('set-cookie')) throw new Error('not cacheable');
    this.entries.set(url, { status: response.status, headers: Object.fromEntries(response.headers.entries()), body: await response.arrayBuffer() });
  }

  keys(): string[] { return [...this.entries.keys()]; }
}

export interface TestEnv extends HandlerEnv { bucket: FakeBucket; cache: FakeCache; pending: Promise<unknown>[] }

export function env(overrides: Partial<HandlerEnv> = {}): TestEnv {
  const pending: Promise<unknown>[] = [];
  return {
    signingKey: SECRET,
    bucket: new FakeBucket(),
    cache: new FakeCache(),
    playerHtml: PLAYER_HTML,
    waitUntil: (p) => { pending.push(p); },
    now: () => EXP - 60,
    pending,
    ...overrides,
  } as TestEnv;
}

export function token(opts: { user?: string; origin?: string; pkg?: string; exp?: number; key?: string } = {}): Promise<string> {
  return sign(opts.key ?? SECRET, TENANT, opts.pkg ?? PKG, opts.user ?? ANA, opts.origin ?? ACME, opts.exp ?? EXP);
}

export async function fileUrl(path: string, opts: Parameters<typeof token>[0] = {}): Promise<string> {
  return `${HOST}/p/${await token(opts)}/${path}`;
}

export async function playerUrl(opts: Parameters<typeof token>[0] = {}): Promise<string> {
  return `${HOST}/player/${await token(opts)}`;
}

export const get = (u: string, headers: Record<string, string> = {}, method = 'GET') => new Request(u, { method, headers });
