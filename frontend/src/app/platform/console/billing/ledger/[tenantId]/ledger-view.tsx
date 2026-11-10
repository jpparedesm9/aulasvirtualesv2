'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { usePathname } from 'next/navigation';
import { Alert, Badge, Button, EmptyState, Link, Stat, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useNavigate } from '@/lib/nav/use-navigate';
import { qs } from '@/lib/platform-billing/query';
import { useTenantLedger } from '@/lib/platform-withdrawals/hooks';
import { LEDGER_PAGE_SIZE } from '@/lib/platform-withdrawals/keys';
import type { LedgerKind, TenantLedgerView } from '@/lib/platform-withdrawals/types';
import { BillingPager } from '../../billing-pager';

const KIND_TONE: Record<LedgerKind, 'success' | 'warning' | 'danger' | 'neutral' | 'info' | 'accent'> = {
  SALE: 'success', REFUND: 'warning', REVERSAL: 'danger', WITHDRAWAL: 'neutral', COMMISSION: 'info', PROCESSOR_FEE: 'info', SALE_COMMISSION: 'info', COMMISSION_REFUND: 'success', ADJUSTMENT: 'accent',
};

/**
 * Libro mayor de una institución (spec C §5): saldo y asientos de solo añadir. «Disponible desde» solo se muestra si es posterior al asiento.
 * Un fallo al releerlo muestra el error con reintento en lugar de datos viejos o de un «sin asientos» falso.
 */
export function LedgerView({ tenantId, initial, page = 0 }: { tenantId: string; initial: TenantLedgerView; page?: number }) {
  const t = useTranslations('platformWithdrawals');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const navigate = useNavigate();
  const pathname = usePathname();
  const query = useTenantLedger(tenantId, initial, page);
  const data = query.data;
  const usd = (cents: number) => formatUsd(cents, locale);

  if (query.isError) {
    const rateLimited = isApiError(query.error) && (query.error.status === 429 || query.error.code === 'RATE_LIMITED');
    return (
      <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => { void query.refetch(); }}>{tc('retry')}</Button>}>
        {rateLimited ? te('rateLimited') : t('ledgerLoadError')}
      </Alert>
    );
  }
  if (!data) {
    return (
      <div role="status" aria-busy="true" className="grid gap-4">
        <span className="sr-only">{tc('loading')}</span>
      </div>
    );
  }
  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-2xl">
        <Stat label={t('ledgerAvailable')} value={usd(data.availableCents)} tone={data.availableCents < 0 ? 'default' : 'success'} />
        <Stat label={t('ledgerPending')} value={usd(data.pendingCents)} />
      </div>
      {data.availableCents < 0 ? <Alert tone="warning">{t('ledgerNegative', { amount: usd(data.availableCents) })}</Alert> : null}
      {data.entries.length === 0 ? (
        // En la primera página «sin asientos»; en una posterior solo es el final de la lista y «Anterior» sigue disponible.
        page === 0 ? <EmptyState illustration="empty" title={t('ledgerEmpty')} /> : <EmptyState illustration="search" title={t('ledgerNoMore')} />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colDate')}</TableHead><TableHead>{t('colKind')}</TableHead><TableHead>{t('colAmount')}</TableHead>
              <TableHead>{t('colAvailableFrom')}</TableHead><TableHead>{t('colDetail')}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {data.entries.map((e) => (
              <TableRow key={e.id}>
                <TableCell>{f.dateTime(new Date(e.createdAt), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
                <TableCell><Badge tone={KIND_TONE[e.kind]}>{t(`kind${e.kind}`)}</Badge></TableCell>
                <TableCell className="tabular-nums">{usd(e.amountCents)}</TableCell>
                <TableCell>{new Date(e.availableAt) > new Date(e.createdAt) ? f.dateTime(new Date(e.availableAt), { dateStyle: 'medium' }) : '—'}</TableCell>
                <TableCell>
                  {e.withdrawalId
                    ? <Link href={`/console/billing/withdrawals/${e.withdrawalId}`} prefetch={false}>{t('viewWithdrawal')}</Link>
                    : (e.note ?? '—')}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      <BillingPager page={page} count={data.entries.length} size={LEDGER_PAGE_SIZE}
        onPageChange={(p) => navigate.replace(`${pathname}${qs({ page: p || undefined })}`)} />
    </div>
  );
}
