import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import type { PagoPluxInbox } from '@/lib/platform-pagoplux/types';
import { LazyInboxView } from './lazy-inbox-view';

export default async function PagoPluxInboxPage() {
  const t = await getTranslations('platformPagoPluxInbox');
  const { data: inbox } = await requireSession('/console/billing/pagoplux', (access) => serverApi<PagoPluxInbox>('/api/platform/pagoplux/inbox', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyInboxView initial={inbox} />
    </>
  );
}
