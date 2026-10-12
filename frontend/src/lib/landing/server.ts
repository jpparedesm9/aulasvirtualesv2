import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import { parseDirectory, SAMPLE_DIRECTORY, type DirectoryItem } from './directory';

export interface DirectoryResult {
  /** El backend expone el directorio (aunque esté vacío): habilita el interruptor «Mostrar en el directorio» del lanzador. */
  enabled: boolean;
  items: DirectoryItem[];
}

/**
 * Instituciones públicas para la landing. Caché 5 min. Nunca lanza: si el backend no responde o aún no implementa
 * el endpoint, la landing se muestra sin directorio. En `next dev` se usan datos de muestra para poder ver el diseño.
 */
export async function getPublicDirectory(host: string): Promise<DirectoryResult> {
  try {
    const res = await fetchBackend('/api/public/directory', { host, next: { revalidate: 300, tags: ['directory'] } });
    if (res.ok) return { enabled: true, items: parseDirectory(await res.json()) };
  } catch {
    /* sin backend: cae al bloque siguiente */
  }
  if (process.env.NODE_ENV === 'development') return { enabled: true, items: SAMPLE_DIRECTORY };
  return { enabled: false, items: [] };
}
