import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { HISTORY_SIZE } from '@/lib/withdrawals/keys';
import type { WithdrawalSummary, WithdrawalView } from '@/lib/withdrawals/types';
import { LazyWithdrawalsView } from './lazy-withdrawals-view';

export default async function WithdrawalsPage() {
  const t = await getTranslations('admin.withdrawals');
  const { data } = await requireCapability('/admin/withdrawals', 'withdrawal:manage', async (access) => {
    const [summary, history] = await Promise.all([
      serverApi<WithdrawalSummary>('/api/tenant/withdrawals/summary', access),
      serverApi<WithdrawalView[]>(`/api/tenant/withdrawals?page=0&size=${HISTORY_SIZE}`, access),
    ]);
    return { summary, history };
  });
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyWithdrawalsView initialSummary={data.summary} initialHistory={data.history} />
    </>
  );
}
