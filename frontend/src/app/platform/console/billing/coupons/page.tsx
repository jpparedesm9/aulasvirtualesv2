import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BillingPlanView, CouponView } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyCouponsView } from './lazy-coupons-view';

export default async function BillingCouponsPage() {
  const t = await getTranslations('platformBilling');
  const { data: [coupons, plans] } = await requireSession('/console/billing/coupons', (access) => Promise.all([
    serverApi<CouponView[]>('/api/platform/billing/coupons', access),
    serverApi<BillingPlanView[]>('/api/platform/billing/plans', access),
  ]));
  return (
    <>
      <PageHeader title={t('couponsPageTitle')} description={t('couponsPageDescription')} />
      <LazyCouponsView initialCoupons={coupons} plans={plans} />
    </>
  );
}
