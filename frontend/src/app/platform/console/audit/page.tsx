import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { AuditEntry } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { AuditTable } from './audit-table';

export default async function AuditPage() {
  const t = await getTranslations('platformAudit');
  const { access } = await requireSession('/console/audit');
  const entries = await serverApi<AuditEntry[]>('/api/platform/audit?limit=100', access);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <AuditTable entries={entries} />
    </>
  );
}
