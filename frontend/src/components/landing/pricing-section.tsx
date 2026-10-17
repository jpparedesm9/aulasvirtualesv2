'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { RadioGroup } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PublicPlans, SubscriptionPeriod } from '@/lib/billing/types';
import { cn } from '@/lib/utils/cn';
import { FocusLink } from './landing-nav';

const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';
const H2 = 'font-display text-3xl font-semibold leading-[1.05] tracking-tighter text-fg-primary text-balance sm:text-4xl lg:text-5xl';
const BUTTON = 'inline-flex h-control-lg items-center justify-center rounded-lg px-8 text-sm font-medium transition-[color,background-color,transform] duration-150 ease-out-strong focus-visible:focus-ring active:scale-[0.98]';

/**
 * Sección «Precios» del apex con los planes reales del backend. Es cliente solo por el conmutador mensual/anual.
 * Los precios (también el anual) vienen del backend: «equivale a X/mes» es solo una ayuda de lectura.
 * El plan gratuito se distingue de los de pago (fondo hundido, botón secundario): es por donde se empieza.
 */
export function PricingSection({ plans, locale }: { plans: PublicPlans | null; locale: string }) {
  const t = useTranslations('landing');
  const [period, setPeriod] = useState<SubscriptionPeriod>('MONTHLY');
  if (!plans || plans.plans.length === 0) return null;

  const paid = plans.plans.filter((p) => p.kind !== 'FREE');
  const free = plans.plans.find((p) => p.kind === 'FREE' && p.maxUsers !== null);
  const canToggle = paid.some((p) => p.annualAllowed);
  const annual = canToggle && period === 'ANNUAL';
  const discount = canToggle && plans.annualDiscountPct > 0 ? plans.annualDiscountPct : 0;
  const tierTop = Math.max(0, ...plans.plans.filter((p) => p.kind === 'TIERED').map((p) => p.maxUsers ?? 0));
  const intro = [
    free ? t('pricingFree', { n: free.maxUsers ?? 0 }) : null,
    paid.length > 0 ? t('pricingPaid') : null,
    discount > 0 ? t('pricingDiscount', { pct: discount }) : null,
  ].filter(Boolean).join(' ');

  return (
    <section id="precios" aria-labelledby="precios-title" className="scroll-mt-16 border-t border-border-subtle py-12 lg:py-13">
      <div className={`${WRAP} grid gap-10`}>
        <div className="flex flex-wrap items-end justify-between gap-x-12 gap-y-6">
          <div className="grid max-w-2xl gap-4">
            <h2 id="precios-title" className={H2}>{t('pricingTitle')}</h2>
            {intro ? <p className="text-base leading-relaxed text-fg-muted text-pretty">{intro}</p> : null}
          </div>
          {canToggle ? (
            <RadioGroup value={period} onValueChange={(v) => setPeriod(v as SubscriptionPeriod)} orientation="horizontal" aria-label={t('pricingPeriodLabel')}
              options={[
                { value: 'MONTHLY', label: t('pricingMonthly') },
                { value: 'ANNUAL', label: discount > 0 ? `${t('pricingAnnual')} ${t('pricingAnnualDiscount', { pct: discount })}` : t('pricingAnnual') },
              ]} />
          ) : null}
        </div>

        <div className="grid gap-5 sm:grid-cols-2 lg:grid-cols-4">
          {plans.plans.map((p) => {
            const isFree = p.kind === 'FREE';
            const showAnnual = annual && p.annualAllowed && !isFree;
            const monthlyOnly = annual && !p.annualAllowed && !isFree;
            const cents = showAnnual ? p.annualPriceCents : p.monthlyPriceCents;
            return (
              <div key={p.code} data-plan={p.code}
                className={cn('grid content-start gap-6 rounded-xl p-8 ring-1 ring-inset', isFree ? 'bg-bg-sunken ring-border-subtle' : 'bg-bg-surface shadow-sm ring-border-default')}>
                <div className="grid gap-1">
                  <h3 className="font-display text-2xl font-semibold tracking-tight text-fg-primary">{p.name}</h3>
                  <p className="text-sm text-fg-muted">{p.maxUsers === null ? t('pricingUnlimited') : t('pricingUpTo', { n: p.maxUsers })}</p>
                </div>
                <div className="grid gap-1">
                  <p className="text-fg-primary">
                    <span className="font-display text-4xl font-semibold tabular-nums tracking-tighter">{formatUsd(cents, locale)}</span>
                    <span className="ml-2 text-sm text-fg-muted">{showAnnual ? t('pricingPerYear') : t('pricingPerMonth')}</span>
                  </p>
                  {showAnnual && p.annualPriceCents > 0 ? <p className="text-xs text-fg-muted">{t('pricingEquivalent', { price: formatUsd(monthlyEquivalent(p.annualPriceCents), locale) })}</p> : null}
                  {monthlyOnly ? <p className="text-xs text-fg-muted">{t('pricingMonthlyOnly')}</p> : null}
                </div>
                <div className="grid gap-2 border-t border-border-subtle pt-5">
                  <p className="text-sm font-medium text-fg-default">{isFree ? t('pricingNoAi') : t('pricingIncludesAi')}</p>
                  {p.description ? <p className="text-sm leading-relaxed text-fg-muted text-pretty">{p.description}</p> : null}
                </div>
                <FocusLink className={`${BUTTON} mt-auto ${isFree ? 'bg-accent text-fg-on-brand hover:bg-accent-hover' : 'bg-bg-surface text-fg-primary ring-1 ring-inset ring-border-default hover:bg-fill-subtle'}`}>{isFree ? t('pricingCta') : t('pricingCtaPlan', { name: p.name })}</FocusLink>
              </div>
            );
          })}
        </div>

        {plans.salesContactUrl ? (
          <div className="flex flex-wrap items-center justify-between gap-x-8 gap-y-5 border-t border-border-default pt-7">
            <div className="grid gap-1">
              <h3 className="text-lg font-semibold tracking-tight text-fg-primary">{tierTop > 0 ? t('pricingSalesTitle', { n: tierTop }) : t('pricingSalesTitleGeneric')}</h3>
              <p className="text-sm text-fg-muted">{t('pricingSalesBody')}</p>
            </div>
            <a href={plans.salesContactUrl} className={`${BUTTON} bg-bg-surface text-fg-primary ring-1 ring-inset ring-border-default hover:bg-fill-subtle`}>{t('pricingSalesCta')}</a>
          </div>
        ) : null}
      </div>
    </section>
  );
}
