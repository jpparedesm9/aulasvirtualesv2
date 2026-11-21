'use client';
import { useLocale, useTranslations } from 'next-intl';
import { Badge, Button, buttonVariants, Card, CardContent, CardDescription, CardHeader, CardTitle, RadioGroup } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PriceView, SubscriptionPeriod, SubscriptionSource } from '@/lib/billing/types';

export interface PlanGridProps {
  plans: PriceView[];
  annualDiscountPct: number;
  /** Meses gratis del anual (v2); si viene, la etiqueta del anual dice «n meses gratis» en lugar del porcentaje. */
  annualFreeMonths?: number;
  /** Código del plan que rige hoy (`FREE` sin suscripción vigente). */
  currentCode: string;
  currentPeriod: SubscriptionPeriod | null;
  /**
   * Origen del plan vigente. Con cupón, asignación manual o PagoPlux (prepago) no hay un cobro recurrente en curso: su tarjeta se marca pero «Elegir»
   * sigue activo (pagar después del regalo, o volver a pagar el periodo con PagoPlux).
   */
  currentSource?: SubscriptionSource | null;
  period: SubscriptionPeriod;
  onPeriod: (p: SubscriptionPeriod) => void;
  onChoose: (code: string) => void;
  /** Plan cuyo «Elegir» acaba de llevar al checkout: queda ocupado mientras el navegador sale de la página. */
  busyCode: string | null;
  paypalConfigured: boolean;
  /** PagoPlux activo: con él (o con PayPal) los botones se habilitan; el aviso de «cobros sin configurar» solo sale sin ninguno de los dos. */
  pagoPluxEnabled?: boolean;
  salesContactUrl: string | null;
  /** Si hay motivo, «Elegir» queda deshabilitado en todos los planes y el motivo se muestra (p. ej. ya hay un cambio programado). */
  blockedReason?: string | null;
}

/** Cuadrícula de planes con conmutador mensual/anual. El plan gratuito nunca tiene botón (se llega cancelando). Los precios vienen del backend. */
export function PlanGrid({ plans, annualDiscountPct, annualFreeMonths, currentCode, currentPeriod, currentSource = null, period, onPeriod, onChoose, busyCode, paypalConfigured, pagoPluxEnabled = false, salesContactUrl, blockedReason = null }: PlanGridProps) {
  const t = useTranslations('admin.billing');
  const locale = useLocale();
  const annual = period === 'ANNUAL';
  const canCharge = paypalConfigured || pagoPluxEnabled;
  const annualLabel = annualFreeMonths ? t('annualFree', { n: annualFreeMonths }) : t('annualDiscount', { pct: annualDiscountPct });
  const tierTop = Math.max(0, ...plans.filter((p) => p.kind !== 'FREE').map((p) => p.maxUsers ?? 0));
  /** Lo que incluye el plan (v2): usuarios activos, IA, reuniones, grabación, transcripción, vídeo, comisión y dominio propio. */
  const includes = (p: PriceView): string[] => [
    p.maxUsers === null ? t('planUsersUnlimited') : t('planUsers', { n: p.maxUsers }),
    p.aiCallsMonth === 0 ? t('planNoAi') : p.aiCallsMonth === null ? t('planAiUnlimited') : t('planAi', { n: p.aiCallsMonth }),
    p.meetingMinutesMonth === null ? t('planMeetingsUnlimited') : t('planMeetings', { n: p.meetingMinutesMonth }),
    ...(p.recordingMinutesMonth ? [t('planRecording', { n: p.recordingMinutesMonth })] : []),
    ...(p.transcriptionMinutesMonth ? [t('planTranscription', { n: p.transcriptionMinutesMonth })] : []),
    p.videoGb === null ? t('planVideoUnlimited') : t('planVideo', { gb: p.videoGb }),
    t('planCommission', { pct: p.commissionPct }),
    ...(p.customDomain ? [t('planCustomDomain')] : []),
  ];
  return (
    <section className="grid gap-6" aria-labelledby="billing-plans-title">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 id="billing-plans-title" className="text-lg font-semibold text-fg-primary">{t('plansTitle')}</h2>
        <RadioGroup value={period} onValueChange={(v) => onPeriod(v as SubscriptionPeriod)} orientation="horizontal" aria-label={t('periodLabel')}
          options={[
            { value: 'MONTHLY', label: t('monthly') },
            { value: 'ANNUAL', label: `${t('annual')} ${annualLabel}` },
          ]} />
      </div>
      <p className="text-sm text-fg-muted">{t('sellAnyPlan')}</p>
      {!canCharge ? <p className="text-sm text-fg-muted">{t('paypalNotConfigured')}</p> : null}
      {blockedReason ? <p id="billing-plans-blocked" className="text-sm text-fg-muted">{blockedReason}</p> : null}
      <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
        {plans.map((p) => {
          const annualPrice = annual && p.annualAllowed;
          const monthlyOnly = annual && !p.annualAllowed;
          const cents = annualPrice ? p.annualPriceCents : p.monthlyPriceCents;
          const isCurrent = p.code === currentCode && (p.kind === 'FREE' || currentPeriod === null || currentPeriod === period || monthlyOnly);
          // Sin cobro recurrente en curso (cupón, asignado, PagoPlux): la tarjeta del plan vigente conserva «Elegir».
          const payAgain = isCurrent && currentSource !== null && currentSource !== 'PAYPAL';
          const disabled = !canCharge || monthlyOnly || blockedReason !== null || busyCode !== null;
          return (
            <Card key={p.code} data-plan={p.code} data-current={isCurrent || undefined}>
              <CardHeader>
                <div className="flex items-center justify-between gap-3">
                  <CardTitle>{p.name}</CardTitle>
                  {isCurrent ? <Badge tone="accent">{currentSource === 'COUPON' ? t('currentCoupon') : currentSource === 'MANUAL' ? t('currentManual') : currentSource === 'PAGOPLUX' ? t('currentPagoPlux') : t('current')}</Badge> : null}
                </div>
                <CardDescription>{p.maxUsers === null ? t('unlimitedUsers') : t('upTo', { n: p.maxUsers })}</CardDescription>
              </CardHeader>
              <CardContent className="grid gap-3">
                <p className="ds-numeral text-2xl text-fg-primary">{formatUsd(cents, locale)}<span className="ml-1 font-sans text-sm text-fg-muted">{annualPrice ? t('perYear') : t('perMonth')}</span></p>
                {annualPrice && p.annualPriceCents > 0 ? <p className="text-xs text-fg-muted">{t('equivalent', { price: formatUsd(monthlyEquivalent(p.annualPriceCents), locale) })}</p> : null}
                {monthlyOnly ? <p className="text-xs text-fg-muted">{t('monthlyOnly')}</p> : null}
                {p.description ? <p className="text-sm text-fg-muted">{p.description}</p> : null}
                <ul aria-label={t('planIncludes')} className="grid gap-1 text-sm text-fg-default">
                  {includes(p).map((line) => <li key={line}>{line}</li>)}
                </ul>
                {p.kind !== 'FREE' && (!isCurrent || payAgain) ? (
                  <Button variant="primary" disabled={disabled} loading={busyCode === p.code} aria-describedby={blockedReason ? 'billing-plans-blocked' : undefined} onClick={() => onChoose(p.code)}>{t('choose')}</Button>
                ) : null}
              </CardContent>
            </Card>
          );
        })}
        {salesContactUrl ? (
          <Card>
            <CardHeader><CardTitle>{tierTop > 0 ? t('salesTitleN', { n: tierTop }) : t('salesTitle')}</CardTitle><CardDescription>{t('salesBody')}</CardDescription></CardHeader>
            <CardContent><a className={buttonVariants({ variant: 'strong' })} href={salesContactUrl}>{t('salesCta')}</a></CardContent>
          </Card>
        ) : null}
      </div>
    </section>
  );
}
