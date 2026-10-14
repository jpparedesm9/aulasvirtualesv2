import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BillingPlanView, BillingSettingsView } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyPlansView } from './lazy-plans-view';

export default async function BillingPlansPage() {
  const t = await getTranslations('platformBilling');
  const { data: [plans, settings] } = await requireSession('/console/billing/plans', (access) => Promise.all([
    serverApi<BillingPlanView[]>('/api/platform/billing/plans', access),
    serverApi<BillingSettingsView>('/api/platform/billing/settings', access),
  ]));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyPlansView initialPlans={plans} initialSettings={settings} />
    </>
  );
}
