import { defineCloudflareConfig } from '@opennextjs/cloudflare';
import coloCache from './open-next-cache-store';

/**
 * Caché incremental por centro de datos (ADR-0082): las lecturas `fetch` con `next.revalidate` (tenant, tema, portada,
 * mantenimiento, membresía, directorio, planes) se guardan en la Cache API del colo y se comparten entre todos los isolates del
 * colo. Desde ADR-0130 cada entrada se conserva un día (el mantenimiento, solo su `revalidate`): Next la sirve caducada y la
 * refresca en segundo plano, así que una visita tras más de 60 s sin tráfico ya no espera al backend. Sin almacén de fondo (ver
 * `open-next-cache-store.ts`), sin `tagCache` (`revalidateTag` de `/bff/revalidate` sigue siendo un no-op: tras un rato sin visitas
 * el primer visitante ve el dato de la visita anterior, de hasta un día, y el siguiente ya ve el nuevo) y sin `queue` (no hay
 * páginas ISR: todo es `force-dynamic`).
 */
export default defineCloudflareConfig({
  incrementalCache: coloCache,
});
