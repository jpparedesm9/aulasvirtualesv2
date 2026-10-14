'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { usePathname } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import {
  AlertDialog, AlertDialogContent, Badge, Button, EmptyState, Field, Input, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import type { PaymentRow } from '@/lib/api/types';
import { formatUsd } from '@/lib/billing/money';
import { useNavigate } from '@/lib/nav/use-navigate';
import { dateToIso } from '@/lib/platform-billing/format';
import { useMarkRefunded, usePayments } from '@/lib/platform-billing/hooks';
import { PAGE_SIZE, qs } from '@/lib/platform-billing/query';
import { BillingPager } from '../billing-pager';

const SEARCH_DELAY_MS = 350;

export interface PaymentsViewProps {
  initial: PaymentRow[];
  /** Filtros ya validados por la página (`YYYY-MM-DD`, identificador de institución y su id resuelto). */
  from: string; to: string; tenant: string; tenantId: string;
  /** Hay un identificador pero no corresponde a ninguna institución activa: no se pide nada. */
  tenantUnresolved: boolean;
  page: number;
}

/** Pagos de todas las instituciones, con filtros en la URL y el marcado manual de reembolsos (spec §6.6). */
export function PaymentsView({ initial, from, to, tenant, tenantId, tenantUnresolved, page }: PaymentsViewProps) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const navigate = useNavigate();
  const pathname = usePathname();
  const [text, setText] = useState(tenant);
  const [target, setTarget] = useState<PaymentRow | null>(null);
  const params = { from: dateToIso(from), to: dateToIso(to, true), tenantId: tenantId || undefined, page, size: PAGE_SIZE };
  const { data: rows = initial } = usePayments(params, initial, !tenantUnresolved);
  const refund = useMarkRefunded();

  const go = (next: Partial<{ from: string; to: string; tenant: string; page: number }>) => {
    const n = { from, to, tenant, page: 0, ...next };
    navigate.replace(`${pathname}${qs({ from: n.from, to: n.to, tenant: n.tenant, page: n.page || undefined })}`);
  };
  // El identificador espera a que se deje de escribir antes de reescribir la URL.
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  useEffect(() => () => clearTimeout(timer.current), []);
  const onTenant = (value: string) => {
    setText(value);
    clearTimeout(timer.current);
    timer.current = setTimeout(() => go({ tenant: value.trim().toLowerCase(), page: 0 }), SEARCH_DELAY_MS);
  };

  const confirmRefund = async () => {
    if (!target) return;
    await refund.mutateAsync(target.id);
    toast({ title: t('refunded'), tone: 'success' });
    setTarget(null);
  };
  const onRefundError = (e: unknown) => {
    // 409: otra persona ya lo marcó; se cierra y la lista (invalidada) se corrige sola.
    if (isApiError(e) && e.status === 409) {
      setTarget(null);
      toast({ title: t('errRefundDone'), tone: 'danger' });
      return;
    }
    toast({ title: te('generic'), tone: 'danger' });
  };

  const filtered = Boolean(from || to || tenant);
  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-3 lg:max-w-3xl">
        <Field htmlFor="pay-from" label={t('filterFrom')}>
          <Input id="pay-from" type="date" value={from} max={to || undefined} onChange={(e) => go({ from: e.target.value, page: 0 })} />
        </Field>
        <Field htmlFor="pay-to" label={t('filterTo')}>
          <Input id="pay-to" type="date" value={to} min={from || undefined} onChange={(e) => go({ to: e.target.value, page: 0 })} />
        </Field>
        <Field htmlFor="pay-tenant" label={t('filterTenant')} help={t('filterTenantHelp')}>
          <Input id="pay-tenant" autoComplete="off" autoCapitalize="none" spellCheck={false} className="font-mono" value={text} onChange={(e) => onTenant(e.target.value)} />
        </Field>
      </div>

      {tenantUnresolved ? (
        <EmptyState illustration="search" title={t('tenantNotFoundTitle')} description={t('tenantNotFound', { slug: tenant })} />
      ) : rows.length === 0 ? (
        <EmptyState illustration={filtered ? 'search' : 'empty'} title={filtered ? t('paymentsEmptyFiltered') : t('paymentsEmpty')} />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>{t('colDate')}</TableHead><TableHead>{t('colTenant')}</TableHead><TableHead>{t('colPlan')}</TableHead>
              <TableHead>{t('colAmount')}</TableHead><TableHead>{t('colStatus')}</TableHead><TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {rows.map((p) => (
              <TableRow key={p.id}>
                <TableCell>{f.dateTime(new Date(p.paidAt), { dateStyle: 'medium' })}</TableCell>
                <TableCell className="font-mono text-xs">{p.tenantSlug}</TableCell>
                <TableCell className="font-mono text-xs">{p.planCode ?? '—'}</TableCell>
                <TableCell className="tabular-nums">{formatUsd(p.amountCents, locale)}</TableCell>
                <TableCell>
                  <Badge tone={p.status === 'REFUNDED' ? 'neutral' : 'success'} dot>{t(`payment${p.status}`)}</Badge>
                  {p.status === 'REFUNDED' && p.refundedAt ? <span className="block text-xs text-fg-muted">{t('refundedOn', { date: f.dateTime(new Date(p.refundedAt), { dateStyle: 'medium' }) })}</span> : null}
                </TableCell>
                <TableCell className="text-right">
                  {p.status === 'COMPLETED' ? (
                    <Button variant="secondary" size="sm" onClick={() => setTarget(p)}>{t('markRefunded')}<span className="sr-only"> {p.tenantSlug}</span></Button>
                  ) : null}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
      {tenantUnresolved ? null : <BillingPager page={page} count={rows.length} size={PAGE_SIZE} onPageChange={(p) => go({ page: p })} />}

      <AlertDialog open={target !== null} onOpenChange={(o) => { if (!o) setTarget(null); }}>
        {target ? (
          <AlertDialogContent tone="danger" title={t('refundTitle')}
            description={<><span className="block font-medium text-fg-primary">{t('refundDetail', { tenant: target.tenantSlug, amount: formatUsd(target.amountCents, locale), date: f.dateTime(new Date(target.paidAt), { dateStyle: 'medium' }) })}</span>{t('refundBody')}</>}
            confirmLabel={t('markRefunded')} cancelLabel={tc('cancel')} onConfirm={confirmRefund} onError={onRefundError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
