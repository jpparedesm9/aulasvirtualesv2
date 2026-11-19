import { useTranslations } from 'next-intl';
import { formatUsd } from '@/lib/billing/money';
import { cn } from '@/lib/utils/cn';
import { CategoryTree, Fragment } from './ui-fragment';
import { CHIP, H2, H3, SECTION, WRAP } from './tokens';

/** Texto de un grupo de funciones: titular de beneficio y una frase. */
function Copy({ title, body }: { title: string; body: string }) {
  return (
    <div className="grid max-w-md content-start gap-3">
      <h3 className={H3}>{title}</h3>
      <p className="text-base leading-relaxed text-fg-muted text-pretty">{body}</p>
    </div>
  );
}

/**
 * Funcionalidades en cinco grupos, cada uno con una pieza distinta de la interfaz (secciones de un curso, métodos de matrícula, clase en
 * vivo con su grabación, árbol de categorías y desglose de una venta). Las piezas son ilustraciones con datos de muestra. Los grupos
 * siguen el orden en que una institución trabaja: crear, matricular, enseñar, organizar y vender.
 */
export function FeaturesSection({ locale, commissionPct }: { locale: string; commissionPct: number }) {
  const t = useTranslations('landing');
  const sections = [
    { title: t('frag1S1'), chip: t('miniPublished'), tone: 'bg-status-success-soft text-status-success-fg' },
    { title: t('frag1S2'), chip: t('frag1Scheduled'), tone: 'bg-status-info-soft text-status-info-fg' },
    { title: t('frag1S3'), chip: t('miniDraft'), tone: 'bg-fill-subtle text-fg-muted' },
  ];
  const methods = [
    { label: t('frag2Manual'), detail: null, count: 12 },
    { label: t('frag2Key'), detail: 'MAT-2026', count: 118 },
    { label: t('frag2Cohort'), detail: t('frag2CohortName'), count: 32 },
    { label: t('frag2Csv'), detail: t('frag2CsvFile'), count: 250 },
  ];
  // Ejemplo de una venta de 20 USD con la comisión del plan más económico de pago (dato real de los planes) y la tarifa ESTIMADA del
  // procesador (5,40 % + 0,30 USD, la estimación que usa el backend cuando aún no conoce la tarifa real).
  const gross = 2000;
  const commission = Math.round((gross * commissionPct) / 100);
  const fee = Math.round(gross * 0.054) + 30;
  const sale = { gross, commissionPct, commission, fee, net: gross - commission - fee };

  return (
    <section id="funciones" aria-labelledby="feat-title" className={cn('scroll-mt-16', SECTION)}>
      <div className={`${WRAP} grid gap-9`}>
        <h2 id="feat-title" className={`${H2} max-w-3xl`}>{t('featTitle')}</h2>
        <div className="grid grid-cols-[minmax(0,1fr)] gap-6 lg:grid-cols-12">
          <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] content-start gap-8 rounded-2xl bg-accent-soft p-7 sm:p-9 lg:col-span-7">
            <Copy title={t('feat1Title')} body={t('feat1Body')} />
            <Fragment title={t('frag1Course')} aside={t('frag1Aside')}>
              <ul className="grid gap-3">
                {sections.map((s) => (
                  <li key={s.title} className="flex items-center gap-4 rounded-md bg-bg-sunken px-5 py-4">
                    <span className="min-w-0 flex-1 truncate text-sm text-fg-primary">{s.title}</span>
                    <span className={cn(CHIP, s.tone)}>{s.chip}</span>
                  </li>
                ))}
              </ul>
              <ul className="flex flex-wrap gap-x-6 gap-y-3 text-xs text-fg-muted">
                <li>{t('frag1File1')}</li><li>{t('frag1File2')}</li><li>{t('frag1File3')}</li>
              </ul>
            </Fragment>
          </div>

          <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] content-start gap-8 rounded-2xl bg-bg-sunken p-7 ring-1 ring-inset ring-border-subtle sm:p-9 lg:col-span-5">
            <Copy title={t('feat2Title')} body={t('feat2Body')} />
            <Fragment title={t('frag2Title')} aside={t('frag2Aside', { n: methods.reduce((a, m) => a + m.count, 0) })}>
              <ul className="grid">
                {methods.map((m) => (
                  <li key={m.label} className="flex items-center gap-4 border-b border-border-subtle py-4 last:border-b-0">
                    <span className="text-sm text-fg-primary">{m.label}</span>
                    {m.detail ? <span className="truncate text-xs text-fg-muted">{m.detail}</span> : null}
                    <span className="ml-auto font-display text-base font-semibold tabular-nums tracking-tight text-fg-primary">{m.count}</span>
                  </li>
                ))}
              </ul>
            </Fragment>
          </div>

          <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] content-start gap-8 rounded-2xl bg-bg-sunken p-7 ring-1 ring-inset ring-border-subtle sm:p-9 lg:col-span-5">
            <Copy title={t('feat3Title')} body={t('feat3Body')} />
            <Fragment title={t('fragLiveTitle')} aside={t('fragLiveAside')}>
              <div className="grid gap-4 rounded-md bg-bg-sunken p-5">
                <div className="flex items-baseline justify-between gap-4">
                  <span className="text-sm font-medium text-fg-primary">{t('fragLiveWhen')}</span>
                  <span className="text-xs tabular-nums text-fg-muted">{t('fragLiveTime')}</span>
                </div>
                <span className="inline-flex h-control items-center justify-self-start rounded-md bg-accent px-6 text-sm font-medium text-fg-on-brand">{t('fragLiveJoin')}</span>
              </div>
              <div className="flex items-center gap-4 text-sm text-fg-primary">
                <span className="min-w-0 flex-1 truncate">{t('fragLiveRec')}</span>
                <span className={cn(CHIP, 'bg-status-success-soft text-status-success-fg')}>{t('fragLiveRecChip')}</span>
              </div>
            </Fragment>
          </div>

          <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] content-start gap-8 rounded-2xl bg-accent-soft p-7 sm:p-9 lg:col-span-7">
            <Copy title={t('feat4Title')} body={t('feat4Body')} />
            <Fragment title={t('frag3Title')} aside={t('frag3Aside')}>
              <CategoryTree root={t('treeRoot')} rootChip={t('frag3Visible')} mid={t('treeMid')} midChip={t('frag3From')} leaves={[t('treeLeaf1'), t('treeLeaf2'), t('treeLeaf3')]} />
            </Fragment>
          </div>

          <div className="grid min-w-0 grid-cols-[minmax(0,1fr)] items-center gap-8 rounded-2xl bg-bg-sunken p-7 ring-1 ring-inset ring-border-subtle sm:p-9 lg:col-span-12 lg:grid-cols-2 lg:gap-12">
            <Copy title={t('feat5Title')} body={t('feat5Body')} />
            <Fragment title={t('fragSaleTitle')} aside={t('fragSaleAside')}>
              <dl className="grid text-sm">
                <div className="flex items-center justify-between gap-4 border-b border-border-subtle py-3">
                  <dt className="text-fg-primary">{t('fragSaleGross')}</dt><dd className="tabular-nums text-fg-primary">{formatUsd(sale.gross, locale)}</dd>
                </div>
                <div className="flex items-center justify-between gap-4 border-b border-border-subtle py-3">
                  <dt className="text-fg-muted">{t('fragSaleCommission', { pct: sale.commissionPct })}</dt><dd className="tabular-nums text-fg-muted">−{formatUsd(sale.commission, locale)}</dd>
                </div>
                <div className="flex items-center justify-between gap-4 border-b border-border-subtle py-3">
                  <dt className="text-fg-muted">{t('fragSaleFee')}</dt><dd className="tabular-nums text-fg-muted">−{formatUsd(sale.fee, locale)}</dd>
                </div>
                <div className="flex items-center justify-between gap-4 pt-3">
                  <dt className="font-semibold text-fg-primary">{t('fragSaleNet')}</dt><dd className="font-display text-lg font-semibold tabular-nums text-fg-primary">{formatUsd(sale.net, locale)}</dd>
                </div>
              </dl>
            </Fragment>
          </div>
        </div>
        <p className="text-xs text-fg-muted">{t('sampleNote')}</p>
      </div>
    </section>
  );
}
