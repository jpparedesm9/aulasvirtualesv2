import { notFound } from 'next/navigation';
import type { BackupJob, BackupPolicy, PageResponse } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { BackupsView } from './backups-view';

export default async function BackupsPage() {
  const { access } = await requireCapability('/admin/backups', 'backup:manage');
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  const [jobs, policy] = await Promise.all([
    serverApi<PageResponse<BackupJob>>('/api/tenant/backups?page=0&size=25', access),
    serverApi<BackupPolicy>('/api/tenant/backups/policy', access),
  ]);
  return <BackupsView initial={jobs} initialPolicy={policy} slug={tenant.slug} />;
}
