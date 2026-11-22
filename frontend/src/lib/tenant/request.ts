import 'server-only';
import { headers } from 'next/headers';

/**
 * Interface: TenantRequest
 *
 * Contexto de institución de la petición actual, tal como lo fijó el proxy: `host` normalizado, `kind` (`platform` o `tenant`) y el
 * `nonce` de la CSP.
 */
export interface TenantRequest { host: string; kind: 'platform' | 'tenant'; nonce: string }

/**
 * Function: tenantRequest
 *
 * Cabeceras fijadas por src/proxy.ts (`x-tenant-host`, `x-tenant-kind`, `x-nonce`). Solo en Server Components / route handlers.
 *
 * Returns:
 *
 *    <TenantRequest>; si falta una cabecera, `host` y `nonce` son `''` y `kind` es `platform`.
 */
export async function tenantRequest(): Promise<TenantRequest> {
  const h = await headers();
  return {
    host: h.get('x-tenant-host') ?? '',
    kind: (h.get('x-tenant-kind') as 'platform' | 'tenant' | null) ?? 'platform',
    nonce: h.get('x-nonce') ?? '',
  };
}
