'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { RadioGroup } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PackView, PriceView, PublicPlans, SubscriptionPeriod } from '@/lib/billing/types';
import { cn } from '@/lib/utils/cn';
import { FocusLink } from './landing-nav';

const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';
const H2 = 'font-display text-3xl font-semibold leading-[1.05] tracking-tighter text-fg-primary text-balance sm:text-4xl lg:text-5xl';
const BUTTON = 'inline-flex h-control-lg items-center justify-center rounded-lg px-8 text-sm font-medium transition-[color,background-color,transform] duration-150 ease-out-strong focus-visible:focus-ring active:scale-[0.98]';

/**
 * Sección «Precios» del apex con los planes reales del backend (modelo v2, ADR-0101): un solo eje (usuarios activos al mes), todo incluido
 * con cupos, venta en cualquier plan, paquetes que no caducan y tres preguntas frecuentes. Es cliente solo por el conmutador mensual/anual.
 * Los precios (también el anual) vienen del backend: «equivale a X/mes» es solo una ayuda de lectura.
 */
export function PricingSection({ plans, locale }: { plans: PublicPlans | null; locale: string }) {
  const t = useTranslations('landing');
  const [period, setPeriod] = useState<SubscriptionPeriod>('MONTHLY');
  if (!plans || plans.plans.length === 0) return null;

  const paid = plans.plans.filter((p) => p.kind !== 'FREE');
  const canToggle = paid.some((p) => p.annualAllowed);
  const annual = canToggle && period === 'ANNUAL';
  const freeMonths = plans.annualFreeMonths ?? 0;
  const discount = canToggle && plans.annualDiscountPct > 0 ? plans.annualDiscountPct : 0;
  const annualLabel = freeMonths > 0 ? t('pricingAnnualFree', { n: freeMonths }) : discount > 0 ? t('pricingAnnualDiscount', { pct: discount }) : '';
  const tierTop = Math.max(0, ...plans.plans.filter((p) => p.kind === 'TIERED').map((p) => p.maxUsers ?? 0));
  const packs = plans.packs?.filter((k) => k.active) ?? [];

  /** Lo que incluye cada plan, en el orden fijo de la spec: usuarios, IA, reuniones, grabación, transcripción, vídeo, comisión, dominio. */
  const includes = (p: PriceView): string[] => [
    p.maxUsers === null ? t('pricingUnlimited') : t('pricingActiveUsers', { n: p.maxUsers }),
    p.aiCallsMonth === 0 ? t('pricingNoAi') : p.aiCallsMonth === null ? t('pricingAiUnlimited') : t('pricingAiCalls', { n: p.aiCallsMonth }),
    p.meetingMinutesMonth === null ? t('pricingMeetingsUnlimited') : t('pricingMeetings', { n: p.meetingMinutesMonth }),
    ...(p.recordingMinutesMonth ? [t('pricingRecording', { n: p.recordingMinutesMonth })] : []),
    ...(p.transcriptionMinutesMonth ? [t('pricingTranscription', { n: p.transcriptionMinutesMonth })] : []),
    p.videoGb === null ? t('pricingVideoUnlimited') : t('pricingVideo', { gb: p.videoGb }),
    t('pricingCommission', { pct: p.commissionPct }),
    ...(p.customDomain ? [t('pricingCustomDomain')] : []),
  ];
  const packLine = (k: PackView) => {
    const main = k.kind === 'AI' ? t('pricingPackAi', { n: k.units }) : t('pricingPackMeeting', { n: k.units });
    const bonus = k.bonusKind === 'RECORDING' && k.bonusUnits ? ` ${t('pricingPackBonusRecording', { n: k.bonusUnits })}` : '';
    return `${main}${bonus}`;
  };
  const faq = [1, 2, 3] as const;

  return (
    <section id="precios" aria-labelledby="precios-title" className="scroll-mt-16 border-t border-border-subtle py-12 lg:py-13">
      <div className={`${WRAP} grid gap-10`}>
        <div className="flex flex-wrap items-end justify-between gap-x-12 gap-y-6">
          <div className="grid max-w-3xl gap-4">
            <h2 id="precios-title" className={H2}>{t('pricingHeadline')}</h2>
            <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('pricingSubtitle')}</p>
          </div>
          {canToggle ? (
            <RadioGroup value={period} onValueChange={(v) => setPeriod(v as SubscriptionPeriod)} orientation="horizontal" aria-label={t('pricingPeriodLabel')}
              options={[
                { value: 'MONTHLY', label: t('pricingMonthly') },
                { value: 'ANNUAL', label: annualLabel ? `${t('pricingAnnual')} · ${annualLabel}` : t('pricingAnnual') },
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
                <ul className="grid gap-2 border-t border-border-subtle pt-5 text-sm leading-relaxed text-fg-default">
                  {includes(p).map((line) => <li key={line}>{line}</li>)}
                </ul>
                {p.description ? <p className="text-sm leading-relaxed text-fg-muted text-pretty">{p.description}</p> : null}
                <FocusLink className={`${BUTTON} mt-auto ${isFree ? 'bg-accent text-fg-on-brand hover:bg-accent-hover' : 'bg-bg-surface text-fg-primary ring-1 ring-inset ring-border-default hover:bg-fill-subtle'}`}>{isFree ? t('pricingCta') : t('pricingCtaPlan', { name: p.name })}</FocusLink>
              </div>
            );
          })}
        </div>

        {packs.length > 0 ? (
          <div className="flex flex-wrap items-start justify-between gap-x-8 gap-y-5 rounded-xl bg-bg-sunken p-8 ring-1 ring-inset ring-border-subtle">
            <div className="grid gap-1">
              <h3 className="text-lg font-semibold tracking-tight text-fg-primary">{t('pricingPacksTitle')}</h3>
              <p className="text-sm text-fg-muted">{t('pricingPacksBody')}</p>
            </div>
            <ul className="grid gap-2 text-sm text-fg-default">
              {packs.map((k) => (
                <li key={k.code} data-pack={k.code}><span className="font-semibold tabular-nums text-fg-primary">{formatUsd(k.priceCents, locale)}</span> · {packLine(k)}</li>
              ))}
            </ul>
          </div>
        ) : null}

        <div className="grid gap-6">
          <h3 className="text-lg font-semibold tracking-tight text-fg-primary">{t('pricingFaqTitle')}</h3>
          <dl className="grid gap-6 sm:grid-cols-3">
            {faq.map((n) => (
              <div key={n} className="grid gap-2">
                <dt className="text-sm font-semibold text-fg-primary">{t(`pricingFaq${n}Q`)}</dt>
                <dd className="text-sm leading-relaxed text-fg-muted text-pretty">{t(`pricingFaq${n}A`)}</dd>
              </div>
            ))}
          </dl>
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
