import 'server-only';
import { headers } from 'next/headers';

/**
 * Interface: TenantRequest
 *
 * Institution context of the current request, as set by the proxy: normalized `host`, `kind` (`platform` or `tenant`) and the CSP
 * `nonce`.
 */
export interface TenantRequest { host: string; kind: 'platform' | 'tenant'; nonce: string }

/**
 * Function: tenantRequest
 *
 * Headers set by src/proxy.ts (`x-tenant-host`, `x-tenant-kind`, `x-nonce`). Only in Server Components / route handlers.
 *
 * Returns:
 *
 *    <TenantRequest>; if a header is missing, `host` and `nonce` are `''` and `kind` is `platform`.
 */
export async function tenantRequest(): Promise<TenantRequest> {
  const h = await headers();
  return {
    host: h.get('x-tenant-host') ?? '',
    kind: (h.get('x-tenant-kind') as 'platform' | 'tenant' | null) ?? 'platform',
    nonce: h.get('x-nonce') ?? '',
  };
}
