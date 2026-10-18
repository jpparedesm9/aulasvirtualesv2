import { defineCloudflareConfig } from '@opennextjs/cloudflare';
import { withRegionalCache } from '@opennextjs/cloudflare/overrides/incremental-cache/regional-cache';
import nullStore from './open-next-cache-store';

/**
 * Caché incremental por centro de datos (ADR-0082): las lecturas `fetch` con `next.revalidate` (tenant, tema, portada,
 * mantenimiento, membresía, directorio, planes) se guardan en la Cache API del colo («regional», TTL = el `revalidate` de cada
 * entrada) y se comparten entre todos los isolates del colo. Antes vivían solo en la memoria de cada isolate y se repetían casi en
 * cada petición. Sin almacén de fondo (ver `open-next-cache-store.ts`), sin `tagCache` (`revalidateTag` de `/bff/revalidate` sigue
 * siendo un no-op: la frescura la marca el `revalidate`, ≤ 60 s, igual que hasta ahora) y sin `queue` (no hay páginas ISR: todo es
 * `force-dynamic`). `bypassTagCacheOnCacheHit` queda en su valor por defecto (false), el recomendado en Next 16.
 */
export default defineCloudflareConfig({
  incrementalCache: withRegionalCache(nullStore, { mode: 'long-lived' }),
});
