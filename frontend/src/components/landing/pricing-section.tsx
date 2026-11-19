'use client';
import { ChevronDown } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { RadioGroup } from '@/components/ui';
import { formatUsd, monthlyEquivalent } from '@/lib/billing/money';
import type { PackView, PriceView, PublicPlans, SubscriptionPeriod } from '@/lib/billing/types';
import { cn } from '@/lib/utils/cn';
import { FocusLink } from './landing-nav';
import { BODY, H2, PANEL, SECTION, WRAP } from './tokens';

const BUTTON = 'inline-flex h-control-lg w-full items-center justify-center rounded-lg px-6 text-sm font-medium transition-[color,background-color,transform] duration-150 ease-out-strong focus-visible:focus-ring active:scale-[0.98]';

/**
 * Sección «Precios» con los planes reales del backend (modelo v2, ADR-0101): un solo eje (usuarios activos), todo incluido con cupos,
 * venta de membresías en cualquier plan, paquetes que no caducan. Es cliente solo por dos interruptores: mensual/anual y «ver todos los
 * detalles». Los precios (también el anual) y el ahorro salen de los datos del backend; «equivale a X/mes» es solo una ayuda de lectura.
 * Cada tarjeta: nombre, tamaño, precio, cómo se factura, los cupos principales en filas alineadas entre planes y el botón al pie (todos a la
 * misma altura). Debajo, qué significa cada término (usuario activo, consulta de IA, minuto de reunión…) para no esconder condiciones.
 */
export function PricingSection({ plans, locale }: { plans: PublicPlans | null; locale: string }) {
  const t = useTranslations('landing');
  const [period, setPeriod] = useState<SubscriptionPeriod>('MONTHLY');
  const [detail, setDetail] = useState(false);
  if (!plans || plans.plans.length === 0) return null;

  const paid = plans.plans.filter((p) => p.kind !== 'FREE');
  const canToggle = paid.some((p) => p.annualAllowed);
  const annual = canToggle && period === 'ANNUAL';
  const freeMonths = plans.annualFreeMonths ?? 0;
  const discount = canToggle && plans.annualDiscountPct > 0 ? plans.annualDiscountPct : 0;
  const annualLabel = freeMonths > 0 ? t('pricingAnnualFree', { n: freeMonths }) : discount > 0 ? t('pricingAnnualDiscount', { pct: discount }) : '';
  const tierTop = Math.max(0, ...plans.plans.filter((p) => p.kind === 'TIERED').map((p) => p.maxUsers ?? 0));
  const packs = plans.packs?.filter((k) => k.active) ?? [];
  const nf = new Intl.NumberFormat(locale);

  const quota = (n: number | null | undefined, format: (v: number) => string): string => (n === null || n === undefined ? t('valUnlimited') : n === 0 ? t('valNone') : format(n));
  /**
   * Cupos agrupados con título (IA · reuniones y vídeo · ventas y dominio), en el mismo orden en todos los planes para compararlos de un
   * vistazo. Las filas marcadas `more` solo aparecen con «ver todos los detalles».
   */
  const groups = (p: PriceView): { key: string; title: string; rows: { key: string; label: string; value: string; more?: boolean }[] }[] => [
    { key: 'ai', title: t('groupAi'), rows: [
      { key: 'ai', label: t('rowAi'), value: quota(p.aiCallsMonth, (n) => nf.format(n)) },
    ] },
    { key: 'meet', title: t('groupMeet'), rows: [
      { key: 'meet', label: t('rowMeet'), value: quota(p.meetingMinutesMonth, (n) => t('valMinutes', { n: nf.format(n) })) },
      { key: 'rec', label: t('rowRec'), value: quota(p.recordingMinutesMonth, (n) => t('valMinutes', { n: nf.format(n) })), more: true },
      { key: 'video', label: t('rowVideo'), value: quota(p.videoGb, (gb) => t('valGb', { gb: nf.format(gb) })) },
      { key: 'subs', label: t('rowSubs'), value: quota(p.transcriptionMinutesMonth, (n) => t('valMinutes', { n: nf.format(n) })), more: true },
    ] },
    { key: 'sales', title: t('groupSales'), rows: [
      { key: 'commission', label: t('rowCommission'), value: t('valPct', { pct: p.commissionPct }) },
      { key: 'domain', label: t('rowDomain'), value: p.customDomain ? t('valIncluded') : t('valNone') },
    ] },
  ];
  const packLine = (k: PackView) => {
    const main = k.kind === 'AI' ? t('pricingPackAi', { n: k.units }) : t('pricingPackMeeting', { n: k.units });
    const bonus = k.bonusKind === 'RECORDING' && k.bonusUnits ? ` ${t('pricingPackBonusRecording', { n: k.bonusUnits })}` : '';
    return `${main}${bonus}`;
  };
  const defs = [
    { title: t('def1Title'), body: t('def1Body') },
    { title: t('def2Title'), body: t('def2Body') },
    { title: t('def3Title'), body: t('def3Body') },
    { title: t('def4Title'), body: t('def4Body') },
    { title: t('def5Title'), body: freeMonths > 0 ? t('def5Body', { n: freeMonths }) : t('def5BodyPlain') },
    { title: t('def6Title'), body: t('def6Body') },
  ];

  return (
    <section id="precios" aria-labelledby="precios-title" className={cn('scroll-mt-16 border-t border-border-subtle bg-bg-sunken', SECTION)}>
      <div className={`${WRAP} grid gap-9`}>
        <div className="flex flex-wrap items-end justify-between gap-x-12 gap-y-6">
          <div className="grid max-w-3xl gap-4">
            <h2 id="precios-title" className={H2}>{t('pricingHeadline')}</h2>
            <p className={BODY}>{t('pricingSubtitle')}</p>
          </div>
          {canToggle ? (
            <RadioGroup value={period} onValueChange={(v) => setPeriod(v as SubscriptionPeriod)} orientation="horizontal" aria-label={t('pricingPeriodLabel')}
              options={[
                { value: 'MONTHLY', label: t('pricingMonthly') },
                { value: 'ANNUAL', label: annualLabel ? `${t('pricingAnnual')} · ${annualLabel}` : t('pricingAnnual') },
              ]} />
          ) : null}
        </div>

        <div className="grid gap-5 md:grid-cols-2 xl:grid-cols-4">
          {plans.plans.map((p) => {
            const isFree = p.kind === 'FREE';
            const showAnnual = annual && p.annualAllowed && !isFree;
            const monthlyOnly = annual && !p.annualAllowed && !isFree;
            const cents = showAnnual ? p.annualPriceCents : p.monthlyPriceCents;
            const saving = showAnnual ? p.monthlyPriceCents * 12 - p.annualPriceCents : 0;
            return (
              <div key={p.code} data-plan={p.code} className={cn('flex flex-col gap-5 rounded-xl p-6 ring-1 ring-inset', isFree ? 'bg-bg-surface ring-border-default' : 'bg-bg-surface shadow-sm ring-border-default')}>
                <div className="grid gap-1">
                  <h3 className="font-display text-xl font-semibold tracking-tight text-fg-primary">{p.name}</h3>
                  <p className="text-sm font-medium text-fg-link">{p.maxUsers === null ? t('pricingUnlimited') : t('pricingUpTo', { n: nf.format(p.maxUsers) })}</p>
                </div>
                {/* La altura del bloque de precio se reserva para el estado más largo (anual: precio + facturación + ahorro), así las filas y los botones quedan alineados entre planes. */}
                <div className={cn('grid content-start gap-1', annual ? 'min-h-[7.5rem]' : 'min-h-[5.25rem]')}>
                  <p className="text-fg-primary">
                    <span className="font-display text-4xl font-semibold tabular-nums tracking-tighter">{formatUsd(cents, locale)}</span>
                    <span className="ml-2 text-sm text-fg-muted">{showAnnual ? t('pricingPerYear') : t('pricingPerMonth')}</span>
                  </p>
                  {showAnnual && p.annualPriceCents > 0 ? (
                    <>
                      <p className="text-xs text-fg-muted">{t('pricingBilledYear', { price: formatUsd(p.annualPriceCents, locale) })} · {t('pricingEquivalent', { price: formatUsd(monthlyEquivalent(p.annualPriceCents), locale) })}</p>
                      {saving > 0 ? <p className="text-xs font-semibold text-status-success-fg">{t('pricingSave', { amount: formatUsd(saving, locale) })}</p> : null}
                    </>
                  ) : null}
                  {monthlyOnly ? <p className="text-xs text-fg-muted">{t('pricingMonthlyOnlyNote')}</p> : null}
                  {!annual && !isFree ? <p className="text-xs text-fg-muted">{t('pricingMonthlyBilled')}</p> : null}
                </div>
                <div className="grid gap-4 border-t border-border-subtle pt-4 text-sm">
                  {groups(p).map((g) => (
                    <div key={g.key} role="group" aria-label={g.title} className="grid gap-1">
                      <p aria-hidden className="text-xs font-semibold text-fg-primary">{g.title}</p>
                      <dl className="grid">
                        {g.rows.filter((r) => detail || !r.more).map((r) => (
                          <div key={r.key} className="grid grid-cols-[minmax(0,1fr)_auto] items-baseline gap-4 border-b border-border-subtle py-2 last:border-b-0">
                            <dt className="text-fg-muted">{r.label}</dt>
                            <dd className="text-right font-medium tabular-nums text-fg-primary">{r.value}</dd>
                          </div>
                        ))}
                      </dl>
                    </div>
                  ))}
                </div>
                <FocusLink className={cn(BUTTON, 'mt-auto', isFree ? 'bg-accent text-fg-on-brand hover:bg-accent-hover' : 'bg-bg-surface text-fg-primary ring-1 ring-inset ring-border-default hover:bg-fill-subtle')}>
                  {isFree ? t('pricingCta') : t('pricingCtaPlan', { name: p.name })}
                </FocusLink>
              </div>
            );
          })}
        </div>

        <p className="-mt-3 text-sm text-fg-muted">{t('pricingStartNote')}</p>

        <button type="button" aria-expanded={detail} onClick={() => setDetail((v) => !v)}
          className="inline-flex min-h-control items-center gap-3 justify-self-start rounded-md px-2 text-sm font-medium text-fg-link hover:text-fg-link-hover focus-visible:focus-ring">
          {detail ? t('pricingDetailHide') : t('pricingDetailShow')}
          <ChevronDown aria-hidden className={cn('size-icon transition-transform duration-200 ease-out', detail && 'rotate-180')} />
        </button>

        <div className={cn(PANEL, 'grid gap-6 p-7 sm:p-9')}>
          <h3 className="font-display text-xl font-semibold tracking-tight text-fg-primary">{t('defTitle')}</h3>
          <dl className="grid gap-x-9 gap-y-6 sm:grid-cols-2 lg:grid-cols-3">
            {defs.map((d) => (
              <div key={d.title} className="grid content-start gap-1">
                <dt className="text-sm font-semibold text-fg-primary">{d.title}</dt>
                <dd className="text-sm leading-relaxed text-fg-muted text-pretty">{d.body}</dd>
              </div>
            ))}
          </dl>
        </div>

        {packs.length > 0 ? (
          <div className="flex flex-wrap items-start justify-between gap-x-8 gap-y-5 rounded-xl bg-bg-surface p-7 ring-1 ring-inset ring-border-subtle">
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

        {plans.salesContactUrl ? (
          <div className="flex flex-wrap items-center justify-between gap-x-8 gap-y-5 border-t border-border-default pt-7">
            <div className="grid gap-1">
              <h3 className="text-lg font-semibold tracking-tight text-fg-primary">{tierTop > 0 ? t('pricingSalesTitle', { n: tierTop }) : t('pricingSalesTitleGeneric')}</h3>
              <p className="text-sm text-fg-muted">{t('pricingSalesBody')}</p>
            </div>
            <a href={plans.salesContactUrl} className={cn(BUTTON, 'w-auto bg-bg-surface text-fg-primary ring-1 ring-inset ring-border-default hover:bg-fill-subtle')}>{t('pricingSalesCta')}</a>
          </div>
        ) : null}
      </div>
    </section>
  );
}
