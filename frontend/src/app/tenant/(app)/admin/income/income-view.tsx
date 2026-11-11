'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useMemo, useState } from 'react';
import { MonthlyBars } from '@/components/app/monthly-bars';
import { Alert, Badge, Button, Card, CardDescription, CardHeader, CardTitle, Field, Pagination, Select, Skeleton, Stat, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, TableRowToggle } from '@/components/ui';
import { formatUsd } from '@/lib/billing/money';
import { useIncome, useMembers, useMembershipPayments } from '@/lib/membership/hooks';
import type { IncomeView as Income, MemberRow, MemberStatus } from '@/lib/membership/types';
import { CancelMemberDialog } from './cancel-member-dialog';

const STATUSES: MemberStatus[] = ['ACTIVE', 'PAST_DUE', 'PENDING', 'CANCELLED', 'EXPIRED'];
const TONE: Record<MemberStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };
const SIZE = 20;
const REASON_CODES = ['PRICE', 'NOT_USING', 'CONTENT', 'TECHNICAL', 'OTHER'] as const;
const THIRTY_DAYS = 30 * 86_400_000;

type RowState = 'cancelPending' | 'pastDue' | 'endsOn' | 'status';
/** Estado de la fila, por precedencia: baja pendiente de confirmar › pago fallido › cancelada, termina el {fecha} › el estado de la suscripción (activa…). */
function rowState(m: MemberRow, now: number): RowState {
  if (m.cancelPending) return 'cancelPending';
  if (m.status === 'PAST_DUE') return 'pastDue';
  if ((m.cancelAtPeriodEnd || m.status === 'CANCELLED') && m.currentPeriodEnd !== null && new Date(m.currentPeriodEnd).getTime() > now) return 'endsOn';
  return 'status';
}
const cancelRequested = (m: MemberRow) => m.cancelAtPeriodEnd || m.cancelRequestedAt !== null || m.cancelPending;
/** Quien mantiene una cancelada aparece en dos filas (la cancelada y su sucesora): se reconoce la sucesora como la más reciente sin baja pedida de un miembro que tiene otra con baja. */
function successorIds(rows: MemberRow[]): Set<string> {
  const ids = new Set<string>();
  for (const m of rows) {
    if (cancelRequested(m) || m.status === 'EXPIRED' || m.status === 'CANCELLED') continue;
    const older = rows.some((o) => o.userId === m.userId && o.subscriptionId !== m.subscriptionId && cancelRequested(o) && o.createdAt < m.createdAt);
    if (older) ids.add(m.subscriptionId);
  }
  return ids;
}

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
  const [now] = useState(() => Date.now());   // referencia de «hoy» para los 30 días y «termina el»
  const [cancelling, setCancelling] = useState<MemberRow | null>(null);
  const members = useMembers({ page: memberPage, size: SIZE, status: status === 'ALL' ? null : status });
  const payments = useMembershipPayments({ page: paymentPage, size: SIZE });
  const rows = members.data?.content;
  const successors = useMemo(() => successorIds(rows ?? []), [rows]);
  /** Motivos de baja de los últimos 30 días, contados con los miembros de la lista cargada. */
  const reasons = useMemo(() => {
    const since = now - THIRTY_DAYS;
    const counts = new Map<string, number>();
    for (const m of rows ?? []) {
      if (m.cancelReasonCode && m.cancelRequestedAt && new Date(m.cancelRequestedAt).getTime() >= since) counts.set(m.cancelReasonCode, (counts.get(m.cancelReasonCode) ?? 0) + 1);
    }
    return REASON_CODES.filter((c) => counts.has(c)).map((c) => ({ code: c, count: counts.get(c)! }));
  }, [rows, now]);
  const reasonLabel = (code: string) => ((REASON_CODES as readonly string[]).includes(code) ? tm(`me.reasons.${code}`) : code);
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
        {reasons.length > 0 ? (
          <div className="mb-6">
            <h3 id="income-reasons" className="text-sm font-medium text-fg-default">{t('reasonsTitle')}</h3>
            <p className="mb-3 text-xs text-fg-muted">{t('reasonsScope')}</p>
            <ul aria-labelledby="income-reasons" className="flex flex-wrap gap-3 text-sm text-fg-muted">
              {reasons.map((r) => <li key={r.code}>{`${reasonLabel(r.code)}: ${r.count}`}</li>)}
            </ul>
          </div>
        ) : null}
        {members.isError ? failedBlock(members.refetch) : members.isPending ? loadingBlock(4) : (
          <>
            <Table stack aria-labelledby="income-members">
              <TableHeader><TableRow>
                <TableHead>{t('colMember')}</TableHead><TableHead>{t('colEmail')}</TableHead><TableHead>{t('colStatus')}</TableHead>
                <TableHead>{t('colSource')}</TableHead><TableHead>{t('colPrice')}</TableHead><TableHead>{t('colUntil')}</TableHead><TableHead>{t('colSince')}</TableHead>
                <TableHead>{t('colCancellation')}</TableHead><TableHead><span className="sr-only">{tc('actions')}</span></TableHead><TableHead className="sm:hidden"><span className="sr-only">{tc('showMore')}</span></TableHead>
              </TableRow></TableHeader>
              <TableBody>
                {members.data.content.length === 0 ? <TableEmpty colSpan={10}>{t('noMembers')}</TableEmpty> : members.data.content.map((m) => {
                  const state = rowState(m, now);
                  const name = m.displayName ?? t('unknownMember');
                  return (
                    <TableRow key={m.subscriptionId}>
                      <TableCell primary>{name}{successors.has(m.subscriptionId) ? <span className="block text-xs font-normal text-fg-muted">{t('successorNote')}</span> : null}</TableCell>
                      <TableCell label={t('colEmail')}>{m.email ?? '—'}</TableCell>
                      <TableCell label={t('colStatus')}>
                        <Badge tone={state === 'status' ? TONE[m.status] : state === 'endsOn' ? 'neutral' : 'warning'}>
                          {state === 'endsOn' ? t('state.endsOn', { date: date(m.currentPeriodEnd) }) : state === 'status' ? tm(`status.${m.status}`) : t(`state.${state}`)}
                        </Badge>
                      </TableCell>
                      <TableCell detail label={t('colSource')}>{tm(`source.${m.source}`)}</TableCell>
                      <TableCell detail label={t('colPrice')}>{m.priceCents === 0 ? tm('join.free') : money(m.priceCents)}</TableCell>
                      <TableCell detail label={t('colUntil')}>{date(m.currentPeriodEnd)}</TableCell>
                      <TableCell detail label={t('colSince')}>{date(m.createdAt)}</TableCell>
                      <TableCell detail label={t('colCancellation')}>
                        {m.cancelOrigin ? <span className="block">{t(`origin.${m.cancelOrigin}`)}</span> : null}
                        {m.cancelReasonCode ? <span className="block text-xs text-fg-muted">{reasonLabel(m.cancelReasonCode)}</span> : null}
                        {m.cancelReasonText ? <span className="block max-w-56 break-words text-xs text-fg-muted">{m.cancelReasonText}</span> : null}
                        {!m.cancelOrigin && !m.cancelReasonCode && !m.cancelReasonText ? '—' : null}
                      </TableCell>
                      <TableCell>
                        {!cancelRequested(m) && (m.status === 'ACTIVE' || m.status === 'PAST_DUE') ? (
                          <Button variant="secondary" size="sm" aria-label={t('cancelFor', { name })} onClick={() => setCancelling(m)}>{t('cancelAction')}</Button>
                        ) : null}
                      </TableCell>
                      <TableRowToggle moreLabel={tc('showMore')} lessLabel={tc('showLess')} />
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </>
        )}
        {members.data && members.data.totalElements > SIZE ? <Pagination page={memberPage} size={SIZE} total={members.data.totalElements} onPageChange={setMemberPage} labels={pager} /> : null}
      </Card>
      {cancelling ? <CancelMemberDialog open userId={cancelling.userId} name={cancelling.displayName ?? t('unknownMember')} onOpenChange={(o) => { if (!o) setCancelling(null); }} /> : null}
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
