import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';

const TIMEOUT_MS = 2000;

/**
 * Function: getAuthMethods
 *
 * Métodos de ingreso de la institución (`local`, `google`, `microsoft`), en orden de pantalla. Nunca se cachea: un cambio del administrador
 * se ve en la siguiente carga. Ante cualquier fallo se devuelve solo `local`: el acceso con contraseña no debe depender de los proveedores.
 * La consulta aborta a los 2 s (`TIMEOUT_MS`).
 *
 * Parameters:
 *
 *    host - Host normalizado de la institución.
 *
 * Returns:
 *
 *    Lista de métodos; `['local']` ante estado distinto de 200, cuerpo inválido, error de red o timeout.
 */
export async function getAuthMethods(host: string): Promise<string[]> {
  try {
    const res = await fetchBackend('/api/public/auth-methods', { host, cache: 'no-store', signal: AbortSignal.timeout(TIMEOUT_MS) });
    if (res.status !== 200) return ['local'];
    const body = (await res.json()) as { methods?: unknown };
    return Array.isArray(body.methods) ? body.methods.filter((m): m is string => typeof m === 'string') : ['local'];
  } catch {
    return ['local'];
  }
}
