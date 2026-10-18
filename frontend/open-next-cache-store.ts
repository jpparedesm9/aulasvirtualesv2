import { withRegionalCache } from '@opennextjs/cloudflare/overrides/incremental-cache/regional-cache';

/** Tipo del almacén que envuelve `withRegionalCache` (`@opennextjs/aws` no es dependencia directa: no se puede importar su tipo). */
type IncrementalCache = Parameters<typeof withRegionalCache>[0];

/**
 * Almacén «nulo» para `withRegionalCache` (ADR-0082): la caché incremental vive solo en la Cache API del centro de datos.
 * El envoltorio regional de OpenNext hace todo el trabajo (lee y escribe en `caches.open('incremental-cache')` con
 * `max-age` = el `revalidate` de cada entrada); este almacén nunca tiene nada, así que un fallo regional va directo al backend.
 * Se probó R2 como almacén de fondo (bucket en ENAM): cada lectura desde MIA costaba 150–200 ms y una petición fría hacía hasta
 * seis, con lo que la ruta fría pasaba de 0,7 s a 1,5–2 s. Con el tráfico actual (un solo colo, pocas visitas por minuto) la
 * caché por colo da los mismos aciertos sin ese coste. Si aparece tráfico en varias regiones, volver a `r2IncrementalCache`.
 */
const nullStore: IncrementalCache = {
  name: 'cf-null-store',
  async get() { return null; },
  async set() { /* nada que guardar */ },
  async delete() { /* nada que borrar */ },
};

export default nullStore;
