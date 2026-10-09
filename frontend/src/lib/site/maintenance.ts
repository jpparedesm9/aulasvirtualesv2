import 'server-only';
import { cache } from 'react';
import { z } from 'zod';
import { fetchBackend } from '@/lib/tenant/server';

const schema = z.object({
  active: z.boolean(),
  title: z.string(),
  message: z.string(),
  endsAt: z.string().nullable(),
});

export type MaintenanceState = z.infer<typeof schema>;

const INACTIVE: MaintenanceState = { active: false, title: '', message: '', endsAt: null };

/**
 * Estado de mantenimiento del host (ya resuelto por el backend para el `Accept-Language` pedido; `endsAt` solo si la institución lo
 * muestra). Caché 60 s por host, invalidable con la etiqueta `site:<host>`, y una vez por petición con `cache` (la guardia de sesión y el marco
 * lo piden con los mismos argumentos). Falla abierto: si el endpoint no responde o devuelve algo inesperado, el sitio sigue funcionando
 * (un mantenimiento roto nunca debe bloquear a todos) y se registra el motivo, sin datos de la petición.
 */
export const getMaintenance = cache(async (host: string, acceptLanguage?: string | null): Promise<MaintenanceState> => {
  try {
    const res = await fetchBackend('/api/public/site/maintenance', { host, acceptLanguage, next: { revalidate: 60, tags: [`site:${host}`] } });
    if (!res.ok) throw new Error(`maintenance lookup failed: ${res.status}`);
    return schema.parse(await res.json());
  } catch (err) {
    console.error('[site] maintenance state unavailable, assuming inactive:', err instanceof Error ? err.message : 'unknown error');
    return INACTIVE;
  }
});
