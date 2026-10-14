'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { RadioGroup } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PublicPlans, SubscriptionPeriod } from '@/lib/billing/types';
import { FocusLink } from './landing-nav';

const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';
const H2 = 'font-display text-3xl font-semibold leading-[1.1] tracking-tighter text-fg-primary text-balance sm:text-4xl lg:text-5xl';
const CARD = 'grid content-start gap-5 rounded-xl bg-bg-surface p-8 shadow-sm ring-1 ring-inset ring-border-subtle';
const BUTTON = 'inline-flex h-control-lg items-center justify-center rounded-lg px-8 text-sm font-medium transition-colors focus-visible:focus-ring active:scale-[0.97]';

/**
 * Sección «Precios» del apex con los planes reales del backend. Es cliente solo por el conmutador mensual/anual.
 * Los precios (también el anual) vienen del backend: «equivale a X/mes» es solo una ayuda de lectura.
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
    <section id="precios" aria-labelledby="precios-title" className="scroll-mt-16 py-12 lg:py-13">
      <div className={`${WRAP} grid gap-9`}>
        <div className="flex flex-wrap items-end justify-between gap-x-12 gap-y-6">
          <div className="grid max-w-2xl gap-3">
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
              <div key={p.code} data-plan={p.code} className={CARD}>
                <div className="grid gap-1">
                  <h3 className="text-xl font-semibold tracking-tight text-fg-primary">{p.name}</h3>
                  <p className="text-sm text-fg-muted">{p.maxUsers === null ? t('pricingUnlimited') : t('pricingUpTo', { n: p.maxUsers })}</p>
                </div>
                <div className="grid gap-1">
                  <p className="font-display text-4xl font-semibold tracking-tighter text-fg-primary">
                    <span>{formatUsd(cents, locale)}</span>
                    <span className="ml-1 font-sans text-sm font-normal tracking-normal text-fg-muted">{showAnnual ? t('pricingPerYear') : t('pricingPerMonth')}</span>
                  </p>
                  {showAnnual && p.annualPriceCents > 0 ? <p className="text-xs text-fg-muted">{t('pricingEquivalent', { price: formatUsd(monthlyEquivalent(p.annualPriceCents), locale) })}</p> : null}
                  {monthlyOnly ? <p className="text-xs text-fg-muted">{t('pricingMonthlyOnly')}</p> : null}
                </div>
                <p className="text-sm font-medium text-fg-default">{isFree ? t('pricingNoAi') : t('pricingIncludesAi')}</p>
                {p.description ? <p className="text-sm leading-relaxed text-fg-muted text-pretty">{p.description}</p> : null}
                <FocusLink className={`${BUTTON} mt-auto ${isFree ? 'bg-fill-subtle text-fg-primary hover:bg-fill-subtle-hover' : 'bg-fill-strong text-fg-on-strong hover:bg-fill-strong-hover'}`}>{t('pricingCta')}</FocusLink>
              </div>
            );
          })}

          {plans.salesContactUrl ? (
            <div className={CARD}>
              <div className="grid gap-1">
                <h3 className="text-xl font-semibold tracking-tight text-fg-primary">{tierTop > 0 ? t('pricingSalesTitle', { n: tierTop }) : t('pricingSalesTitleGeneric')}</h3>
                <p className="text-sm text-fg-muted">{t('pricingSalesBody')}</p>
              </div>
              <a href={plans.salesContactUrl} className={`${BUTTON} mt-auto bg-fill-strong text-fg-on-strong hover:bg-fill-strong-hover`}>{t('pricingSalesCta')}</a>
            </div>
          ) : null}
        </div>
      </div>
    </section>
  );
}
