'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { usePathname } from 'next/navigation';
import { Badge, EmptyState, Field, Link, Select, Stat, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import { useNavigate } from '@/lib/nav/use-navigate';
import { PAGE_SIZE, qs } from '@/lib/platform-billing/query';
import { useWithdrawalCounts, useWithdrawalQueue } from '@/lib/platform-withdrawals/hooks';
import type { PlatformWithdrawalRow, WithdrawalCounts } from '@/lib/platform-withdrawals/types';
import { WITHDRAWAL_STATUSES, WITHDRAWAL_STATUS_TONE, type WithdrawalStatus } from '@/lib/withdrawals/types';
import { BillingPager } from '../billing-pager';

export type QueueFilter = WithdrawalStatus | 'ALL';

export interface WithdrawalsQueueProps { initialRows: PlatformWithdrawalRow[]; initialCounts: WithdrawalCounts; status: QueueFilter; page: number }

/** Cola del portal (spec C §6). Las abiertas salen de la más antigua a la más nueva; la lista nunca trae el destino. */
export function WithdrawalsQueue({ initialRows, initialCounts, status, page }: WithdrawalsQueueProps) {
  const t = useTranslations('platformWithdrawals');
  const f = useFormatter();
  const locale = useLocale();
  const navigate = useNavigate();
  const pathname = usePathname();
  const { data: rows = initialRows } = useWithdrawalQueue({ status: status === 'ALL' ? undefined : status, page, size: PAGE_SIZE }, initialRows);
  const { data: counts = initialCounts } = useWithdrawalCounts(initialCounts);
  const usd = (cents: number) => formatUsd(cents, locale);
  const go = (next: Partial<{ status: QueueFilter; page: number }>) => {
    const n = { status, page: 0, ...next };
    navigate.replace(`${pathname}${qs({ status: n.status === 'REQUESTED' ? undefined : n.status, page: n.page || undefined })}`);
  };

  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-2xl">
        <Stat label={t('countRequested')} value={f.number(counts.requested)} />
        <Stat label={t('countApproved')} value={f.number(counts.approved)} />
      </div>
      <Field htmlFor="wq-status" label={t('filterStatus')} className="max-w-xs">
        <Select id="wq-status" value={status} onValueChange={(v) => go({ status: v as QueueFilter })}
          options={[...WITHDRAWAL_STATUSES.map((s) => ({ value: s, label: t(`status${s}`) })), { value: 'ALL', label: t('statusALL') }]} />
      </Field>
      {rows.length === 0 ? <EmptyState illustration={status === 'REQUESTED' ? 'empty' : 'search'} title={t('empty')} /> : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colRequested')}</TableHead><TableHead>{t('colTenant')}</TableHead><TableHead>{t('colGross')}</TableHead>
              <TableHead>{t('colNet')}</TableHead><TableHead>{t('colDestination')}</TableHead><TableHead>{t('colStatus')}</TableHead>
              <TableHead>{t('colBalance')}</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {rows.map((w) => (
              <TableRow key={w.id}>
                <TableCell>{f.dateTime(new Date(w.requestedAt), { dateStyle: 'medium', timeStyle: 'short' })}</TableCell>
                <TableCell>
                  {/* Sin prefetch: abrir el detalle descifra el destino y deja una entrada de auditoría */}
                  <Link href={`/console/billing/withdrawals/${w.id}`} prefetch={false}>{w.tenantName ?? w.tenantSlug ?? w.tenantId}</Link>
                  <span className="block font-mono text-xs text-fg-muted">{w.tenantSlug}</span>
                </TableCell>
                <TableCell className="tabular-nums">{usd(w.grossCents)}</TableCell>
                <TableCell className="tabular-nums">{usd(w.netCents)}</TableCell>
                <TableCell className="font-mono text-xs">{t(`method${w.method}`)} · {w.destinationHint}</TableCell>
                <TableCell><Badge tone={WITHDRAWAL_STATUS_TONE[w.status]} dot>{t(`status${w.status}`)}</Badge></TableCell>
                <TableCell className="tabular-nums">
                  {usd(w.tenantAvailableCents)}
                  {w.tenantAvailableCents < 0 ? <Badge tone="danger" size="sm" className="ml-2">{t('negative')}</Badge> : null}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      <BillingPager page={page} count={rows.length} size={PAGE_SIZE} onPageChange={(p) => go({ page: p })} />
    </div>
  );
}
