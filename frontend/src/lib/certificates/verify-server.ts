import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import type { PublicVerification } from './types';

/**
 * El certificado con ese código en la institución del host, o `null` si no existe (404). Sin caché: una revocación se ve en la siguiente
 * consulta. Cualquier otro fallo lanza, para que no pase por «no existe».
 */
export async function fetchVerification(host: string, code: string): Promise<PublicVerification | null> {
  const res = await fetchBackend(`/api/public/certificates/${encodeURIComponent(code)}`, { host, cache: 'no-store' });
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`certificate verification failed: ${res.status}`);
  return (await res.json()) as PublicVerification;
}
