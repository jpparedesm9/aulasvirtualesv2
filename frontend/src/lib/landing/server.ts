import 'server-only';
import type { PublicPlans } from '@/lib/billing/types';
import { fetchBackend } from '@/lib/tenant/server';
import { parseDirectory, SAMPLE_DIRECTORY, type DirectoryItem } from './directory';
import { parsePublicPlans, SAMPLE_PLANS } from './plans';

export interface DirectoryResult {
  /** El backend expone el directorio (aunque esté vacío): habilita la sección y el interruptor «Mostrar en el directorio». */
  enabled: boolean;
  /** El backend lo expone pero falló (5xx o sin respuesta): se muestra el estado de error con reintento. */
  error: boolean;
  items: DirectoryItem[];
}

/**
 * Instituciones públicas para la landing. Caché 5 min. Nunca lanza.
 * 404/501 = el backend aún no implementa el directorio: la landing lo oculta. Otro fallo = estado de error con reintento.
 * En `next dev`, sin directorio, se usan datos de muestra para poder ver el diseño.
 */
export async function getPublicDirectory(host: string): Promise<DirectoryResult> {
  let error = false;
  try {
    const res = await fetchBackend('/api/public/directory', { host, next: { revalidate: 300, tags: ['directory'] } });
    if (res.ok) return { enabled: true, error: false, items: parseDirectory(await res.json()) };
    error = res.status !== 404 && res.status !== 501;
  } catch {
    error = true;
  }
  if (process.env.NODE_ENV === 'development') return { enabled: true, error: false, items: SAMPLE_DIRECTORY };
  return { enabled: false, error, items: [] };
}

/** Planes para la sección de precios. Caché 5 min. 404 o fallo ⇒ null (la sección se oculta); en `next dev` sin backend, datos de muestra. Nunca lanza. */
export async function getPublicPlans(host: string): Promise<PublicPlans | null> {
  try {
    const res = await fetchBackend('/api/public/plans', { host, next: { revalidate: 300, tags: ['plans'] } });
    if (res.ok) return parsePublicPlans(await res.json());
  } catch { /* sin planes */ }
  return process.env.NODE_ENV === 'development' ? SAMPLE_PLANS : null;
}
