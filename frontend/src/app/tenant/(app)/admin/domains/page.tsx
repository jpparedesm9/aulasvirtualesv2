import type { DomainView } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { DomainsView } from './domains-view';

export default async function DomainsPage() {
  const { access } = await requireCapability('/admin/domains', 'tenant:domains:manage');
  const domains = await serverApi<DomainView[]>('/api/tenant/domains', access);
  return <DomainsView initial={domains} />;
}
