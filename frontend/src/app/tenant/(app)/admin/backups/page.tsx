import { notFound } from 'next/navigation';
import type { BackupJob, BackupPolicy, PageResponse } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { BackupsView } from './backups-view';

export default async function BackupsPage() {
  const { data: [jobs, policy] } = await requireCapability('/admin/backups', 'backup:manage', (access) => Promise.all([
    serverApi<PageResponse<BackupJob>>('/api/tenant/backups?page=0&size=25', access),
    serverApi<BackupPolicy>('/api/tenant/backups/policy', access),
  ]));
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  return <BackupsView initial={jobs} initialPolicy={policy} slug={tenant.slug} />;
}
