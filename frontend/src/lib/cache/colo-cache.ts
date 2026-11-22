/**
 * File: colo-cache.ts
 *
 * OpenNext incremental cache on top of the data center's Cache API, with an "instant copy" (stale-while-revalidate) behaviour (ADR-0130).
 *
 * Next serves an expired entry and refreshes it in the background, but only if the entry is still in the cache. OpenNext's regional
 * wrapper stored it with `max-age` = its `revalidate` (60 s for tenant, theme and landing page): it disappeared right when it expired and the
 * next visit waited for the backend. Here each entry is kept for a day; which one is expired is still decided by Next with the
 * `revalidate` of each `fetch`. Cost: after a while without visits, the first visitor sees the data from the previous visit.
 *
 * Free of `@opennextjs/*` dependencies so it can be tested: `open-next-cache-store.ts` wires it to `caches` and the build id.
 */

/**
 * Constant: STALE_TTL_SECONDS
 *
 * Lifetime of an entry in the Cache API: one day (86 400 s). Which one is expired is decided by Next with the `revalidate` of each `fetch`.
 */
export const STALE_TTL_SECONDS = 86_400;

/**
 * Constants: Maintenance and entry types
 *
 * - MAINTENANCE_PATH: backend path whose status does not allow a stale copy: a scheduled maintenance must be seen on the first visit.
 * - MAINTENANCE_FALLBACK_SECONDS: lifetime of that entry (60 s) if it carries no valid `revalidate`.
 * - CACHE_TYPES: entry types that <createColoCache> deletes by key (`cache`, `fetch`, `composable`).
 */
const MAINTENANCE_PATH = '/api/public/site/maintenance';
const MAINTENANCE_FALLBACK_SECONDS = 60;
const CACHE_TYPES = ['cache', 'fetch', 'composable'] as const;

/**
 * Interface: ColoCacheEntry
 *
 * Stored entry: Next's value and its write timestamp (`lastModified`).
 */
export interface ColoCacheEntry { value: unknown; lastModified: number }

/**
 * Function: ttlSeconds
 *
 * Seconds the Cache API keeps an entry: one day, except for maintenance, which keeps its `revalidate`.
 *
 * Parameters:
 *
 *    value - Value Next wants to store; maintenance is recognized by the URL in `value.data.url`.
 *
 * Returns:
 *
 *    <STALE_TTL_SECONDS>, or the positive `revalidate` of the maintenance entry (60 if it carries none).
 */
export function ttlSeconds(value: unknown): number {
  const entry = value as { revalidate?: unknown; data?: { url?: unknown } } | null | undefined;
  const url = typeof entry?.data?.url === 'string' ? entry.data.url : '';
  if (!url.split(/[?#]/)[0]!.endsWith(MAINTENANCE_PATH)) return STALE_TTL_SECONDS;
  return typeof entry?.revalidate === 'number' && entry.revalidate > 0 ? entry.revalidate : MAINTENANCE_FALLBACK_SECONDS;
}

/**
 * Function: cacheUrl
 *
 * URL of the entry in the Cache API. Each segment is encoded and a key with a `.` or `..` segment has no URL: the URL parser
 * would resolve it to that of another entry.
 *
 * Parameters:
 *
 *    buildId   - Build id (isolates the entries of each version).
 *    key       - Next key.
 *    cacheType - Entry type (`cache` by default).
 *
 * Returns:
 *
 *    The synthetic URL on `http://cache.local`, or `null` if the key has no safe URL.
 */
export function cacheUrl(buildId: string, key: string, cacheType = 'cache'): string | null {
  const segments = `/${buildId}/${key}.${cacheType}`.replace(/\/+/g, '/').split('/');
  if (segments.some((s) => s === '.' || s === '..')) return null;
  return `http://cache.local${segments.map(encodeURIComponent).join('/')}`;
}

/**
 * Function: createColoCache
 *
 * Creates the store (`name` `cf-colo-swr`) with `get`, `set` and `delete`. The Cache API is opened only once and lazily.
 * A read, write or delete failure is logged with `console.error` and treated as a cache failure (`get` returns `null`):
 * it never breaks the request. `delete` deletes the key in every type of <CACHE_TYPES>.
 *
 * Parameters:
 *
 *    open    - Opens the Cache API (in Workers, `caches.open(...)`).
 *    buildId - Returns the id of the current build.
 */
export function createColoCache(open: () => Promise<Cache>, buildId: () => string) {
  let instance: Promise<Cache> | undefined;
  const cache = () => (instance ??= open());

  return {
    name: 'cf-colo-swr',

    async get(key: string, cacheType?: string): Promise<ColoCacheEntry | null> {
      const url = cacheUrl(buildId(), key, cacheType);
      if (url === null) return null;
      try {
        const hit = await (await cache()).match(url);
        return hit ? ((await hit.json()) as ColoCacheEntry) : null;
      } catch (err) {
        console.error('[colo-cache] lectura fallida', err);
        return null;
      }
    },

    async set(key: string, value: unknown, cacheType?: string): Promise<void> {
      const url = cacheUrl(buildId(), key, cacheType);
      if (url === null) return;
      try {
        // `Date.now()` in Workers is the time of the last I/O: enough to measure the age of an entry.
        const entry: ColoCacheEntry = { value, lastModified: Date.now() };
        await (await cache()).put(url, new Response(JSON.stringify(entry), { headers: { 'cache-control': `max-age=${ttlSeconds(value)}` } }));
      } catch (err) {
        console.error('[colo-cache] escritura fallida', err);
      }
    },

    async delete(key: string): Promise<void> {
      try {
        const c = await cache();
        for (const type of CACHE_TYPES) {
          const url = cacheUrl(buildId(), key, type);
          if (url !== null) await c.delete(url);
        }
      } catch (err) {
        console.error('[colo-cache] borrado fallido', err);
      }
    },
  };
}
