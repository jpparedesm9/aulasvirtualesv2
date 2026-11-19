import type { ReactNode } from 'react';
import { headers } from 'next/headers';
import { notFound } from 'next/navigation';
import { ZoneMessages } from '@/components/app/zone-messages';
import { isVerificationPath } from '@/lib/certificates/code';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';

/**
 * Puerta del tenant: un host sin institución activa es 404. La verificación pública de certificados queda fuera (spec frente C §10):
 * funciona con la institución suspendida, y sus páginas toman la marca de la verificación o una neutra.
 */
export default async function TenantLayout({ children }: { children: ReactNode }) {
  if (isVerificationPath((await headers()).get('x-pathname') ?? '')) return <ZoneMessages zone="tenant">{children}</ZoneMessages>;
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  return <ZoneMessages zone="tenant">{children}</ZoneMessages>;
}
