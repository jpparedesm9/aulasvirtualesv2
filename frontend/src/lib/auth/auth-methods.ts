import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';

const TIMEOUT_MS = 2000;

/**
 * Function: getAuthMethods
 *
 * Sign-in methods of the institution (`local`, `google`, `microsoft`), in screen order. Never cached: a change by the administrator
 * shows up on the next load. On any failure only `local` is returned: password access must not depend on the providers.
 * The query aborts after 2 s (`TIMEOUT_MS`).
 *
 * Parameters:
 *
 *    host - Normalized host of the institution.
 *
 * Returns:
 *
 *    List of methods; `['local']` on a status other than 200, invalid body, network error or timeout.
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
