import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { IncomeView } from '@/lib/membership/types';
import { LazyIncomeView } from './lazy-income-view';

export default async function IncomePage() {
  const { data } = await requireCapability('/admin/income', 'membership:manage', (access) => serverApi<IncomeView>('/api/tenant/membership/income', access));
  const t = await getTranslations('admin.income');
  const locale = await getLocale();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyIncomeView initial={data} locale={locale} />
    </>
  );
}
