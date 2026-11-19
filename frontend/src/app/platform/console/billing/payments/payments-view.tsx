'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { usePathname } from 'next/navigation';
import { useEffect, useRef, useState } from 'react';
import {
  Alert, AlertDialog, AlertDialogContent, Badge, Button, EmptyState, Field, Input, Link, Select, Skeleton, Stat, Table, TableBody, TableCell, TableHead,
  TableHeader, TableRow, useToast,
} from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { formatUsd } from '@/lib/billing/money';
import { useNavigate } from '@/lib/nav/use-navigate';
import { dateToIso } from '@/lib/platform-billing/format';
import { useMarkRefunded } from '@/lib/platform-billing/hooks';
import { PAGE_SIZE, qs } from '@/lib/platform-billing/query';
import { useUnifiedPayments } from '@/lib/platform-withdrawals/hooks';
import { unifiedPaymentsKey } from '@/lib/platform-withdrawals/keys';
import { PAYMENT_PROVIDERS, PAYMENT_TYPES, type PaymentProvider, type PaymentType, type PaymentsPage, type UnifiedPaymentRow } from '@/lib/platform-withdrawals/types';
import { BillingPager } from '../billing-pager';
import { ManualRefundDialog } from './manual-refund-dialog';

const SEARCH_DELAY_MS = 350;
const TYPE_TONE: Record<PaymentType, 'success' | 'info' | 'warning' | 'neutral'> = { PLATFORM_PLAN: 'success', ADDON_PACK: 'success', MEMBERSHIP: 'info', REFUND: 'warning', WITHDRAWAL: 'neutral' };
const PROVIDER_TONE: Record<PaymentProvider, 'neutral' | 'accent'> = { PAYPAL: 'neutral', PAGOPLUX: 'accent' };

export interface PaymentsViewProps {
  initial: PaymentsPage;
  /** Filtros ya validados por la página (tipo, proveedor, `YYYY-MM-DD`, identificador de institución y su id resuelto). */
  type: PaymentType | ''; provider: PaymentProvider | ''; from: string; to: string; tenant: string; tenantId: string;
  /** Hay un identificador pero no corresponde a ninguna institución activa: no se pide nada. */
  tenantUnresolved: boolean;
  page: number;
}

/**
 * «Pagos» (spec C §5–§6, R13): cobros de planes y de membresías, reembolsos y retiros pagados, con totales del filtro.
 * «Marcar reembolsado» (el reembolso real se hizo en PayPal) solo se ofrece en cobros de plan y de paquetes completados (en las membresías de
 * PayPal el backend responde 409). Las membresías cobradas con PagoPlux se reembolsan fuera de la aplicación y aquí se asientan con «Reembolso manual».
 * La columna y el filtro «Proveedor» distinguen PayPal de PagoPlux (los retiros no tienen proveedor).
 * Un fallo de carga muestra el error con reintento, nunca el texto de «sin pagos».
 */
export function PaymentsView({ initial, type, provider, from, to, tenant, tenantId, tenantUnresolved, page }: PaymentsViewProps) {
  const t = useTranslations('platformBilling');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const locale = useLocale();
  const { toast } = useToast();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const pathname = usePathname();
  const [text, setText] = useState(tenant);
  const [target, setTarget] = useState<UnifiedPaymentRow | null>(null);
  const [manualTarget, setManualTarget] = useState<UnifiedPaymentRow | null>(null);
  const params = { type: type || undefined, provider: provider || undefined, from: dateToIso(from), to: dateToIso(to, true), tenantId: tenantId || undefined, page, size: PAGE_SIZE };
  const query = useUnifiedPayments(params, initial, !tenantUnresolved);
  const data = query.data;
  const refund = useMarkRefunded();
  const usd = (cents: number) => formatUsd(cents, locale);

  const go = (next: Partial<{ type: string; provider: string; from: string; to: string; tenant: string; page: number }>) => {
    const n = { type, provider, from, to, tenant, page: 0, ...next };
    navigate.replace(`${pathname}${qs({ type: n.type, provider: n.provider, from: n.from, to: n.to, tenant: n.tenant, page: n.page || undefined })}`);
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
    const { id } = target;
    await refund.mutateAsync(id);
    // Se oculta el botón al instante; la relectura trae también los totales corregidos.
    qc.setQueriesData<PaymentsPage>({ queryKey: unifiedPaymentsKey() }, (old) => old && {
      ...old, rows: old.rows.map((r) => ((r.type === 'PLATFORM_PLAN' || r.type === 'ADDON_PACK') && r.id === id ? { ...r, status: 'REFUNDED' } : r)),
    });
    await qc.invalidateQueries({ queryKey: unifiedPaymentsKey() });
    toast({ title: t('refunded'), tone: 'success' });
    setTarget(null);
  };
  const onRefundError = (e: unknown) => {
    // 409: otra persona ya lo marcó; se cierra y la lista se corrige sola.
    if (isApiError(e) && e.status === 409) {
      setTarget(null);
      void qc.invalidateQueries({ queryKey: unifiedPaymentsKey() });
      toast({ title: t('errRefundDone'), tone: 'danger' });
      return;
    }
    toast({ title: te('generic'), tone: 'danger' });
  };

  const filtered = Boolean(type || provider || from || to || tenant);
  const rateLimited = isApiError(query.error) && (query.error.status === 429 || query.error.code === 'RATE_LIMITED');
  const totals = data?.totals;
  return (
    <div className="grid gap-7">
      <div className="grid gap-6 sm:grid-cols-2 lg:max-w-6xl lg:grid-cols-5">
        <Field htmlFor="pay-type" label={t('filterType')}>
          <Select id="pay-type" value={type || 'ALL'} onValueChange={(v) => go({ type: v === 'ALL' ? '' : v })}
            options={[{ value: 'ALL', label: t('typeALL') }, ...PAYMENT_TYPES.map((p) => ({ value: p, label: t(`type${p}`) }))]} />
        </Field>
        <Field htmlFor="pay-provider" label={t('filterProvider')}>
          <Select id="pay-provider" value={provider || 'ALL'} onValueChange={(v) => go({ provider: v === 'ALL' ? '' : v })}
            options={[{ value: 'ALL', label: t('providerALL') }, ...PAYMENT_PROVIDERS.map((p) => ({ value: p, label: t(`provider${p}`) }))]} />
        </Field>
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
      ) : query.isError ? (
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => { void query.refetch(); }}>{tc('retry')}</Button>}>
          {rateLimited ? te('rateLimited') : t('paymentsLoadError')}
        </Alert>
      ) : !data || !totals ? (
        <div role="status" aria-busy="true" className="grid gap-4">
          <span className="sr-only">{tc('loading')}</span>
          {Array.from({ length: 4 }, (_, i) => <Skeleton key={i} variant="rect" className="h-11" />)}
        </div>
      ) : (
        <>
          <section aria-label={t('totalsTitle')} className="grid gap-4">
            <div className="grid gap-6 sm:grid-cols-2 lg:grid-cols-4">
              <Stat label={t('totalPlans')} value={usd(totals.platformPlanCents)} />
              <Stat label={t('totalPacks')} value={usd(totals.addonPackCents)} />
              <Stat label={t('totalMemberships')} value={usd(totals.membershipCents)} />
              <Stat label={t('totalRefunds')} value={usd(totals.refundCents)} />
              <Stat label={t('totalWithdrawals')} value={usd(totals.withdrawalCents)} />
              <Stat label={t('totalCommissions')} value={usd(totals.commissionCents)} tone="success" />
              <Stat label={t('totalCashFlow')} value={usd(totals.cashFlowCents)} tone="accent" />
            </div>
            <p className="text-sm text-fg-muted">{t('totalsNote')}</p>
          </section>

          {data.rows.length === 0 ? (
            <EmptyState illustration={filtered ? 'search' : 'empty'} title={filtered ? t('paymentsEmptyFiltered') : t('paymentsEmpty')} />
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>{t('colDate')}</TableHead><TableHead>{t('colTenant')}</TableHead><TableHead>{t('colType')}</TableHead>
                  <TableHead>{t('colAmount')}</TableHead><TableHead>{t('colCommission')}</TableHead><TableHead>{t('colProvider')}</TableHead><TableHead>{t('colReference')}</TableHead>
                  <TableHead><span className="sr-only">{t('colActions')}</span></TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {data.rows.map((p) => (
                  <TableRow key={`${p.type}-${p.id}`}>
                    <TableCell>{f.dateTime(new Date(p.at), { dateStyle: 'medium' })}</TableCell>
                    <TableCell><Link href={`/console/billing/ledger/${p.tenantId}`} className="font-mono text-xs">{p.tenantSlug}</Link></TableCell>
                    <TableCell>
                      <Badge tone={TYPE_TONE[p.type]}>{t(`type${p.type}`)}</Badge>
                      {(p.type === 'PLATFORM_PLAN' || p.type === 'ADDON_PACK' || p.type === 'MEMBERSHIP') && (p.status === 'COMPLETED' || p.status === 'REFUNDED')
                        ? <span className="block text-xs text-fg-muted">{t(`payment${p.status}`)}</span> : null}
                    </TableCell>
                    <TableCell className="tabular-nums">{usd(p.amountCents)}</TableCell>
                    <TableCell className="tabular-nums">{p.commissionCents === null ? '—' : usd(p.commissionCents)}</TableCell>
                    <TableCell>{p.provider ? <Badge tone={PROVIDER_TONE[p.provider]}>{t(`provider${p.provider}`)}</Badge> : '—'}</TableCell>
                    <TableCell className="font-mono text-xs">{p.reference ?? '—'}</TableCell>
                    <TableCell className="text-right">
                      {(p.type === 'PLATFORM_PLAN' || p.type === 'ADDON_PACK') && p.status === 'COMPLETED' ? (
                        <Button variant="secondary" size="sm" onClick={() => setTarget(p)}>{t('markRefunded')}<span className="sr-only"> {p.tenantSlug}</span></Button>
                      ) : null}
                      {p.type === 'MEMBERSHIP' && p.provider === 'PAGOPLUX' && p.status === 'COMPLETED' ? (
                        <Button variant="secondary" size="sm" onClick={() => setManualTarget(p)}>{t('manualRefund')}<span className="sr-only"> {p.tenantSlug}</span></Button>
                      ) : null}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
          <BillingPager page={page} count={data.rows.length} size={PAGE_SIZE} onPageChange={(p) => go({ page: p })} />
        </>
      )}

      <AlertDialog open={target !== null} onOpenChange={(o) => { if (!o) setTarget(null); }}>
        {target ? (
          <AlertDialogContent tone="danger" title={t('refundTitle')}
            description={<><span className="block font-medium text-fg-primary">{t('refundDetail', { tenant: target.tenantSlug, amount: usd(target.amountCents), date: f.dateTime(new Date(target.at), { dateStyle: 'medium' }) })}</span>{t('refundBody')}</>}
            confirmLabel={t('markRefunded')} cancelLabel={tc('cancel')} onConfirm={confirmRefund} onError={onRefundError} />
        ) : null}
      </AlertDialog>
      <ManualRefundDialog payment={manualTarget} onClose={() => setManualTarget(null)} />
    </div>
  );
}
