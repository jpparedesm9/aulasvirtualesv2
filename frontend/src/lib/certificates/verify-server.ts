import 'server-only';
import { headers } from 'next/headers';
import { clientIpFrom } from '@/lib/bff/upstream';
import { env } from '@/lib/env';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicVerification } from './types';

/**
 * Constant: RATE_LIMITED
 *
 * The backend answered 429: too many queries from the visitor's IP (30 per minute).
 */
export const RATE_LIMITED = 'rate-limited' as const;

/**
 * Function: fetchVerification
 *
 * The certificate with that code in the host's institution, or `null` if it does not exist (404), or <RATE_LIMITED> (429). No cache: a
 * revocation is seen on the next query. It forwards the visitor's IP (like `buildUpstreamRequest`, per `CLIENT_IP_HEADER`) so that
 * the backend's per-IP limit is per visitor and not for the whole frontend. Any other failure throws, so it does not pass as «no existe».
 */
export async function fetchVerification(host: string, code: string): Promise<PublicVerification | null | typeof RATE_LIMITED> {
  const ip = clientIpFrom(await headers(), env().CLIENT_IP_HEADER);
  const res = await fetchBackend(`/api/public/certificates/${encodeURIComponent(code)}`, {
    host, cache: 'no-store', ...(ip ? { headers: { 'X-Forwarded-For': ip } } : {}),
  });
  if (res.status === 404) return null;
  if (res.status === 429) return RATE_LIMITED;
  if (!res.ok) throw new Error(`certificate verification failed: ${res.status}`);
  return (await res.json()) as PublicVerification;
}
