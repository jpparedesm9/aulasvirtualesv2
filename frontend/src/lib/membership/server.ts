import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicMembership } from './types';

/**
 * Function: getPublicMembership
 *
 * Public offer of the host (or `null` if the backend does not respond): the home page and `/unirse` keep working without it. Cache 30 s, except with
 * `fresh` (the `/pagar` checkout, where the summary price and the available methods must not lag behind): no cache.
 *
 * Parameters:
 *
 *    host  - Institution host.
 *    fresh - Skips the cache (`false` by default).
 *
 * Returns:
 *
 *    The offer or `null` if the backend does not respond or returns an error.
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
