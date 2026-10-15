import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import type { PlatformWithdrawalDetail } from '@/lib/platform-withdrawals/types';
import { LazyWithdrawalDetail } from './lazy-withdrawal-detail';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** Cada carga de esta página descifra el destino y queda en la auditoría (`withdrawal.destination.read`). */
export default async function WithdrawalDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  if (!UUID.test(id)) notFound();
  const t = await getTranslations('platformWithdrawals');
  const { data } = await requireSession(`/console/billing/withdrawals/${id}`,
    (access) => serverApiOrNull<PlatformWithdrawalDetail>(`/api/platform/withdrawals/${id}`, access));
  if (!data) notFound();
  return (
    <>
      <PageHeader title={t('detailTitle')} description={t('detailDescription')} />
      <LazyWithdrawalDetail id={id} initial={data} />
    </>
  );
}
