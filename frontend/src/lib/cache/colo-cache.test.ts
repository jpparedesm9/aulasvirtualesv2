import { cacheUrl, createColoCache, STALE_TTL_SECONDS, ttlSeconds } from './colo-cache';

/** Cache API mínima: guarda la `Response` por URL y deja forzar fallos de lectura o escritura. */
class FakeCache {
  store = new Map<string, Response>();
  failMatch = false;
  failPut = false;
  async match(url: string) { if (this.failMatch) throw new Error('match'); return this.store.get(url)?.clone(); }
  async put(url: string, res: Response) { if (this.failPut) throw new Error('put'); this.store.set(url, res); }
  async delete(url: string) { return this.store.delete(url); }
}

const fetchEntry = (url: string, revalidate?: number) => ({ kind: 'FETCH', data: { headers: {}, body: '{}', status: 200, url }, ...(revalidate === undefined ? {} : { revalidate }) });
const THEME = fetchEntry('https://api.example.test/api/public/theme', 60);
const MAINTENANCE = fetchEntry('https://api.example.test/api/public/site/maintenance', 60);

function setup() {
  const fake = new FakeCache();
  const cache = createColoCache(async () => fake as unknown as Cache, () => 'build-1');
  return { fake, cache };
}
const maxAge = (fake: FakeCache) => [...fake.store.values()].map((r) => r.headers.get('cache-control'));

describe('ttlSeconds', () => {
  it('keeps an entry for a day whatever its revalidate, so Next can serve it stale and refresh it behind', () => {
    expect(STALE_TTL_SECONDS).toBe(86_400);
    expect(ttlSeconds(THEME)).toBe(86_400);
    expect(ttlSeconds({ kind: 'FETCH', data: { headers: {}, body: '[]', status: 200, url: '' } })).toBe(86_400);   // unstable_cache, sin revalidate
    expect(ttlSeconds({ kind: 'APP_PAGE', html: '' })).toBe(86_400);
  });

  it('keeps the maintenance state only for its own revalidate: a scheduled maintenance must show at once', () => {
    expect(ttlSeconds(MAINTENANCE)).toBe(60);
    expect(ttlSeconds(fetchEntry('https://api.example.test/api/public/site/maintenance?x=1', 30))).toBe(30);
    expect(ttlSeconds(fetchEntry('https://api.example.test/api/public/site/maintenance'))).toBe(60);
  });
});

describe('cacheUrl', () => {
  it('builds one URL per build, key and type, encoding each segment', () => {
    expect(cacheUrl('b1', 'abc', 'fetch')).toBe('http://cache.local/b1/abc.fetch');
    expect(cacheUrl('b1', 'a b/c?d')).toBe('http://cache.local/b1/a%20b/c%3Fd.cache');
  });

  it('refuses a key the URL parser could resolve to another entry', () => {
    expect(cacheUrl('b1', 'x/../admin', 'fetch')).toBeNull();
    expect(cacheUrl('b1', './x', 'fetch')).toBeNull();
  });
});

describe('createColoCache', () => {
  it('returns what it stored, with the time it was stored', async () => {
    const { cache } = setup();
    const before = Date.now();
    await cache.set('k1', THEME, 'fetch');
    const got = await cache.get('k1', 'fetch');
    expect(got?.value).toEqual(THEME);
    expect(got?.lastModified).toBeGreaterThanOrEqual(before);
    expect(await cache.get('otra', 'fetch')).toBeNull();
  });

  it('stores a normal entry for a day and the maintenance entry for its revalidate', async () => {
    const { fake, cache } = setup();
    await cache.set('k1', THEME, 'fetch');
    expect(maxAge(fake)).toEqual(['max-age=86400']);
    await cache.set('k2', MAINTENANCE, 'fetch');
    expect(maxAge(fake)).toEqual(['max-age=86400', 'max-age=60']);
  });

  it('keeps entries of different types and builds apart', async () => {
    const fake = new FakeCache();
    let build = 'b1';
    const cache = createColoCache(async () => fake as unknown as Cache, () => build);
    await cache.set('k', THEME, 'fetch');
    expect(await cache.get('k', 'cache')).toBeNull();
    build = 'b2';
    expect(await cache.get('k', 'fetch')).toBeNull();
  });

  it('neither stores nor reads a key with a dot segment', async () => {
    const { fake, cache } = setup();
    await cache.set('x/../k', THEME, 'fetch');
    expect(fake.store.size).toBe(0);
    expect(await cache.get('x/../k', 'fetch')).toBeNull();
  });

  it('behaves as a miss when the Cache API fails, and never throws', async () => {
    const { fake, cache } = setup();
    await cache.set('k1', THEME, 'fetch');
    fake.failMatch = true;
    expect(await cache.get('k1', 'fetch')).toBeNull();
    fake.failPut = true;
    await expect(cache.set('k2', THEME, 'fetch')).resolves.toBeUndefined();
  });

  it('deletes an entry of any type', async () => {
    const { cache } = setup();
    await cache.set('k1', THEME, 'fetch');
    await cache.delete('k1');
    expect(await cache.get('k1', 'fetch')).toBeNull();
  });
});
