import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicMembership } from './types';

/**
 * Function: getPublicMembership
 *
 * Oferta pública del host (o `null` si el backend no responde): la portada y `/unirse` siguen funcionando sin ella. Caché 30 s, salvo con
 * `fresh` (el checkout de `/pagar`, donde el precio del resumen y los medios disponibles no pueden ir atrasados): sin caché.
 *
 * Parameters:
 *
 *    host  - Host de la institución.
 *    fresh - Omite la caché (por defecto `false`).
 *
 * Returns:
 *
 *    La oferta o `null` si el backend no responde o devuelve error.
 */
export async function getPublicMembership(host: string, { fresh = false }: { fresh?: boolean } = {}): Promise<PublicMembership | null> {
  try {
    const res = await fetchBackend('/api/public/membership', fresh ? { host, cache: 'no-store' } : { host, next: { revalidate: 30, tags: [`membership:${host}`] } });
    if (!res.ok) return null;
    return (await res.json()) as PublicMembership;
  } catch (err) {
    console.error('[membership] public offer unavailable for host', host, err);
    return null;
  }
}
