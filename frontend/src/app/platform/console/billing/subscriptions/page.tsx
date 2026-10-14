import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { TenantSubscriptionRow } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { PAGE_SIZE, pageOf, qs, SUBSCRIPTION_STATUS_FILTERS } from '@/lib/platform-billing/query';
import { SubscriptionsView } from './subscriptions-view';

export default async function BillingSubscriptionsPage({ searchParams }: { searchParams: Promise<{ status?: string; query?: string; page?: string }> }) {
  const t = await getTranslations('platformBilling');
  const sp = await searchParams;
  const status = SUBSCRIPTION_STATUS_FILTERS.find((s) => s === sp.status);
  const query = (sp.query ?? '').trim().slice(0, 100) || undefined;
  const page = pageOf(sp.page);
  const backend = qs({ status, query, page, size: PAGE_SIZE });
  const { data: rows } = await requireSession(`/console/billing/subscriptions${qs({ status, query, page: page || undefined })}`,
    (access) => serverApi<TenantSubscriptionRow[]>(`/api/platform/billing/subscriptions${backend}`, access));
  return (
    <>
      <PageHeader title={t('subsTitle')} description={t('subsDescription')} />
      <SubscriptionsView initial={rows} status={status ?? ''} query={query ?? ''} page={page} />
    </>
  );
}
