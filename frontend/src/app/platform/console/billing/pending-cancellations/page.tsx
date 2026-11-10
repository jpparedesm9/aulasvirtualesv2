import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import type { PendingCancellation } from '@/lib/platform-billing/pending-cancellations';
import { PendingCancellationsView } from './pending-cancellations-view';

export default async function PendingCancellationsPage() {
  const t = await getTranslations('platformPendingCancellations');
  const { data: rows } = await requireSession('/console/billing/pending-cancellations',
    (access) => serverApi<PendingCancellation[]>('/api/platform/billing/pending-cancellations', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <PendingCancellationsView rows={rows} />
    </>
  );
}
