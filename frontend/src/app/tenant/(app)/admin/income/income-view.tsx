'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { MonthlyBars } from '@/components/app/monthly-bars';
import { Alert, Badge, Button, Card, CardDescription, CardHeader, CardTitle, Field, Pagination, Select, Skeleton, Stat, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, TableRowToggle } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import { useIncome, useMembers, useMembershipPayments } from '@/lib/membership/hooks';
import type { IncomeView as Income, MemberStatus } from '@/lib/membership/types';

const STATUSES: MemberStatus[] = ['ACTIVE', 'PAST_DUE', 'PENDING', 'CANCELLED', 'EXPIRED'];
const TONE: Record<MemberStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };
const SIZE = 20;

/**
 * Panel de ingresos (spec B §4.5, §5): saldo disponible y en retención, meses, miembros y pagos. La serie mensual es lo que recibe la institución
 * (bruto − reembolsos − tarifa del procesador − comisión) POR MES DE LA VENTA (un reembolso resta del mes del cobro que revierte), por eso lleva un texto visible que lo aclara. Importes en centavos enteros.
 */
export function IncomeView({ initial, locale }: { initial?: Income; locale: string }) {
  const t = useTranslations('admin.income');
  const tm = useTranslations('membership');
  const tc = useTranslations('common');
  const format = useFormatter();
  const income = useIncome(initial);
  const data = income.data;
  const [status, setStatus] = useState<MemberStatus | 'ALL'>('ALL');
  const [memberPage, setMemberPage] = useState(0);
  const [paymentPage, setPaymentPage] = useState(0);
  const members = useMembers({ page: memberPage, size: SIZE, status: status === 'ALL' ? null : status });
  const payments = useMembershipPayments({ page: paymentPage, size: SIZE });
  const money = (cents: number) => formatUsd(cents, locale);
  const date = (iso: string | null) => (iso ? format.dateTime(new Date(iso), { dateStyle: 'medium' }) : '—');
  const monthLabel = (key: string) => format.dateTime(new Date(`${key}-01T00:00:00Z`), { month: 'short', timeZone: 'UTC' });
  const loadingBlock = (rows: number) => (
    <div role="status" aria-busy="true" className="grid gap-4">
      <span className="sr-only">{tc('loading')}</span>
      {Array.from({ length: rows }, (_, i) => <Skeleton key={i} variant="rect" className="h-11" />)}
    </div>
  );
  const failedBlock = (refetch: () => unknown) => (
    <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => { void refetch(); }}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
  );
  const pager = { previous: tc('previous'), next: tc('next'), status: (from: number, to: number, total: number) => tc('paginationStatus', { from, to, total }) };
  return (
    <div className="grid gap-8">
      {income.isError ? failedBlock(income.refetch) : null}
      {!data && !income.isError ? loadingBlock(3) : null}
      {data ? (
        <>
          <div className="grid gap-6 sm:grid-cols-2 xl:grid-cols-4">
            <Stat label={t('available')} value={money(data.availableCents)} />
            <Stat label={t('pending')} value={money(data.pendingCents)} delta={t('holdDays', { days: data.holdDays })} />
            <Stat label={t('activeMembers')} value={data.activeMembers} />
            <Stat label={t('mrr')} value={money(data.mrrCents)} />
          </div>
          {data.availableCents < 0 ? <Alert tone="info">{t('negativeBalance')}</Alert> : null}
          <Card>
            <CardHeader><CardTitle>{t('monthsTitle')}</CardTitle><CardDescription>{t('monthsDescription')}</CardDescription></CardHeader>
            <MonthlyBars label={t('monthsTitle')} format={money} columns={{ month: t('colMonth'), value: t('colNet') }} caption={t('monthsCaption')}
              data={data.months.map((m) => ({ key: m.month, label: monthLabel(m.month), value: m.netCents }))} />
            {data.months.some((m) => m.grossCents !== 0 || m.refundsCents !== 0 || m.feesCents !== 0 || m.commissionCents !== 0) ? (
              <div className="mt-6"><Table stack>
                <caption className="sr-only">{t('monthsDetail')}</caption>
                <TableHeader><TableRow>
                  <TableHead>{t('colMonth')}</TableHead><TableHead>{t('colGross')}</TableHead><TableHead>{t('colRefunds')}</TableHead>
                  <TableHead>{t('colProcessorFee')}</TableHead><TableHead>{t('colCommission')}</TableHead><TableHead>{t('colNet')}</TableHead>
                </TableRow></TableHeader>
                <TableBody>
                  {data.months.filter((m) => m.grossCents !== 0 || m.refundsCents !== 0 || m.feesCents !== 0 || m.commissionCents !== 0).map((m) => (
                    <TableRow key={m.month}>
                      <TableCell primary>{monthLabel(m.month)}</TableCell>
                      <TableCell label={t('colGross')} className="tabular-nums">{money(m.grossCents)}</TableCell>
                      <TableCell label={t('colRefunds')} className="tabular-nums">{money(m.refundsCents)}</TableCell>
                      <TableCell label={t('colProcessorFee')} className="tabular-nums">{money(m.feesCents)}</TableCell>
                      <TableCell label={t('colCommission')} className="tabular-nums">{money(m.commissionCents)}</TableCell>
                      <TableCell label={t('colNet')} className="tabular-nums">{money(m.netCents)}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table></div>
            ) : null}
          </Card>
        </>
      ) : null}
      <Card>
        <CardHeader><CardTitle id="income-members">{t('membersTitle')}</CardTitle></CardHeader>
        <Field htmlFor="income-status" label={t('filterStatus')} className="mb-6 max-w-xs">
          <Select id="income-status" value={status} onValueChange={(v) => { setStatus(v as MemberStatus | 'ALL'); setMemberPage(0); }}
            options={[{ value: 'ALL', label: t('allStatuses') }, ...STATUSES.map((s) => ({ value: s, label: tm(`status.${s}`) }))]} />
        </Field>
        {members.isError ? failedBlock(members.refetch) : members.isPending ? loadingBlock(4) : (
          <>
            <Table stack aria-labelledby="income-members">
              <TableHeader><TableRow>
                <TableHead>{t('colMember')}</TableHead><TableHead>{t('colEmail')}</TableHead><TableHead>{t('colStatus')}</TableHead>
                <TableHead>{t('colSource')}</TableHead><TableHead>{t('colPrice')}</TableHead><TableHead>{t('colUntil')}</TableHead><TableHead>{t('colSince')}</TableHead><TableHead className="sm:hidden"><span className="sr-only">{tc('showMore')}</span></TableHead>
              </TableRow></TableHeader>
              <TableBody>
                {members.data.content.length === 0 ? <TableEmpty colSpan={8}>{t('noMembers')}</TableEmpty> : members.data.content.map((m) => (
                  <TableRow key={m.subscriptionId}>
                    <TableCell primary>{m.displayName ?? t('unknownMember')}</TableCell>
                    <TableCell label={t('colEmail')}>{m.email ?? '—'}</TableCell>
                    <TableCell label={t('colStatus')}><Badge tone={TONE[m.status]}>{tm(`status.${m.status}`)}</Badge></TableCell>
                    <TableCell detail label={t('colSource')}>{tm(`source.${m.source}`)}</TableCell>
                    <TableCell detail label={t('colPrice')}>{m.priceCents === 0 ? tm('join.free') : money(m.priceCents)}</TableCell>
                    <TableCell detail label={t('colUntil')}>{date(m.currentPeriodEnd)}{m.cancelAtPeriodEnd ? <span className="block text-xs text-fg-muted">{t('cancelling')}</span> : null}</TableCell>
                    <TableCell detail label={t('colSince')}>{date(m.createdAt)}</TableCell>
                    <TableRowToggle moreLabel={tc('showMore')} lessLabel={tc('showLess')} />
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </>
        )}
        {members.data && members.data.totalElements > SIZE ? <Pagination page={memberPage} size={SIZE} total={members.data.totalElements} onPageChange={setMemberPage} labels={pager} /> : null}
      </Card>
      <Card>
        <CardHeader><CardTitle id="income-payments">{t('paymentsTitle')}</CardTitle></CardHeader>
        {payments.isError ? failedBlock(payments.refetch) : payments.isPending ? loadingBlock(4) : (
          <>
            <Table stack aria-labelledby="income-payments">
              <TableHeader><TableRow>
                <TableHead>{t('colDate')}</TableHead><TableHead>{t('colMember')}</TableHead><TableHead>{t('colAmount')}</TableHead><TableHead>{t('colFee')}</TableHead><TableHead>{t('colCommission')}</TableHead>
                <TableHead>{t('colNet')}</TableHead><TableHead>{t('colStatus')}</TableHead><TableHead className="sm:hidden"><span className="sr-only">{tc('showMore')}</span></TableHead>
              </TableRow></TableHeader>
              <TableBody>
                {payments.data.content.length === 0 ? <TableEmpty colSpan={8}>{t('noPayments')}</TableEmpty> : payments.data.content.map((p) => (
                  <TableRow key={p.id}>
                    <TableCell primary>{date(p.paidAt)}</TableCell>
                    <TableCell label={t('colMember')}>{p.memberName ?? t('unknownMember')}</TableCell>
                    <TableCell label={t('colAmount')}>{money(p.amountCents)}</TableCell>
                    <TableCell detail label={t('colFee')} className="tabular-nums">{money(p.feeCents)}</TableCell>
                    <TableCell detail label={t('colCommission')} className="tabular-nums">{money(p.commissionCents)}</TableCell>
                    <TableCell detail label={t('colNet')} className="tabular-nums">{p.status === 'REFUNDED' ? '—' : money(p.netCents)}</TableCell>
                    <TableCell detail label={t('colStatus')}><Badge tone={p.status === 'COMPLETED' ? 'success' : 'neutral'}>{t(`payment${p.status}`)}</Badge></TableCell>
                    <TableRowToggle moreLabel={tc('showMore')} lessLabel={tc('showLess')} />
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </>
        )}
        {payments.data && payments.data.totalElements > SIZE ? <Pagination page={paymentPage} size={SIZE} total={payments.data.totalElements} onPageChange={setPaymentPage} labels={pager} /> : null}
      </Card>
    </div>
  );
}
