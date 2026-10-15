import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { pageOf, qs } from '@/lib/platform-billing/query';
import { LEDGER_PAGE_SIZE } from '@/lib/platform-withdrawals/keys';
import type { TenantLedgerView } from '@/lib/platform-withdrawals/types';
import { LedgerView } from './ledger-view';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export default async function TenantLedgerPage({ params, searchParams }: { params: Promise<{ tenantId: string }>; searchParams: Promise<{ page?: string }> }) {
  const { tenantId } = await params;
  const page = pageOf((await searchParams).page);
  if (!UUID.test(tenantId)) notFound();
  const t = await getTranslations('platformWithdrawals');
  const { data } = await requireSession(`/console/billing/ledger/${tenantId}${qs({ page: page || undefined })}`,
    (access) => serverApiOrNull<TenantLedgerView>(`/api/platform/ledger/${tenantId}${qs({ page: page || undefined, size: LEDGER_PAGE_SIZE })}`, access));
  if (!data) notFound();
  return (
    <>
      <PageHeader title={t('ledgerTitle', { tenant: data.name })} description={t('ledgerDescription')} />
      <LedgerView tenantId={tenantId} initial={data} page={page} />
    </>
  );
}
