/**
 * File: colo-cache.ts
 *
 * Caché incremental de OpenNext sobre la Cache API del centro de datos, con «copia al instante» (ADR-0130).
 *
 * Next sirve una entrada caducada y la refresca en segundo plano, pero solo si la entrada sigue en la caché. El envoltorio regional
 * de OpenNext la guardaba con `max-age` = su `revalidate` (60 s para tenant, tema y portada): desaparecía justo al caducar y la
 * siguiente visita esperaba al backend. Aquí cada entrada se conserva un día; quién está caducada lo sigue decidiendo Next con el
 * `revalidate` de cada `fetch`. Coste: tras un rato sin visitas, el primer visitante ve el dato de la visita anterior.
 *
 * Sin dependencias de `@opennextjs/*` para poder probarlo: `open-next-cache-store.ts` lo conecta con `caches` y el id del build.
 */

/**
 * Constant: STALE_TTL_SECONDS
 *
 * Vida de una entrada en la Cache API: un día (86 400 s). Quién está caducada lo decide Next con el `revalidate` de cada `fetch`.
 */
export const STALE_TTL_SECONDS = 86_400;

/**
 * Constants: Mantenimiento y tipos de entrada
 *
 * - MAINTENANCE_PATH: ruta del backend cuyo estado no admite copia vieja: un mantenimiento programado debe verse a la primera.
 * - MAINTENANCE_FALLBACK_SECONDS: vida de esa entrada (60 s) si no trae `revalidate` válido.
 * - CACHE_TYPES: tipos de entrada que <createColoCache> borra por clave (`cache`, `fetch`, `composable`).
 */
const MAINTENANCE_PATH = '/api/public/site/maintenance';
const MAINTENANCE_FALLBACK_SECONDS = 60;
const CACHE_TYPES = ['cache', 'fetch', 'composable'] as const;

/**
 * Interface: ColoCacheEntry
 *
 * Entrada guardada: el valor de Next y su marca de tiempo de escritura (`lastModified`).
 */
export interface ColoCacheEntry { value: unknown; lastModified: number }

/**
 * Function: ttlSeconds
 *
 * Segundos que la Cache API conserva una entrada: un día, salvo el mantenimiento, que conserva su `revalidate`.
 *
 * Parameters:
 *
 *    value - Valor que Next quiere guardar; se reconoce el mantenimiento por la URL de `value.data.url`.
 *
 * Returns:
 *
 *    <STALE_TTL_SECONDS>, o el `revalidate` positivo del mantenimiento (60 si no lo trae).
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
 * URL de la entrada en la Cache API. Cada segmento va codificado y una clave con un segmento `.` o `..` no tiene URL: el analizador
 * de URL la resolvería a la de otra entrada.
 *
 * Parameters:
 *
 *    buildId   - Id del build (aísla las entradas de cada versión).
 *    key       - Clave de Next.
 *    cacheType - Tipo de entrada (`cache` por defecto).
 *
 * Returns:
 *
 *    La URL sintética en `http://cache.local`, o `null` si la clave no tiene URL segura.
 */
export function cacheUrl(buildId: string, key: string, cacheType = 'cache'): string | null {
  const segments = `/${buildId}/${key}.${cacheType}`.replace(/\/+/g, '/').split('/');
  if (segments.some((s) => s === '.' || s === '..')) return null;
  return `http://cache.local${segments.map(encodeURIComponent).join('/')}`;
}

/**
 * Function: createColoCache
 *
 * Crea el almacén (`name` `cf-colo-swr`) con `get`, `set` y `delete`. La Cache API se abre una sola vez y de forma perezosa.
 * Un fallo de lectura, escritura o borrado se registra con `console.error` y se trata como fallo de caché (`get` devuelve `null`):
 * nunca rompe la petición. `delete` borra la clave en todos los tipos de <CACHE_TYPES>.
 *
 * Parameters:
 *
 *    open    - Abre la Cache API (en Workers, `caches.open(...)`).
 *    buildId - Devuelve el id del build actual.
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
        // `Date.now()` en Workers es la hora de la última E/S: suficiente para medir la edad de una entrada.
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
