'use client';
import { useQueryClient } from '@tanstack/react-query';
import { useFormatter, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useEffect, useRef, useState, useSyncExternalStore, type FormEvent } from 'react';
import { Alert, AlertDialog, AlertDialogContent, Badge, Button, buttonVariants, Card, EmptyState, Field, Input, QuotaBar, Select, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Textarea, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { billingApi } from '@/lib/billing/api';
import { billingOverviewKey, useAfterReturn, useBillingOverview, useCancelPlan, useKeepPlan, usePackReturn, useRedeemCoupon } from '@/lib/billing/hooks';
import { formatUsd } from '@/lib/billing/money';
import { goToPayPal } from '@/lib/membership/approval';
import { forgetCheckout, lastCheckout } from '@/lib/billing/checkout-memory';
import { checkoutUrl, goToCheckout } from '@/lib/pagoplux/checkout-url';
import { ProfilesLine } from '@/components/billing/profiles-line';
import { PLAN_CANCEL_REASONS, quotaExhausted, type BillingOverview, type PlanCancelBody, type PlanCancelReasonCode, type CreditKind, type PackView, type Quota, type SubscriptionPeriod, type SubscriptionStatus, type SubscriptionView } from '@/lib/billing/types';
import { PlanGrid } from './plan-grid';

export interface BillingViewProps {
  initial: BillingOverview;
  locale: string;
  /** `?paypal=return|cancel` de la URL: el retorno de PayPal tras aprobar (o abandonar) el pago. */
  paypalReturn: 'return' | 'cancel' | null;
  /** `?pack=return&order=<id>` o `?pack=cancel`: el retorno de PayPal tras pagar (o abandonar) un paquete (ADR-0101). */
  packReturn?: { kind: 'return'; orderId: string } | { kind: 'cancel' } | null;
  /** Sondeo tras el retorno (PayPal a veces activa unos segundos después): cada 2 s hasta 30 s. Parametrizable solo para las pruebas. */
  pollMs?: number;
  pollMaxMs?: number;
}

type ReturnState = 'idle' | 'activating' | 'pending' | 'nothing' | 'cancelled';

const STATUS_TONE: Record<SubscriptionStatus, 'success' | 'warning' | 'neutral'> = { ACTIVE: 'success', PAST_DUE: 'warning', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral' };
const MAX_REASON_TEXT = 500;
const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
/**
 * Tras `location.assign` el navegador aún tarda en abandonar la página: el botón pulsado sigue «en curso» ese rato para que un segundo clic
 * no repita la navegación. Si la navegación no llega a ocurrir, los botones vuelven a quedar libres.
 */
const NAVIGATION_HOLD_MS = 5000;
/** `sessionStorage` no avisa de cambios dentro de la misma pestaña: la instantánea se relee en cada render. */
const noSubscription = () => () => {};

/** Unidades de un paquete o crédito en texto: «1 000 consultas de IA», «1 000 minutos de reunión»… */
function unitsLabel(t: ReturnType<typeof useTranslations<'admin.billing'>>, kind: CreditKind, n: number): string {
  return kind === 'AI' ? t('packAi', { n }) : kind === 'MEETING' ? t('packMeeting', { n }) : t('packRecording', { n });
}

export function BillingView({ initial, locale, paypalReturn, packReturn = null, pollMs = 2000, pollMaxMs = 30_000 }: BillingViewProps) {
  const t = useTranslations('admin.billing');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const { toast } = useToast();
  const { data = initial } = useBillingOverview(initial);

  const afterReturn = useAfterReturn();
  const cancelPlan = useCancelPlan();
  const keepPlan = useKeepPlan();
  const redeem = useRedeemCoupon();
  const packReturnMutation = usePackReturn();
  // Botón que acaba de navegar a `/pagar` (`plan:<código>` o `pack:<código>`); ver NAVIGATION_HOLD_MS.
  const [navigating, setNavigating] = useState<string | null>(null);
  // La compra que salió hacia PayPal desde esta pestaña, para ofrecer «Volver al checkout» si se cancela allí. El servidor no tiene `sessionStorage`:
  // su instantánea es «nada» y el navegador la relee al hidratar. Solo PLAN y PACK vuelven a `/pagar` desde aquí (una membresía no se paga en esta pantalla).
  const remembered = JSON.parse(useSyncExternalStore(noSubscription, () => JSON.stringify(lastCheckout()), () => 'null')) as ReturnType<typeof lastCheckout>;
  const backTo = remembered && (remembered.purpose === 'PLAN' || remembered.purpose === 'PACK') ? remembered : null;
  const [packState, setPackState] = useState<'idle' | 'activating' | 'pending' | 'cancelled'>(packReturn?.kind === 'cancel' ? 'cancelled' : 'idle');

  const { entitlement, current, scheduled } = data;
  const canCharge = data.paypalConfigured || data.pagoPluxEnabled;
  // El checkout abierto (aprobación iniciada y no terminada) llega aparte en `pending`: no es un plan vigente ni un cambio programado.
  const pendingSub = data.pending;
  const active = current;
  const scheduledActive = scheduled?.status === 'ACTIVE' ? scheduled : null;

  const [period, setPeriod] = useState<SubscriptionPeriod>(active?.period ?? 'MONTHLY');
  const [cancelling, setCancelling] = useState<'plan' | 'scheduled' | null>(null);
  const [keeping, setKeeping] = useState(false);
  const [reason, setReason] = useState<PlanCancelReasonCode | 'NONE'>('NONE');
  const [reasonText, setReasonText] = useState('');
  const [couponCode, setCouponCode] = useState('');
  const [couponError, setCouponError] = useState<string | null>(null);
  const [returnState, setReturnState] = useState<ReturnState>('idle');

  const date = (iso: string) => format.dateTime(new Date(iso), { dateStyle: 'medium' });
  const periodLabel = (p: SubscriptionPeriod) => (p === 'ANNUAL' ? t('periodAnnual') : t('periodMonthly'));
  const periodEnd = active?.currentPeriodEnd ?? entitlement.periodEnd;
  // Retorno de PayPal: una sola vez al montar. `mounted` evita actualizar estado tras desmontar (y sobrevive al doble efecto de StrictMode).
  const started = useRef(false);
  const mounted = useRef(true);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  useEffect(() => {
    if (!paypalReturn || started.current) return;
    started.current = true;
    const publish = (ov: BillingOverview) => { qc.setQueryData(billingOverviewKey, ov); return ov; };
    const run = async () => {
      if (paypalReturn === 'cancel') { setReturnState('cancelled'); return; }
      setReturnState('activating');
      try {
        let target = initial.pending;
        if (!target) {
          // Sin checkout abierto en el resumen de la carga: se relee una vez por si llegó tarde.
          target = publish(await billingApi.overview()).pending;
          if (!target) {
            // Sin id no hay nada que confirmar: un plan activo aquí puede ser el de antes, así que no se anuncia ninguna activación.
            if (mounted.current) setReturnState('nothing');
            return;
          }
        }
        const id = target.id;
        let ov = publish(await afterReturn.mutateAsync(id));
        const statusOf = (o: BillingOverview) => [o.current, o.scheduled, o.pending].find((s) => s?.id === id)?.status;
        for (let waited = 0; statusOf(ov) === 'PENDING' && waited < pollMaxMs && mounted.current; waited += pollMs) {
          await sleep(pollMs);
          ov = publish(await billingApi.overview());
        }
        if (!mounted.current) return;
        const status = statusOf(ov);
        if (status === 'ACTIVE' || status === 'PAST_DUE') { forgetCheckout(); setReturnState('idle'); toast({ title: t('activated'), tone: 'success' }); }
        // PENDING o ya no está en el resumen (retirada, sustituida…): no se sabe si el pago falló, se pide recargar.
        else setReturnState('pending');
      } catch {
        if (mounted.current) { setReturnState('idle'); toast({ title: te('generic'), tone: 'danger' }); }
      }
    };
    void run().finally(() => { if (mounted.current) router.replace('/admin/billing'); });
    // Una sola vez al montar a propósito: re-ejecutarlo repetiría POST /return.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Retorno de PayPal de un paquete: captura y acredita una sola vez; si PayPal aún no lo da por pagado, se pide recargar.
  const packStarted = useRef(false);
  useEffect(() => {
    if (!packReturn || packReturn.kind !== 'return' || packStarted.current) return;
    packStarted.current = true;
    setPackState('activating');
    packReturnMutation.mutateAsync(packReturn.orderId)
      .then((ov) => { qc.setQueryData(billingOverviewKey, ov); forgetCheckout(); if (mounted.current) { setPackState('idle'); toast({ title: t('packActivated'), tone: 'success' }); } })
      .catch((e: unknown) => { if (mounted.current) setPackState(isApiError(e) && e.status === 409 ? 'pending' : 'idle'); if (!(isApiError(e) && e.status === 409)) toast({ title: te('generic'), tone: 'danger' }); })
      .finally(() => { if (mounted.current) router.replace('/admin/billing'); });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // «Comprar» y «Elegir» no abren diálogo: `/pagar` (navegación completa) decide el medio, pide los datos y cobra.
  const goPay = (key: string, purpose: 'PLAN' | 'PACK', ref: string) => {
    if (navigating !== null) return;
    goToCheckout(checkoutUrl(purpose, ref, '/admin/billing'));
    setNavigating(key);
    setTimeout(() => { if (mounted.current) setNavigating(null); }, NAVIGATION_HOLD_MS);
  };

  const openCancel = (what: 'plan' | 'scheduled') => { setReason('NONE'); setReasonText(''); setCancelling(what); };

  const confirmCancel = async () => {
    // El motivo solo se pide al cancelar el plan vigente y nunca bloquea: sin elegir nada se manda el cuerpo vacío.
    const body: PlanCancelBody = {};
    if (cancelling === 'plan') {
      if (reason !== 'NONE') body.reasonCode = reason;
      if (reasonText.trim()) body.reasonText = reasonText.trim();
    }
    const ov = await cancelPlan.mutateAsync(body);
    qc.setQueryData(billingOverviewKey, ov);
    setCancelling(null);
    toast({ title: t('cancelled'), tone: 'success' });
  };

  const confirmKeep = async () => {
    const { approveUrl } = await keepPlan.mutateAsync();
    goToPayPal(approveUrl);   // navegación completa: el diálogo queda abierto hasta que el navegador cambie de página
  };
  const onKeepError = (e: unknown) => {
    // 409: el estado cambió desde que se cargó la pantalla (ya no se puede mantener): se relee y se cierra.
    if (isApiError(e) && e.status === 409) { setKeeping(false); void qc.invalidateQueries({ queryKey: billingOverviewKey }); }
    toast({ title: te('generic'), tone: 'danger' });
  };

  const onRedeem = async (e: FormEvent) => {
    e.preventDefault();
    setCouponError(null);
    try {
      const ov = await redeem.mutateAsync(couponCode.trim());
      qc.setQueryData(billingOverviewKey, ov);
      setCouponCode('');
      toast({ title: t('couponApplied'), tone: 'success' });
    } catch (err) {
      const code = isApiError(err) ? err.code : '';
      const status = isApiError(err) ? err.status : 0;
      if (code === 'COUPON_INVALID' || status === 422) setCouponError(t('couponInvalid'));
      else if (code === 'COUPON_NOT_APPLICABLE' || status === 409) setCouponError(t('couponNotApplicable'));
      else if (code === 'RATE_LIMITED' || status === 429) setCouponError(t('couponTooMany'));
      else setCouponError(te('generic'));
    }
  };

  const maxUsers = entitlement.maxUsers;
  const planName = active?.planName ?? (entitlement.planCode === 'FREE' ? t('free') : entitlement.planCode);
  const quotas = entitlement.quotas;
  const quotaBar = (label: string, q: Quota) => {
    const max = q.limit === null ? Math.max(q.used * 4, 1) : Math.max(q.limit, 1);
    const text = q.limit === null ? t('quotaUnlimited', { used: q.used }) : t('quotaOf', { used: q.used, limit: q.limit });
    return (
      <div key={label} className="grid gap-1">
        <QuotaBar label={label} value={Math.min(q.used, max)} max={max} valueText={q.credits > 0 ? `${text} · ${t('quotaCredits', { n: q.credits })}` : text}
          statusText={t('quotaExhausted')} hideStatus={q.limit === null || !quotaExhausted(q)} />
      </div>
    );
  };
  const canCancelPlan = active !== null && !active.cancelAtPeriodEnd;
  const cancelBody = periodEnd ? t('cancelBody', { date: date(periodEnd) }) : t('cancelBodyNoDate');
  const backAction = backTo ? <a className={buttonVariants({ variant: 'secondary', size: 'sm' })} href={checkoutUrl(backTo.purpose, backTo.ref, '/admin/billing')}>{t('backToCheckout')}</a> : null;
  const payments = data.payments;
  const planNames = new Map(data.plans.map((p) => [p.code, p.name]));

  return (
    <div className="grid gap-9">
      {returnState === 'activating' ? <Alert tone="info">{t('activating')}</Alert> : null}
      {returnState === 'pending' ? <Alert tone="warning">{t('returnPending')}</Alert> : null}
      {returnState === 'nothing' ? <Alert tone="info">{t('returnNothingPending')}</Alert> : null}
      {returnState === 'cancelled' ? <Alert tone="warning" action={backAction}>{t('returnCancelled')}</Alert> : null}

      {entitlement.exempt ? <Alert tone="success" title={t('exemptTitle')}>{t('exemptBody')}</Alert> : null}
      {packState === 'activating' ? <Alert tone="info">{t('packActivating')}</Alert> : null}
      {packState === 'pending' ? <Alert tone="warning">{t('packPending')}</Alert> : null}
      {packState === 'cancelled' ? <Alert tone="warning" action={backAction}>{t('packCancelled')}</Alert> : null}

      <section aria-labelledby="billing-current-title">
        <Card>
          <div className="grid gap-7">
            <div className="flex flex-wrap items-start justify-between gap-5">
              <div className="grid gap-3">
                <h2 id="billing-current-title" className="text-sm font-medium text-fg-muted">{t('currentPlan')}</h2>
                <p className="ds-numeral text-2xl text-fg-primary">{planName}</p>
                <div className="flex flex-wrap items-center gap-3 text-sm text-fg-muted">
                  {active ? <Badge tone={STATUS_TONE[active.status]} dot>{t(`status${active.status}`)}</Badge> : null}
                  {active && active.source !== 'PAYPAL' ? <Badge>{t(`source${active.source}`)}</Badge> : null}
                  {active?.source === 'PAYPAL' ? <span>{periodLabel(active.period)}</span> : null}
                  {active && periodEnd ? <span>{active.source !== 'PAYPAL' || active.cancelAtPeriodEnd ? t('endsOn', { date: date(periodEnd) }) : t('renewsOn', { date: date(periodEnd) })}</span> : null}
                </div>
              </div>
              <div className="flex flex-wrap items-center gap-4">
                {canCancelPlan ? <Button variant="secondary" onClick={() => openCancel('plan')}>{t('cancel')}</Button> : null}
                {data.keepAvailable ? <Button onClick={() => setKeeping(true)}>{t('keep')}</Button> : null}
                {scheduledActive ? <Button variant="secondary" onClick={() => openCancel('scheduled')}>{t('cancelScheduled')}</Button> : null}
              </div>
            </div>

            <QuotaBar label={t('usersActiveLabel')} value={entitlement.usedUsers}
              // Sin tope no hay límite que llenar: se deja holgura para que la barra no se pinte al 100 % (aviso rojo) con un plan ilimitado.
              max={maxUsers === null ? Math.max(entitlement.usedUsers * 4, 1) : maxUsers}
              valueText={maxUsers === null ? t('usersUnlimited', { used: entitlement.usedUsers }) : t('usersOf', { used: entitlement.usedUsers, max: maxUsers })}
              statusText={t('usersNearLimit')} hideStatus={maxUsers === null} />
            <p className="text-sm text-fg-muted">{t('usersHelp')}</p>

            <p className="text-sm text-fg-muted">{entitlement.aiEnabled ? t('aiOn') : t('aiOff')}</p>

            {active?.status === 'PAST_DUE' ? <Alert tone="warning">{t('pastDueBody')}</Alert> : null}
            {scheduledActive ? (
              <Alert tone="info" title={t('scheduled')}>
                {t('scheduledBody', { plan: scheduledActive.planName ?? scheduledActive.planCode ?? '', period: periodLabel(scheduledActive.period).toLowerCase(), date: date(scheduledActive.effectiveFrom) })}
              </Alert>
            ) : null}
            {pendingSub ? (
              <Alert tone="info" title={t('scheduledPending')}>
                <p>{t('scheduledPendingBody', { plan: pendingSub.planName ?? pendingSub.planCode ?? '', period: periodLabel(pendingSub.period).toLowerCase() })}</p>
                <p className="mt-3"><Badge tone={STATUS_TONE.PENDING} dot>{t('statusPENDING')}</Badge></p>
              </Alert>
            ) : null}
          </div>
        </Card>
      </section>

      <section aria-labelledby="billing-usage-title">
        <Card>
          <div className="grid gap-6">
            <div className="grid gap-2">
              <h2 id="billing-usage-title" className="text-lg font-semibold text-fg-primary">{t('usageTitle')}</h2>
              <p className="text-sm text-fg-muted">{t('usageIntro')}{entitlement.quotasEnforced || entitlement.exempt ? '' : ` ${t('usageMeasuredOnly')}`}</p>
            </div>
            <div className="grid gap-5 sm:grid-cols-2">
              {quotaBar(t('quotaAi'), quotas.aiCalls)}
              {quotaBar(t('quotaMeetings'), quotas.meetingMinutes)}
              {quotaBar(t('quotaRecording'), quotas.recordingMinutes)}
              {quotaBar(t('quotaTranscription'), quotas.transcriptionMinutes)}
            </div>
            <div className="flex flex-wrap gap-x-8 gap-y-2 text-sm text-fg-muted">
              <span>{entitlement.videoBytesLimit === null ? t('videoUnlimited') : t('videoLimit', { gb: Math.round(entitlement.videoBytesLimit / 1024 ** 3) })}</span>
              {entitlement.sellingEnabled && !entitlement.exempt ? <span>{t('commission', { pct: entitlement.commissionPct })}</span> : null}
            </div>
          </div>
        </Card>
      </section>

      {!entitlement.exempt && data.packs.length > 0 ? (
        <section aria-labelledby="billing-packs-title" className="grid gap-6">
          <div className="grid gap-2">
            <h2 id="billing-packs-title" className="text-lg font-semibold text-fg-primary">{t('packsTitle')}</h2>
            <p className="text-sm text-fg-muted">{t('packsIntro')}</p>
          </div>
          <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-3">
            {data.packs.map((p) => (
              <Card key={p.code} data-pack={p.code}>
                <div className="grid gap-3">
                  <h3 className="font-semibold text-fg-primary">{p.name}</h3>
                  <p className="text-sm text-fg-default">{unitsLabel(t, p.kind, p.units)}{p.bonusKind && p.bonusUnits ? ` ${t('packBonus', { bonus: unitsLabel(t, p.bonusKind, p.bonusUnits) })}` : ''}</p>
                  <p className="ds-numeral text-2xl text-fg-primary">{formatUsd(p.priceCents, locale)}</p>
                  <div><Button variant="secondary" disabled={!canCharge || navigating !== null} loading={navigating === `pack:${p.code}`} onClick={() => goPay(`pack:${p.code}`, 'PACK', p.code)}>{t('packBuy')}</Button></div>
                </div>
              </Card>
            ))}
          </div>
          {data.credits.length > 0 ? (
            <Table stack>
              <TableHeader><TableRow><TableHead>{t('creditDate')}</TableHead><TableHead>{t('creditWhat')}</TableHead><TableHead>{t('creditSource')}</TableHead></TableRow></TableHeader>
              <TableBody>
                {data.credits.map((c) => (
                  <TableRow key={c.id}>
                    <TableCell primary>{date(c.createdAt)}</TableCell>
                    <TableCell label={t('creditWhat')}>{unitsLabel(t, c.kind, c.units)}{c.note ? <span className="block text-xs text-fg-muted">{c.note}</span> : null}</TableCell>
                    <TableCell label={t('creditSource')}>{t(`credit${c.source}`)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          ) : null}
        </section>
      ) : null}

      {entitlement.exempt ? null : <PlanGrid plans={data.plans} annualDiscountPct={data.annualDiscountPct} annualFreeMonths={data.annualFreeMonths} currentCode={entitlement.planCode} currentPeriod={active?.period ?? null} currentSource={active?.source ?? null}
        period={period} onPeriod={setPeriod} onChoose={(code) => goPay(`plan:${code}`, 'PLAN', `${code}:${period}`)}
        busyCode={navigating?.startsWith('plan:') ? navigating.slice(5) : null} paypalConfigured={data.paypalConfigured} pagoPluxEnabled={data.pagoPluxEnabled}
        salesContactUrl={data.salesContactUrl} blockedReason={scheduledActive ? t('scheduledBlocked') : null} />}

      {entitlement.exempt ? null : <section aria-labelledby="billing-coupon-title">
        <Card>
          <h2 id="billing-coupon-title" className="mb-6 text-lg font-semibold text-fg-primary">{t('couponTitle')}</h2>
          <form onSubmit={onRedeem} className="flex flex-wrap items-start gap-4" noValidate>
            <Field htmlFor="billing-coupon" label={t('couponLabel')} error={couponError} className="w-full max-w-xs">
              <Input id="billing-coupon" value={couponCode} placeholder={t('couponPlaceholder')} autoComplete="off" spellCheck={false}
                onChange={(e) => { setCouponCode(e.target.value); setCouponError(null); }} />
            </Field>
            <Button type="submit" variant="secondary" className="mt-[1.75rem]" loading={redeem.isPending} disabled={couponCode.trim() === ''}>{t('couponApply')}</Button>
          </form>
        </Card>
      </section>}

      <section aria-labelledby="billing-payments-title" className="grid gap-6">
        <h2 id="billing-payments-title" className="text-lg font-semibold text-fg-primary">{t('paymentsTitle')}</h2>
        {payments.length === 0 ? <EmptyState title={t('paymentsEmpty')} /> : (
          <Table stack>
            <TableHeader>
              <TableRow><TableHead>{t('paymentDate')}</TableHead><TableHead>{t('paymentPlan')}</TableHead><TableHead>{t('paymentAmount')}</TableHead><TableHead>{t('paymentStatus')}</TableHead></TableRow>
            </TableHeader>
            <TableBody>
              {payments.map((p) => (
                <TableRow key={p.id}>
                  <TableCell primary>{date(p.paidAt)}</TableCell>
                  <TableCell label={t('paymentPlan')}>{(p.planCode && planNames.get(p.planCode)) || p.planCode || t('paymentPack')}</TableCell>
                  <TableCell label={t('paymentAmount')} className="tabular-nums">{formatUsd(p.amountCents, locale)}</TableCell>
                  <TableCell label={t('paymentStatus')}><Badge tone={p.status === 'COMPLETED' ? 'success' : 'neutral'}>{t(`payment${p.status}`)}</Badge></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </section>

      <ProfilesLine scope="INSTITUTION" />

      <AlertDialog open={cancelling !== null} onOpenChange={(o) => { if (!o) setCancelling(null); }}>
        {cancelling ? (
          <AlertDialogContent tone="danger" title={cancelling === 'scheduled' ? t('cancelScheduledTitle') : t('cancelTitle')}
            description={cancelling === 'plan' ? (
              <div className="grid gap-6">
                <p>{cancelBody}</p>
                <Field htmlFor="cancel-reason" label={t('reasonLabel')}>
                  <Select id="cancel-reason" value={reason} onValueChange={(v) => setReason(PLAN_CANCEL_REASONS.find((r) => r === v) ?? 'NONE')}
                    options={[{ value: 'NONE', label: t('reasonNone') }, ...PLAN_CANCEL_REASONS.map((r) => ({ value: r, label: t(`reasons.${r}`) }))]} />
                </Field>
                <Field htmlFor="cancel-reason-text" label={t('reasonTextLabel')}>
                  <Textarea id="cancel-reason-text" maxLength={MAX_REASON_TEXT} value={reasonText} onChange={(e) => setReasonText(e.target.value)} />
                </Field>
              </div>
            ) : cancelBody}
            confirmLabel={t('cancelConfirm')} cancelLabel={tc('cancel')} onConfirm={confirmCancel} onError={() => toast({ title: te('generic'), tone: 'danger' })} />
        ) : null}
      </AlertDialog>

      <AlertDialog open={keeping} onOpenChange={setKeeping}>
        {keeping ? (
          <AlertDialogContent title={t('keepTitle')} description={t('keepBody')} confirmLabel={t('keepConfirm')} cancelLabel={tc('cancel')}
            onConfirm={confirmKeep} onError={onKeepError} />
        ) : null}
      </AlertDialog>
    </div>
  );
}
