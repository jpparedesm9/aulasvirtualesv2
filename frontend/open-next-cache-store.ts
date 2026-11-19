import type { withRegionalCache } from '@opennextjs/cloudflare/overrides/incremental-cache/regional-cache';
import { createColoCache } from './src/lib/cache/colo-cache';

/** Tipo del almacén que envuelve `withRegionalCache` (`@opennextjs/aws` no es dependencia directa: no se puede importar su tipo). */
type IncrementalCache = Parameters<typeof withRegionalCache>[0];

/**
 * La caché incremental vive solo en la Cache API del centro de datos (ADR-0082): sin almacén de fondo, un fallo va directo al backend.
 * Se probó R2 como almacén de fondo (bucket en ENAM): cada lectura desde MIA costaba 150–200 ms y una petición fría hacía hasta
 * seis, con lo que la ruta fría pasaba de 0,7 s a 1,5–2 s. Con el tráfico actual (un solo colo, pocas visitas por minuto) la
 * caché por colo da los mismos aciertos sin ese coste. Si aparece tráfico en varias regiones, volver a `r2IncrementalCache`.
 */
/**
 * Desde ADR-0130 la caché incremental es `createColoCache` (`src/lib/cache/colo-cache.ts`): la misma Cache API del centro de datos,
 * pero cada entrada se conserva un día en lugar de su `revalidate`, para que Next la sirva caducada y la refresque por detrás.
 * Ya no se usa `withRegionalCache` (fijaba `max-age` = `revalidate`); se importa solo por el tipo.
 */
const coloCache = createColoCache(() => caches.open('incremental-cache'), () => process.env.OPEN_NEXT_BUILD_ID ?? 'no-build-id') as unknown as IncrementalCache;

export default coloCache;
