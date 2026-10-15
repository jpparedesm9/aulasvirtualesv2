import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicMembership } from './types';

/** Oferta pública del host (o `null` si el backend no responde): la portada y `/unirse` siguen funcionando sin ella. Caché 30 s. */
export async function getPublicMembership(host: string): Promise<PublicMembership | null> {
  try {
    const res = await fetchBackend('/api/public/membership', { host, next: { revalidate: 30, tags: [`membership:${host}`] } });
    if (!res.ok) return null;
    return (await res.json()) as PublicMembership;
  } catch (err) {
    console.error('[membership] public offer unavailable for host', host, err);
    return null;
  }
}
