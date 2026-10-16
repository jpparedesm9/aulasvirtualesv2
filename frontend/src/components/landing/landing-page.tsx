import { ChevronDown } from 'lucide-react';
import type { ReactNode } from 'react';
import { getTranslations } from 'next-intl/server';
import { DirectorySection } from './directory-section';
import { HeroStudio } from './hero-studio';
import { InstitutionFinder } from './institution-finder';
import { LandingNav, LocaleButtons } from './landing-nav';
import { PricingSection } from './pricing-section';
import { ProofStrip } from './proof-strip';
import { QuickStart } from './quick-start';
import { SegmentsTabs } from './segments-tabs';
import { formatUsd } from '@/lib/billing/money';
import type { PublicPlans } from '@/lib/billing/types';
import type { DirectoryResult } from '@/lib/landing/server';
import { CONTACT_EMAIL, LANDING_IMAGES, TESTIMONIAL, type Photo } from '@/lib/landing/media';
import { cn } from '@/lib/utils/cn';

interface Props {
  baseDomain: string;
  directory: DirectoryResult;
  /** Planes públicos (`GET /api/public/plans`); null si no hay o no se pudieron leer: la sección de precios cae al contacto. */
  plans: PublicPlans | null;
  /** Idioma de la persona, para dar formato a los importes. */
  locale: string;
  /** Enlace «Acceso de plataforma» (o null si no debe mostrarse). */
  accessHref: string | null;
}

export const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';
/** Titulares de sección: la voz serif de la landing (Fraunces), distinta de la interfaz de la app. */
export const H2 = 'font-serif text-3xl font-medium leading-[1.08] tracking-tight text-fg-primary text-balance sm:text-4xl lg:text-5xl';
const H3 = 'font-serif text-2xl font-medium leading-tight tracking-tight text-fg-primary text-balance sm:text-3xl';
const CHIP = 'shrink-0 rounded-full px-4 py-1 text-2xs font-medium';
const SECTION = 'py-12 lg:py-13';

/** Imagen con proporción fija; si no hay imagen devuelve null para que el bloque pase a su versión de solo texto. */
function Shot({ photo, ratio, alt = '', className = '' }: { photo: Photo | null; ratio: string; alt?: string; className?: string }) {
  if (!photo) return null;
  return (
    <div className={`overflow-hidden bg-fill-subtle ${ratio} ${className}`}>
      <img src={photo.src} alt={alt} width={photo.width} height={photo.height} loading="lazy" className="size-full object-cover" />
    </div>
  );
}

/** Marco de los fragmentos de interfaz de «Funciones»: una pieza real de la app en pequeño, no una captura. */
function Fragment({ title, aside, children }: { title: string; aside?: string; children: ReactNode }) {
  return (
    <div aria-hidden className="grid gap-4 rounded-xl bg-bg-surface p-6 shadow-md ring-1 ring-inset ring-border-subtle">
      <div className="flex items-baseline justify-between gap-4 border-b border-border-subtle pb-4">
        <span className="truncate text-sm font-semibold text-fg-primary">{title}</span>
        {aside ? <span className="shrink-0 text-xs text-fg-muted">{aside}</span> : null}
      </div>
      {children}
    </div>
  );
}

/** Landing del apex (aulasvirtuales.cloud): punto de entrada para crear una institución. Mobile-first; solo tokens del sistema de diseño. */
export async function LandingPage({ baseDomain, directory, plans, locale, accessHref }: Props) {
  const t = await getTranslations('landing');
  const tp = await getTranslations('platform');
  const showDirectory = directory.enabled || directory.error;
  const I = LANDING_IMAGES;
  const hasPlans = (plans?.plans.length ?? 0) > 0;
  const showPricing = hasPlans || CONTACT_EMAIL !== null;

  const links = [
    { href: '#como-funciona', label: t('navHow') },
    { href: '#funciones', label: t('navFeatures') },
    ...(showDirectory ? [{ href: '#instituciones', label: t('navInstitutions') }] : []),
    ...(showPricing ? [{ href: '#precios', label: t('navPricing') }] : []),
  ];

  const steps = [
    { n: 1, time: t('step1Time'), title: t('step1Title'), body: t('step1Body') },
    { n: 2, time: t('step2Time'), title: t('step2Title'), body: t('step2Body') },
    { n: 3, time: t('step3Time'), title: t('step3Title'), body: t('step3Body') },
  ];
  const trust = ['trust1', 'trust2', 'trust3', 'trust4'] as const;
  const faqs = ['1', '2', '3', '4', '5', '6'] as const;
  const mailto = CONTACT_EMAIL ? `mailto:${CONTACT_EMAIL}?subject=${encodeURIComponent(t('priceMailSubject'))}` : null;

  // Datos reales de los planes para la nota del hero y para «¿Cuánto cuesta?»; sin planes, un texto general veraz.
  const freePlan = plans?.plans.find((p) => p.kind === 'FREE' && p.maxUsers !== null);
  const paidPlans = (plans?.plans ?? []).filter((p) => p.kind !== 'FREE' && p.monthlyPriceCents > 0);
  const cheapest = paidPlans.length > 0 ? Math.min(...paidPlans.map((p) => p.monthlyPriceCents)) : null;
  const priceAnswer = freePlan && cheapest !== null
    ? t('a6', { free: freePlan.maxUsers ?? 0, price: formatUsd(cheapest, locale) })
    : CONTACT_EMAIL ? t('a6Contact') : t('a6NoContact');
  const heroNote = freePlan ? t('heroNoteFree', { n: freePlan.maxUsers ?? 0 }) : t('heroNote');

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

  return (
    <div className="min-h-dvh overflow-x-clip bg-bg-app text-fg-default">
      <LandingNav links={links} />

      <main id="top">
        {/* HERO: titular, lanzador y el campus de muestra */}
        <section id="crear" className="scroll-mt-16 pb-12 pt-10 lg:pb-13 lg:pt-12">
          <div className={WRAP}>
            <HeroStudio
              baseDomain={baseDomain}
              directoryEnabled={directory.enabled}
              cover={I.previewCover}
              note={heroNote}
              intro={(
                <div className="grid gap-6">
                  <h1 className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both font-serif text-4xl font-medium leading-[1.04] tracking-tight text-fg-primary text-balance duration-500 sm:text-5xl lg:text-6xl">{t('heroTitle')}</h1>
                  <p className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both max-w-[44ch] text-lg leading-relaxed text-fg-muted text-pretty delay-100 duration-500">{t('heroSub')}</p>
                </div>
              )}
            />
          </div>
        </section>

        {/* PRUEBA: quién enseña ya aquí (solo con directorio y con instituciones) */}
        {directory.enabled && directory.items.length > 0 ? (
          <section className="border-y border-border-subtle">
            <div className={`${WRAP} py-7`}><ProofStrip items={directory.items} /></div>
          </section>
        ) : null}

        {/* CÓMO FUNCIONA: una secuencia real, como línea de tiempo */}
        <section id="como-funciona" className={`scroll-mt-16 ${SECTION}`}>
          <div className={`${WRAP} grid gap-10`}>
            <div className="grid max-w-2xl gap-4">
              <h2 className={H2}>{t('howTitle')}</h2>
              <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('howText')}</p>
            </div>
            <ol className="grid gap-x-8 gap-y-9 md:grid-cols-3">
              {steps.map((s, i) => (
                <li key={s.n} className="relative grid content-start gap-4 pt-7">
                  {/* Línea de tiempo: la regla y el punto; la regla sigue hasta el paso siguiente. */}
                  <span aria-hidden className={cn('absolute left-0 top-2 h-px bg-border-default', i === steps.length - 1 ? 'w-6' : 'right-0 md:-right-8')} />
                  <span aria-hidden className="absolute left-0 top-0 size-4 rounded-full bg-accent ring-4 ring-bg-app" />
                  <div className="flex items-baseline gap-4">
                    <span className="font-serif text-3xl font-medium leading-none tracking-tight text-fg-primary">{s.time}</span>
                    <span className="text-sm text-fg-subtle">{t('stepLabel', { n: s.n })}</span>
                  </div>
                  <h3 className="text-lg font-semibold tracking-tight text-fg-primary">{s.title}</h3>
                  <p className="max-w-[40ch] text-base leading-relaxed text-fg-muted text-pretty">{s.body}</p>
                </li>
              ))}
            </ol>
          </div>
        </section>

        {/* FUNCIONES: tres fragmentos de la interfaz real */}
        <section id="funciones" className="scroll-mt-16 border-y border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid gap-11 ${SECTION} lg:gap-12`}>
            <h2 className={`${H2} max-w-3xl`}>{t('benTitle')}</h2>

            <div className="grid items-center gap-8 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] lg:gap-13">
              <div className="grid max-w-xl content-start gap-5">
                <h3 className={H3}>{t('ben1Title')}</h3>
                <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('ben1Body')}</p>
              </div>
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

            <div className="grid items-center gap-8 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)] lg:gap-13">
              <div className="grid max-w-xl content-start gap-5 lg:order-2">
                <h3 className={H3}>{t('ben2Title')}</h3>
                <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('ben2Body')}</p>
              </div>
              <Fragment title={t('frag2Title')} aside={t('frag2Aside', { n: methods.reduce((a, m) => a + m.count, 0) })}>
                <ul className="grid">
                  {methods.map((m) => (
                    <li key={m.label} className="flex items-center gap-4 border-b border-border-subtle py-4 last:border-b-0">
                      <span className="text-sm text-fg-primary">{m.label}</span>
                      {m.detail ? <span className="truncate text-xs text-fg-muted">{m.detail}</span> : null}
                      <span className="ml-auto ds-numeral text-base text-fg-primary">{m.count}</span>
                    </li>
                  ))}
                </ul>
              </Fragment>
            </div>

            <div className="grid items-center gap-8 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] lg:gap-13">
              <div className="grid max-w-xl content-start gap-5">
                <h3 className={H3}>{t('ben3Title')}</h3>
                <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('ben3Body')}</p>
              </div>
              <Fragment title={t('frag3Title')} aside={t('frag3Aside')}>
                <ul className="grid gap-2 text-sm">
                  <li className="flex items-center gap-4 py-2 font-medium text-fg-primary">{t('ben3Root')}<span className={cn(CHIP, 'bg-fill-subtle text-fg-muted')}>{t('frag3Visible')}</span></li>
                  <li className="ml-4 border-l border-border-default pl-6">
                    <div className="flex items-center gap-4 py-2 text-fg-primary">{t('ben3Mid')}<span className={cn(CHIP, 'bg-status-info-soft text-status-info-fg')}>{t('frag3From')}</span></div>
                    <ul className="ml-4 grid border-l border-border-default pl-6 text-fg-muted">
                      {[t('ben3Leaf1'), t('ben3Leaf2'), t('ben3Leaf3')].map((l) => <li key={l} className="py-2">{l}</li>)}
                    </ul>
                  </li>
                </ul>
              </Fragment>
            </div>
          </div>
        </section>

        {/* PARA QUIÉN */}
        <section className={SECTION}>
          <div className={`${WRAP} grid gap-9`}>
            <h2 className={`${H2} max-w-3xl`}>{t('segTitle')}</h2>
            <SegmentsTabs images={{ Colegios: I.segColegios, Universidades: I.segUniversidades, Empresas: I.segEmpresas, Academias: I.segAcademias }} />
          </div>
        </section>

        {/* CONFIANZA: la ficha de la institución, abierta sobre el papel */}
        <section className="border-t border-border-subtle">
          <div className={`${WRAP} grid gap-10 ${SECTION} lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] lg:gap-13`}>
            <h2 className={`${H2} max-w-md`}>{t('trustTitle')}</h2>
            <dl className="grid gap-x-10 sm:grid-cols-2">
              {trust.map((k) => (
                <div key={k} className="grid content-start gap-3 border-t border-border-default py-6">
                  <dt className="text-base font-semibold text-fg-primary">{t(`${k}Title`)}</dt>
                  <dd className="max-w-[38ch] text-base leading-relaxed text-fg-muted text-pretty">{t(`${k}Text`)}</dd>
                </div>
              ))}
            </dl>
          </div>
        </section>

        {/* PRECIOS: planes reales; sin planes, el contacto por correo como respaldo (solo con correo) */}
        {hasPlans ? <PricingSection plans={plans} locale={locale} /> : null}
        {!hasPlans && mailto ? (
          <section id="precios" className={`scroll-mt-16 border-t border-border-subtle ${SECTION}`}>
            <div className={`${WRAP} grid items-start gap-9 lg:grid-cols-2 lg:gap-12`}>
              <div className="grid max-w-xl gap-5">
                <h2 className={H2}>{t('priceTitle')}</h2>
                <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('priceText')}</p>
              </div>
              <div className="grid justify-items-start gap-4">
                <a href={mailto} className="inline-flex h-control-lg items-center rounded-lg bg-fill-strong px-8 text-sm font-medium text-fg-on-strong transition-colors hover:bg-fill-strong-hover focus-visible:focus-ring active:scale-[0.97]">{t('priceCta')}</a>
                <span className="text-sm text-fg-subtle">{t('priceNote')}</span>
              </div>
            </div>
          </section>
        ) : null}

        {/* DIRECTORIO */}
        {showDirectory ? (
          <section id="instituciones" className="scroll-mt-16 border-y border-border-subtle bg-bg-sunken">
            <div className={`${WRAP} grid gap-9 ${SECTION}`}>
              <div className="grid max-w-2xl gap-3">
                <h2 className={H2}>{t('dirTitle')}</h2>
                <p className="text-base leading-relaxed text-fg-muted">{t('dirText')}</p>
              </div>
              <DirectorySection items={directory.items} error={directory.error} />
            </div>
          </section>
        ) : null}

        {/* TESTIMONIO: solo con testimonio real */}
        {TESTIMONIAL ? (
          <section className={SECTION}>
            <figure className={`${WRAP} grid items-center gap-9 lg:gap-12 ${TESTIMONIAL.photo ? 'lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]' : ''}`}>
              <Shot photo={TESTIMONIAL.photo} ratio="aspect-square" className="max-w-md rounded-2xl" />
              <div className="grid gap-6">
                <blockquote className="font-serif text-2xl leading-snug tracking-tight text-fg-primary text-pretty sm:text-3xl">“{TESTIMONIAL.quote}”</blockquote>
                <figcaption className="grid gap-1">
                  <span className="text-base font-semibold text-fg-primary">{TESTIMONIAL.name}</span>
                  <span className="text-sm text-fg-muted">{TESTIMONIAL.role}, {TESTIMONIAL.organization}</span>
                </figcaption>
              </div>
            </figure>
          </section>
        ) : null}

        {/* PREGUNTAS FRECUENTES */}
        <section className={SECTION}>
          <div className={`${WRAP} grid gap-10 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] lg:gap-13`}>
            <h2 className={`${H2} max-w-md`}>{t('faqTitle')}</h2>
            <div>
              {faqs.map((n) => (
                <details key={n} className="group border-t border-border-default last:border-b">
                  <summary className="flex min-h-14 cursor-pointer list-none items-center justify-between gap-6 rounded-sm py-5 text-lg font-medium text-fg-primary focus-visible:focus-ring [&::-webkit-details-marker]:hidden">
                    {t(`q${n}`)}
                    <ChevronDown aria-hidden className="size-icon-lg shrink-0 text-fg-subtle transition-transform duration-200 ease-out group-open:rotate-180" />
                  </summary>
                  <p className="max-w-[64ch] pb-6 text-base leading-relaxed text-fg-muted text-pretty">{n === '6' ? priceAnswer : t(`a${n}`)}</p>
                </details>
              ))}
            </div>
          </div>
        </section>

        {/* CIERRE: el mismo lanzador, para empezar sin volver arriba */}
        <section className="border-t border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid items-center gap-9 ${SECTION} lg:grid-cols-2 lg:gap-13`}>
            <div className="grid max-w-xl gap-5">
              <h2 className={H2}>{t('finalTitle')}</h2>
              <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('finalText')}</p>
            </div>
            <QuickStart baseDomain={baseDomain} directoryEnabled={directory.enabled} />
          </div>
        </section>

        {/* ENTRAR A MI AULA: para quien ya tiene una */}
        <section id="entrar" className="scroll-mt-16 border-t border-border-subtle bg-bg-sunken">
          <div className={`${WRAP} grid items-center gap-7 py-10 lg:grid-cols-2 lg:gap-13`}>
            <div className="grid gap-2">
              <h2 className="text-xl font-semibold tracking-tight text-fg-primary">{t('findTitle')}</h2>
              <p className="text-base text-fg-muted">{t('findBody')}</p>
            </div>
            <InstitutionFinder baseDomain={baseDomain} />
          </div>
        </section>
      </main>

      {/* FOOTER */}
      <footer className="border-t border-border-subtle bg-bg-sunken">
        <div className={`${WRAP} grid gap-9 pb-8 pt-11`}>
          <div className="grid gap-9 sm:grid-cols-2 lg:grid-cols-4">
            <div className="grid content-start gap-4">
              <img src="/brand/logo-lockup.svg" alt="AulasVirtuales" width={150} height={30} className="h-7 w-auto" />
              <p className="max-w-[28ch] text-sm leading-relaxed text-fg-muted">{t('footerTagline')}</p>
            </div>
            <nav aria-label={t('footerNav')} className="contents">
              <div className="grid content-start gap-1 text-sm">
                <span className="py-3 font-semibold text-fg-primary">{t('footerProduct')}</span>
                <a className="py-3 text-fg-muted hover:text-fg-primary" href="#como-funciona">{t('navHow')}</a>
                <a className="py-3 text-fg-muted hover:text-fg-primary" href="#funciones">{t('navFeatures')}</a>
                {showPricing ? <a className="py-3 text-fg-muted hover:text-fg-primary" href="#precios">{t('navPricing')}</a> : null}
              </div>
              <div className="grid content-start gap-1 text-sm">
                <span className="py-3 font-semibold text-fg-primary">{t('footerInstitutions')}</span>
                {showDirectory ? <a className="py-3 text-fg-muted hover:text-fg-primary" href="#instituciones">{t('footerDirectory')}</a> : null}
                <a className="py-3 text-fg-muted hover:text-fg-primary" href="#entrar">{t('navEnter')}</a>
                <a className="py-3 text-fg-muted hover:text-fg-primary" href="#crear">{t('cta')}</a>
              </div>
              <div className="grid content-start gap-1 text-sm">
                <span className="py-3 font-semibold text-fg-primary">{t('footerContact')}</span>
                {mailto ? <a className="py-3 text-fg-muted hover:text-fg-primary" href={mailto}>{t('priceCta')}</a> : null}
                {accessHref ? <a className="py-3 text-fg-muted hover:text-fg-primary" href={accessHref}>{tp('platformAccess')}</a> : null}
              </div>
            </nav>
          </div>
          <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-4 border-t border-border-default pt-6 text-sm text-fg-subtle">
            <span>{t('footerRights', { year: new Date().getFullYear() })}</span>
            <LocaleButtons />
          </div>
        </div>
      </footer>
    </div>
  );
}
