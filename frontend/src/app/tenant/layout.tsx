import type { ReactNode } from 'react';
import { notFound } from 'next/navigation';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';

export default async function TenantLayout({ children }: { children: ReactNode }) {
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  return <>{children}</>;
}
