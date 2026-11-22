import 'server-only';
import { headers } from 'next/headers';
import { clientIpFrom } from '@/lib/bff/upstream';
import { env } from '@/lib/env';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicVerification } from './types';

/**
 * Constant: RATE_LIMITED
 *
 * El backend respondió 429: demasiadas consultas desde la IP del visitante (30 por minuto).
 */
export const RATE_LIMITED = 'rate-limited' as const;

/**
 * Function: fetchVerification
 *
 * El certificado con ese código en la institución del host, o `null` si no existe (404), o <RATE_LIMITED> (429). Sin caché: una
 * revocación se ve en la siguiente consulta. Reenvía la IP del visitante (como `buildUpstreamRequest`, según `CLIENT_IP_HEADER`) para
 * que el límite por IP del backend sea por visitante y no de todo el frontend. Cualquier otro fallo lanza, para que no pase por «no existe».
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
