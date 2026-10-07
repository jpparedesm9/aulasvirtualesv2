import 'server-only';
import { headers } from 'next/headers';

export interface TenantRequest { host: string; kind: 'platform' | 'tenant'; nonce: string }

/** Cabeceras fijadas por src/proxy.ts. Solo en Server Components / route handlers. */
export async function tenantRequest(): Promise<TenantRequest> {
  const h = await headers();
  return {
    host: h.get('x-tenant-host') ?? '',
    kind: (h.get('x-tenant-kind') as 'platform' | 'tenant' | null) ?? 'platform',
    nonce: h.get('x-nonce') ?? '',
  };
}
