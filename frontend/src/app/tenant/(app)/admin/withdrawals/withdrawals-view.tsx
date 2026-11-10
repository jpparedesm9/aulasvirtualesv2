'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, Card, CardContent, CardDescription, CardHeader, EmptyState, KeyValue, Pagination, Skeleton, Stat,
  Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useCancelWithdrawal, useWithdrawalHistory, useWithdrawalSummary } from '@/lib/withdrawals/hooks';
import { HISTORY_SIZE } from '@/lib/withdrawals/keys';
import { WITHDRAWAL_STATUS_TONE, type WithdrawalSummary, type WithdrawalView } from '@/lib/withdrawals/types';
import { RequestForm } from './request-form';

export interface WithdrawalsViewProps { initialSummary: WithdrawalSummary; initialHistory: WithdrawalView[] }

/**
 * «Retiros» (spec C §6): saldo, aviso de 24 h, formulario o solicitud abierta e historial. Del destino solo se ve la pista.
 * El texto de «sin retiros» solo sale de una página que cargó bien y vino vacía; un fallo de carga muestra el error con reintento.
 */
export function WithdrawalsView({ initialSummary, initialHistory }: WithdrawalsViewProps) {
  const t = useTranslations('admin.withdrawals');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const [page, setPage] = useState(0);
  const [confirming, setConfirming] = useState(false);
  const summaryQuery = useWithdrawalSummary(initialSummary);
  const summary = summaryQuery.data ?? initialSummary;
  const historyQuery = useWithdrawalHistory(page, page === 0 ? initialHistory : undefined);
  const history = historyQuery.data;
  const cancel = useCancelWithdrawal();
  const usd = (cents: number) => formatUsd(cents, locale);
  const day = (iso: string | null) => (iso ? f.dateTime(new Date(iso), { dateStyle: 'medium' }) : '—');
  const open = summary.open;
  const negative = summary.availableCents < 0;
  // Los retiros nuevos no llevan comisión: la columna solo aparece si alguna fila antigua la tuvo.
  const showCommission = (history ?? []).some((w) => w.commissionCents > 0);
  const canRequest = !open && summary.availableCents >= summary.minCents;
  const hasMore = (history?.length ?? 0) >= HISTORY_SIZE;
  const retry = (refetch: () => unknown) => (
    <Button variant="secondary" size="sm" onClick={() => { void refetch(); }}>{tc('retry')}</Button>
  );

  const confirmCancel = async () => {
    if (!open) return;
    await cancel.mutateAsync(open.id);
    toast({ title: t('cancelled'), tone: 'success' });
    setConfirming(false);
  };
  const onCancelError = (e: unknown) => {
    setConfirming(false);
    const conflict = isApiError(e) && e.status === 409;
    toast({ title: conflict ? t('errCannotCancel') : te('generic'), tone: 'danger' });
    if (conflict) void summaryQuery.refetch();   // la solicitud cambió de estado: la pantalla debe reflejarlo
  };

  return (
    <div className="grid gap-7">
      {summaryQuery.isError ? <Alert tone="danger" action={retry(summaryQuery.refetch)}>{t('loadError')}</Alert> : null}
      <div className="grid gap-6 sm:grid-cols-2">
        <Stat label={t('available')} value={usd(summary.availableCents)} tone={negative ? 'default' : 'success'} />
        <Stat label={t('pending')} value={usd(summary.pendingCents)} delta={t('pendingHelp')} />
      </div>
      <Alert tone="info">{t('processingNotice', { hours: summary.processingHours })}</Alert>

      {open ? (
        <Card>
          <CardHeader>
            <h2 className="text-lg font-semibold tracking-tight text-fg-primary">{t('openTitle')}</h2>
            <CardDescription>{open.status === 'REQUESTED' ? t('openBodyREQUESTED') : t('openBodyAPPROVED')}</CardDescription>
          </CardHeader>
          <CardContent className="grid gap-6">
            <KeyValue columns={2} items={[
              { label: t('colStatus'), value: <Badge tone={WITHDRAWAL_STATUS_TONE[open.status]} dot>{t(`status${open.status}`)}</Badge> },
              { label: t('colRequested'), value: day(open.requestedAt) },
              { label: t('colGross'), value: usd(open.grossCents) },
              { label: t('colNet'), value: open.commissionCents > 0 ? t('netWithFee', { net: usd(open.netCents), pct: open.commissionPct }) : usd(open.netCents) },
              { label: t('colDestination'), value: <span className="font-mono">{t(`method${open.method}`)} · {open.destinationHint}</span> },
            ]} />
            {open.status === 'REQUESTED' ? <div><Button variant="secondary" onClick={() => setConfirming(true)}>{t('cancelRequest')}</Button></div> : null}
          </CardContent>
        </Card>
      ) : canRequest ? (
        <RequestForm summary={summary} />
      ) : (
        <Alert tone="info">
          {negative ? t('negativeBalance', { amount: usd(summary.availableCents) }) : t('belowMinimum', { min: usd(summary.minCents) })}
        </Alert>
      )}

      <section aria-labelledby="wd-history" className="grid gap-5">
        <h2 id="wd-history" className="text-lg font-semibold tracking-tight text-fg-primary">{t('historyTitle')}</h2>
        {historyQuery.isError ? (
          <Alert tone="danger" action={retry(historyQuery.refetch)}>{t('historyLoadError')}</Alert>
        ) : !history ? (
          <div role="status" aria-busy="true" className="grid gap-4">
            <span className="sr-only">{tc('loading')}</span>
            {Array.from({ length: 3 }, (_, i) => <Skeleton key={i} variant="rect" className="h-11" />)}
          </div>
        ) : history.length === 0 && page === 0 ? <EmptyState illustration="empty" title={t('historyEmpty')} /> : (
          <Table stack aria-labelledby="wd-history">
            <TableHeader>
              <TableRow>
                <TableHead>{t('colRequested')}</TableHead><TableHead>{t('colGross')}</TableHead>{showCommission ? <TableHead>{t('colCommission')}</TableHead> : null}
                <TableHead>{t('colNet')}</TableHead><TableHead>{t('colDestination')}</TableHead><TableHead>{t('colStatus')}</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {history.length === 0 ? <TableEmpty colSpan={showCommission ? 6 : 5}>{t('historyNoMore')}</TableEmpty> : history.map((w) => (
                <TableRow key={w.id}>
                  <TableCell primary>{day(w.requestedAt)}</TableCell>
                  <TableCell label={t('colGross')} className="tabular-nums">{usd(w.grossCents)}</TableCell>
                  {showCommission ? <TableCell label={t('colCommission')} className="tabular-nums">{usd(w.commissionCents)} <span className="text-xs text-fg-muted">({w.commissionPct} %)</span></TableCell> : null}
                  <TableCell label={t('colNet')} className="tabular-nums">{usd(w.netCents)}</TableCell>
                  <TableCell label={t('colDestination')} className="font-mono text-xs">{t(`method${w.method}`)} · {w.destinationHint}</TableCell>
                  <TableCell label={t('colStatus')}>
                    <Badge tone={WITHDRAWAL_STATUS_TONE[w.status]} dot>{t(`status${w.status}`)}</Badge>
                    {w.status === 'PAID' && w.paidReference ? <span className="block text-xs text-fg-muted">{t('paidRef', { ref: w.paidReference, date: day(w.paidAt) })}</span> : null}
                    {w.status === 'REJECTED' && w.rejectReason ? <span className="block text-xs text-fg-muted">{t('rejectedBecause', { reason: w.rejectReason })}</span> : null}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
        {history && (page > 0 || hasMore) ? (
          <Pagination page={page} size={HISTORY_SIZE} total={page * HISTORY_SIZE + history.length + (hasMore ? 1 : 0)} onPageChange={setPage}
            labels={{ previous: tc('previous'), next: tc('next'), navigation: tc('pagination'),
              status: () => t('pageRange', { from: page * HISTORY_SIZE + 1, to: page * HISTORY_SIZE + history.length }) }} />
        ) : null}
      </section>

      <AlertDialog open={confirming} onOpenChange={setConfirming}>
        {open ? (
          <AlertDialogContent title={t('cancelTitle')} description={t('cancelBody', { amount: usd(open.grossCents) })}
            confirmLabel={t('cancelRequest')} cancelLabel={tc('cancel')} onConfirm={confirmCancel} onError={onCancelError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
