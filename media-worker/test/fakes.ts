import { sign } from '../src/token';
import type { BucketLike, CacheLike, HandlerEnv, ObjectMeta } from '../src/types';

export const SECRET = 'test-signing-key';
export const EXP = 1760000000;
export const KEY = 't/00000000-0000-0000-0000-000000000001/prv/2026/00000000-0000-0000-0000-000000000002';
export const ORIGIN = 'https://media.aulasvirtuales.cloud';

export class FakeBucket implements BucketLike {
  objects = new Map<string, { bytes: Uint8Array; contentType: string; etag: string }>();
  heads = 0;
  reads: Array<{ offset: number; length: number }> = [];
  failing = false;

  put(key: string, bytes: Uint8Array, contentType = 'video/mp4', etag = '"etag-1"') { this.objects.set(key, { bytes, contentType, etag }); }

  async head(key: string): Promise<ObjectMeta | null> {
    if (this.failing) throw new Error('bucket down');
    this.heads++;
    const o = this.objects.get(key);
    return o ? { size: o.bytes.byteLength, etag: o.etag, contentType: o.contentType } : null;
  }

  async getRange(key: string, offset: number, length: number): Promise<ArrayBuffer | null> {
    if (this.failing) throw new Error('bucket down');
    this.reads.push({ offset, length });
    const o = this.objects.get(key);
    if (!o) return null;
    return o.bytes.slice(offset, offset + length).buffer as ArrayBuffer;
  }
}

export class FakeCache implements CacheLike {
  entries = new Map<string, { headers: Record<string, string>; body: ArrayBuffer }>();
  hits = 0;

  async match(url: string): Promise<Response | undefined> {
    const e = this.entries.get(url);
    if (!e) return undefined;
    this.hits++;
    return new Response(e.body.slice(0), { headers: e.headers });
  }

  async put(url: string, response: Response): Promise<void> {
    this.entries.set(url, { headers: Object.fromEntries(response.headers.entries()), body: await response.arrayBuffer() });
  }

  keys(): string[] { return [...this.entries.keys()]; }
}

export interface TestEnv extends HandlerEnv { bucket: FakeBucket; cache: FakeCache; pending: Promise<unknown>[] }

export function env(overrides: Partial<HandlerEnv> = {}): TestEnv {
  const pending: Promise<unknown>[] = [];
  return {
    signingKey: SECRET,
    allowedOriginSuffix: '.aulasvirtuales.cloud',
    publicHost: 's3.aulasvirtuales.cloud',
    bucket: new FakeBucket(),
    cache: new FakeCache(),
    waitUntil: (p) => { pending.push(p); },
    now: () => EXP - 60,
    pending,
    ...overrides,
  } as TestEnv;
}

export async function url(key = KEY, exp = EXP, sig?: string): Promise<string> {
  return `${ORIGIN}/v/${key}?exp=${exp}&sig=${sig ?? (await sign(SECRET, key, exp))}`;
}

export function pattern(n: number): Uint8Array {
  const out = new Uint8Array(n);
  for (let i = 0; i < n; i++) out[i] = i % 251;
  return out;
}

export async function body(res: Response): Promise<Uint8Array> { return new Uint8Array(await res.arrayBuffer()); }

export function sameBytes(a: Uint8Array, b: Uint8Array): boolean {
  if (a.byteLength !== b.byteLength) return false;
  for (let i = 0; i < a.byteLength; i++) if (a[i] !== b[i]) return false;
  return true;
}
