'use client';
import { useLocale, useTranslations } from 'next-intl';
import { Badge, Button, buttonVariants, Card, CardContent, CardDescription, CardHeader, CardTitle, RadioGroup } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PriceView, SubscriptionPeriod, SubscriptionSource } from '@/lib/billing/types';

export interface PlanGridProps {
  plans: PriceView[];
  annualDiscountPct: number;
  /** Código del plan que rige hoy (`FREE` sin suscripción vigente). */
  currentCode: string;
  currentPeriod: SubscriptionPeriod | null;
  /** Origen del plan vigente. Con cupón o asignación manual no hay cobro en curso: su tarjeta se marca pero «Elegir» sigue activo (pagar después del regalo). */
  currentSource?: SubscriptionSource | null;
  period: SubscriptionPeriod;
  onPeriod: (p: SubscriptionPeriod) => void;
  onChoose: (code: string) => void;
  /** Plan cuyo checkout está en curso. */
  busyCode: string | null;
  paypalConfigured: boolean;
  salesContactUrl: string | null;
  /** Si hay motivo, «Elegir» queda deshabilitado en todos los planes y el motivo se muestra (p. ej. ya hay un cambio programado). */
  blockedReason?: string | null;
}

/** Cuadrícula de planes con conmutador mensual/anual. El plan gratuito nunca tiene botón (se llega cancelando). Los precios vienen del backend. */
export function PlanGrid({ plans, annualDiscountPct, currentCode, currentPeriod, currentSource = null, period, onPeriod, onChoose, busyCode, paypalConfigured, salesContactUrl, blockedReason = null }: PlanGridProps) {
  const t = useTranslations('admin.billing');
  const locale = useLocale();
  const annual = period === 'ANNUAL';
  return (
    <section className="grid gap-6" aria-labelledby="billing-plans-title">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h2 id="billing-plans-title" className="text-lg font-semibold text-fg-primary">{t('plansTitle')}</h2>
        <RadioGroup value={period} onValueChange={(v) => onPeriod(v as SubscriptionPeriod)} orientation="horizontal" aria-label={t('periodLabel')}
          options={[
            { value: 'MONTHLY', label: t('monthly') },
            { value: 'ANNUAL', label: `${t('annual')} ${t('annualDiscount', { pct: annualDiscountPct })}` },
          ]} />
      </div>
      {!paypalConfigured ? <p className="text-sm text-fg-muted">{t('paypalNotConfigured')}</p> : null}
      {blockedReason ? <p id="billing-plans-blocked" className="text-sm text-fg-muted">{blockedReason}</p> : null}
      <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
        {plans.map((p) => {
          const annualPrice = annual && p.annualAllowed;
          const monthlyOnly = annual && !p.annualAllowed;
          const cents = annualPrice ? p.annualPriceCents : p.monthlyPriceCents;
          const isCurrent = p.code === currentCode && (p.kind === 'FREE' || currentPeriod === null || currentPeriod === period || monthlyOnly);
          const gift = isCurrent && (currentSource === 'COUPON' || currentSource === 'MANUAL');
          const disabled = !paypalConfigured || monthlyOnly || blockedReason !== null || busyCode !== null;
          return (
            <Card key={p.code} data-plan={p.code} data-current={isCurrent || undefined}>
              <CardHeader>
                <div className="flex items-center justify-between gap-3">
                  <CardTitle>{p.name}</CardTitle>
                  {isCurrent ? <Badge tone="accent">{currentSource === 'COUPON' ? t('currentCoupon') : currentSource === 'MANUAL' ? t('currentManual') : t('current')}</Badge> : null}
                </div>
                <CardDescription>{p.maxUsers === null ? t('unlimitedUsers') : t('upTo', { n: p.maxUsers })} · {p.kind === 'FREE' ? t('noAi') : t('includesAi')}</CardDescription>
              </CardHeader>
              <CardContent className="grid gap-3">
                <p className="ds-numeral text-2xl text-fg-primary">{formatUsd(cents, locale)}<span className="ml-1 font-sans text-sm text-fg-muted">{annualPrice ? t('perYear') : t('perMonth')}</span></p>
                {annualPrice && p.annualPriceCents > 0 ? <p className="text-xs text-fg-muted">{t('equivalent', { price: formatUsd(monthlyEquivalent(p.annualPriceCents), locale) })}</p> : null}
                {monthlyOnly ? <p className="text-xs text-fg-muted">{t('monthlyOnly')}</p> : null}
                {p.description ? <p className="text-sm text-fg-muted">{p.description}</p> : null}
                {p.kind !== 'FREE' && (!isCurrent || gift) ? (
                  <Button variant="primary" disabled={disabled} loading={busyCode === p.code} aria-describedby={blockedReason ? 'billing-plans-blocked' : undefined} onClick={() => onChoose(p.code)}>{t('choose')}</Button>
                ) : null}
              </CardContent>
            </Card>
          );
        })}
        {salesContactUrl ? (
          <Card>
            <CardHeader><CardTitle>{t('salesTitle')}</CardTitle><CardDescription>{t('salesBody')}</CardDescription></CardHeader>
            <CardContent><a className={buttonVariants({ variant: 'strong' })} href={salesContactUrl}>{t('salesCta')}</a></CardContent>
          </Card>
        ) : null}
      </div>
    </section>
  );
}
