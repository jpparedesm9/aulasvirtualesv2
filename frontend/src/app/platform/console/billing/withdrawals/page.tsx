import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import { PAGE_SIZE, pageOf, qs } from '@/lib/platform-billing/query';
import type { PlatformWithdrawalRow, WithdrawalCounts } from '@/lib/platform-withdrawals/types';
import { WITHDRAWAL_STATUSES, type WithdrawalStatus } from '@/lib/withdrawals/types';
import { WithdrawalsQueue, type QueueFilter } from './withdrawals-queue';

/** Sin `?status` la cola muestra las solicitadas (lo que hay que revisar); `?status=ALL`, todas. */
export default async function WithdrawalsQueuePage({ searchParams }: { searchParams: Promise<{ status?: string; page?: string }> }) {
  const t = await getTranslations('platformWithdrawals');
  const sp = await searchParams;
  const filter: QueueFilter = sp.status === 'ALL' ? 'ALL'
    : (WITHDRAWAL_STATUSES as readonly string[]).includes(sp.status ?? '') ? (sp.status as WithdrawalStatus) : 'REQUESTED';
  const page = pageOf(sp.page);
  const next = `/console/billing/withdrawals${qs({ status: filter === 'REQUESTED' ? undefined : filter, page: page || undefined })}`;
  const { data: [rows, counts] } = await requireSession(next, (access) => Promise.all([
    serverApi<PlatformWithdrawalRow[]>(`/api/platform/withdrawals${qs({ status: filter === 'ALL' ? undefined : filter, page, size: PAGE_SIZE })}`, access),
    serverApi<WithdrawalCounts>('/api/platform/withdrawals/counts', access),
  ]));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <WithdrawalsQueue initialRows={rows} initialCounts={counts} status={filter} page={page} />
    </>
  );
}
