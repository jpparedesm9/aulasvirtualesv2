import { ChevronDown } from 'lucide-react';
import { getTranslations } from 'next-intl/server';
import { AulasLogo, CloudField, CloudHorizon } from '@/components/brand/aulas-logo';
import { DirectorySection } from './directory-section';
import { HeroStudio } from './hero-studio';
import { InstitutionFinder } from './institution-finder';
import { LandingNav, LocaleButtons } from './landing-nav';
import { PricingSection } from './pricing-section';
import { ProofStrip } from './proof-strip';
import { QuickStart } from './quick-start';
import { SegmentsTabs } from './segments-tabs';
import { CategoryTree, CHIP, Fragment } from './ui-fragment';
import { LEGAL_PATHS } from '@/lib/legal/links';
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
/** Titulares de sección: Geist a peso 600 con interletraje apretado, la misma voz de la app pero en grande. */
export const H2 = 'font-display text-3xl font-semibold leading-[1.05] tracking-tighter text-fg-primary text-balance sm:text-4xl lg:text-5xl';
const H3 = 'font-display text-2xl font-semibold leading-tight tracking-tight text-fg-primary text-balance sm:text-3xl';
const SECTION = 'py-12 lg:py-13';
/** Enlaces del pie (verde bosque): verde claro en reposo, blanco al apuntar; el foco es un anillo blanco. */
const FOOT_LINK = 'rounded-sm py-3 text-forest-200 transition-colors hover:text-white focus-visible:focus-ring-inverse';

/** Imagen con proporción fija; si no hay imagen devuelve null para que el bloque pase a su versión de solo texto. */
function Shot({ photo, ratio, alt = '', className = '' }: { photo: Photo | null; ratio: string; alt?: string; className?: string }) {
  if (!photo) return null;
  return (
    <div className={`overflow-hidden bg-fill-subtle ${ratio} ${className}`}>
      <img src={photo.src} alt={alt} width={photo.width} height={photo.height} loading="lazy" className="size-full object-cover" />
    </div>
  );
}

/** Landing del apex (aulasvirtuales.cloud): punto de entrada para crear una institución. Mobile-first; solo tokens del sistema de diseño. */
export async function LandingPage({ baseDomain, directory, plans, locale, accessHref }: Props) {
  const t = await getTranslations('landing');
  const tp = await getTranslations('platform');
  const tl = await getTranslations('legal');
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
        {/* HERO: el campo de verde bosque de la marca (continúa el de la cabecera) con la nube blanca al fondo; titular y lanzador a la izquierda, el campus de muestra sobre su escenario a la derecha */}
        <section id="crear" className="relative isolate scroll-mt-16 overflow-hidden bg-forest-600 pb-[8.5rem] pt-9 text-white selection:bg-white selection:text-forest-700 lg:pb-[9rem] lg:pt-11">
          {/* La nube fantasma solo en pantallas sin panel (bajo `lg` el panel del campus queda debajo); en escritorio la firma es el horizonte de nubes. */}
          <CloudField className="lg:hidden" cloudClassName="-right-6 top-4 w-[22rem] sm:-right-10 sm:w-[30rem]" />
          <CloudHorizon tone={directory.enabled && directory.items.length > 0 ? 'surface' : 'app'} />
          <div className={WRAP}>
            <HeroStudio
              baseDomain={baseDomain}
              directoryEnabled={directory.enabled}
              cover={I.previewCover}
              note={heroNote}
              intro={(
                <div className="grid gap-6">
                  <h1 className="animate-in fade-in-0 slide-in-from-bottom-3 fill-mode-both max-sm:animate-none font-display text-4xl font-bold leading-[1.02] tracking-tighter text-white text-balance duration-400 ease-out-strong sm:text-5xl lg:text-[3.4rem]">{t('heroTitle')}</h1>
                  <p className="animate-in fade-in-0 slide-in-from-bottom-3 fill-mode-both max-sm:animate-none max-w-[42ch] text-lg leading-relaxed text-forest-100 text-pretty delay-75 duration-400 ease-out-strong">{t('heroSub')}</p>
                </div>
              )}
            />
          </div>
        </section>

        {/* PRUEBA: quién enseña ya aquí (solo con directorio y con instituciones) */}
        {directory.enabled && directory.items.length > 0 ? (
          <section className="border-y border-border-subtle bg-bg-surface">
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
                    <span className="font-display text-3xl font-semibold leading-none tracking-tighter text-fg-primary">{s.time}</span>
                    <span className="text-sm text-fg-muted">{t('stepLabel', { n: s.n })}</span>
                  </div>
                  <h3 className="text-lg font-semibold tracking-tight text-fg-primary">{s.title}</h3>
                  <p className="max-w-[40ch] text-base leading-relaxed text-fg-muted text-pretty">{s.body}</p>
                </li>
              ))}
            </ol>
          </div>
        </section>

        {/* FUNCIONES: tres celdas con fondo propio (7 + 5 arriba, una ancha abajo), cada una con un fragmento de la interfaz real */}
        <section id="funciones" className="scroll-mt-16 border-y border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid gap-10 ${SECTION}`}>
            <h2 className={`${H2} max-w-3xl`}>{t('benTitle')}</h2>
            <div className="grid gap-6 lg:grid-cols-12">
              <div className="grid content-start gap-8 rounded-2xl bg-accent-soft p-7 sm:p-9 lg:col-span-7">
                <div className="grid max-w-md gap-4">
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

              <div className="grid content-start gap-8 rounded-2xl bg-bg-sunken p-7 ring-1 ring-inset ring-border-subtle sm:p-9 lg:col-span-5">
                <div className="grid gap-4">
                  <h3 className={H3}>{t('ben2Title')}</h3>
                  <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('ben2Body')}</p>
                </div>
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

              <div className="grid items-center gap-8 rounded-2xl bg-bg-inverse p-7 text-fg-on-strong sm:p-9 lg:col-span-12 lg:grid-cols-2 lg:gap-12">
                <div className="grid max-w-md gap-4">
                  <h3 className={cn(H3, 'text-fg-on-strong')}>{t('ben3Title')}</h3>
                  <p className="text-base leading-relaxed text-forest-200 text-pretty">{t('ben3Body')}</p>
                </div>
                <Fragment title={t('frag3Title')} aside={t('frag3Aside')} className="shadow-xl ring-0">
                  <CategoryTree root={t('ben3Root')} rootChip={t('frag3Visible')} mid={t('ben3Mid')} midChip={t('frag3From')} leaves={[t('ben3Leaf1'), t('ben3Leaf2'), t('ben3Leaf3')]} />
                </Fragment>
              </div>
            </div>
          </div>
        </section>

        {/* PARA QUIÉN: pestañas por tipo de institución, con la estructura de cada una como fragmento */}
        <section className={SECTION}>
          <div className={`${WRAP} grid gap-9`}>
            <h2 className={`${H2} max-w-3xl`}>{t('segTitle')}</h2>
            <SegmentsTabs images={{ Colegios: I.segColegios, Universidades: I.segUniversidades, Empresas: I.segEmpresas, Academias: I.segAcademias }} />
          </div>
        </section>

        {/* CONFIANZA: las garantías como lista y, al lado, las dos piezas reales que las sostienen (respaldo y dominios), en la voz de «Funciones» */}
        <section className="border-t border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid gap-10 ${SECTION}`}>
            <h2 className={`${H2} max-w-2xl`}>{t('trustTitle')}</h2>
            <div className="grid items-start gap-10 lg:grid-cols-12 lg:gap-10">
              <dl className="grid min-w-0 gap-x-8 gap-y-8 sm:grid-cols-2 lg:col-span-7">
                {trust.map((k) => (
                  <div key={k} className="grid content-start gap-3 border-t border-border-default pt-6">
                    <dt className="text-base font-semibold text-fg-primary">{t(`${k}Title`)}</dt>
                    <dd className="text-base leading-relaxed text-fg-muted text-pretty">{t(`${k}Text`)}</dd>
                  </div>
                ))}
              </dl>
              <div className="grid min-w-0 gap-6 lg:col-span-5">
                <Fragment title={t('trustFragBackup')} aside={t('trustFragBackupAside')}>
                  <ul className="grid">
                    {[t('trustFragUsers'), t('trustFragCourses'), t('trustFragFiles')].map((row) => (
                      <li key={row} className="flex items-center gap-4 border-b border-border-subtle py-4 text-sm text-fg-primary last:border-b-0">
                        {row}<span className={cn(CHIP, 'ml-auto bg-status-success-soft text-status-success-fg')}>{t('trustFragIncluded')}</span>
                      </li>
                    ))}
                  </ul>
                  <span className="inline-flex h-control items-center justify-self-start rounded-md bg-fill-strong px-6 text-sm font-medium text-fg-on-strong">{t('trustFragDownload')}</span>
                </Fragment>
                <Fragment title={t('trustFragDomain')}>
                  <ul className="grid">
                    <li className="flex items-center gap-4 border-b border-border-subtle py-4">
                      <span className="grid min-w-0 gap-1"><span className="text-xs text-fg-muted">{t('trustFragSub')}</span><span className="truncate font-mono text-sm text-fg-primary">{t('trustFragSubHost')}</span></span>
                      <span className={cn(CHIP, 'ml-auto bg-fill-subtle text-fg-muted')}>{t('trustFragActive')}</span>
                    </li>
                    <li className="flex items-center gap-4 py-4">
                      <span className="grid min-w-0 gap-1"><span className="text-xs text-fg-muted">{t('trustFragCustom')}</span><span className="truncate font-mono text-sm text-fg-primary">{t('trustFragCustomHost')}</span></span>
                      <span className={cn(CHIP, 'ml-auto bg-status-success-soft text-status-success-fg')}>{t('trustFragVerified')}</span>
                    </li>
                  </ul>
                </Fragment>
              </div>
            </div>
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
                <span className="text-sm text-fg-muted">{t('priceNote')}</span>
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
                <blockquote className="font-display text-2xl font-medium leading-snug tracking-tight text-fg-primary text-pretty sm:text-3xl">“{TESTIMONIAL.quote}”</blockquote>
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
                <details key={n} className="av-faq group border-t border-border-default last:border-b">
                  <summary className="flex min-h-14 cursor-pointer list-none items-center justify-between gap-6 rounded-sm py-5 text-lg font-medium text-fg-primary focus-visible:focus-ring [&::-webkit-details-marker]:hidden">
                    {t(`q${n}`)}
                    <ChevronDown aria-hidden className="size-icon-lg shrink-0 text-fg-muted transition-transform duration-200 ease-out group-open:rotate-180" />
                  </summary>
                  <p className="max-w-[64ch] pb-6 text-base leading-relaxed text-fg-muted text-pretty">{n === '6' ? priceAnswer : t(`a${n}`)}</p>
                </details>
              ))}
            </div>
          </div>
        </section>

        {/* ENTRAR A MI AULA: para quien ya tiene una; antes del cierre para que la página termine en el alta */}
        <section id="entrar" className="scroll-mt-16 border-y border-border-subtle bg-bg-sunken">
          <div className={`${WRAP} grid items-center gap-7 py-10 lg:grid-cols-2 lg:gap-13`}>
            <div className="grid gap-2">
              <h2 className="text-xl font-semibold tracking-tight text-fg-primary">{t('findTitle')}</h2>
              <p className="text-base text-fg-muted">{t('findBody')}</p>
            </div>
            <InstitutionFinder baseDomain={baseDomain} />
          </div>
        </section>

        {/* CIERRE: el mismo lanzador sobre el verde de la marca (con su nube), para empezar sin volver arriba; la página termina donde empezó */}
        <section className="relative isolate overflow-hidden bg-forest-600 py-12 text-white selection:bg-white selection:text-forest-700 lg:py-13">
          <CloudField cloudClassName="left-4 top-6 w-[20rem] sm:w-[26rem] lg:left-[3%] lg:top-1/2 lg:mt-[-9rem] lg:w-[28rem]" />
          <div className={`${WRAP} grid items-center gap-9 lg:grid-cols-2 lg:gap-13`}>
            <div className="grid max-w-xl gap-5">
              <h2 className={cn(H2, 'text-white')}>{t('finalTitle')}</h2>
              <p className="text-base leading-relaxed text-forest-100 text-pretty">{t('finalText')}</p>
            </div>
            <div className="rounded-2xl bg-bg-surface p-6 text-fg-default shadow-xl ring-1 ring-black/5 sm:p-8">
              <QuickStart baseDomain={baseDomain} directoryEnabled={directory.enabled} />
            </div>
          </div>
        </section>
      </main>

      {/* FOOTER */}
      <footer className="bg-forest-900 text-forest-200 selection:bg-white selection:text-forest-700">
        <div className={`${WRAP} grid gap-9 pb-8 pt-11`}>
          <div className="grid gap-9 sm:grid-cols-2 lg:grid-cols-4">
            <div className="grid content-start gap-4">
              <AulasLogo tone="on-dark" />
              <p className="max-w-[28ch] text-sm leading-relaxed text-forest-200">{t('footerTagline')}</p>
            </div>
            <nav aria-label={t('footerNav')} className="contents">
              <div className="grid content-start gap-1 text-sm">
                <span className="py-3 font-semibold text-white">{t('footerProduct')}</span>
                <a className={FOOT_LINK} href="#como-funciona">{t('navHow')}</a>
                <a className={FOOT_LINK} href="#funciones">{t('navFeatures')}</a>
                {showPricing ? <a className={FOOT_LINK} href="#precios">{t('navPricing')}</a> : null}
              </div>
              <div className="grid content-start gap-1 text-sm">
                <span className="py-3 font-semibold text-white">{t('footerInstitutions')}</span>
                {showDirectory ? <a className={FOOT_LINK} href="#instituciones">{t('footerDirectory')}</a> : null}
                <a className={FOOT_LINK} href="#entrar">{t('navEnter')}</a>
                <a className={FOOT_LINK} href="#crear">{t('cta')}</a>
              </div>
              <div className="grid content-start gap-1 text-sm">
                <span className="py-3 font-semibold text-white">{t('footerContact')}</span>
                {mailto ? <a className={FOOT_LINK} href={mailto}>{t('priceCta')}</a> : null}
                {accessHref ? <a className={FOOT_LINK} href={accessHref}>{tp('platformAccess')}</a> : null}
                <a className={FOOT_LINK} href={LEGAL_PATHS.privacy}>{tl('privacyLink')}</a>
                <a className={FOOT_LINK} href={LEGAL_PATHS.terms}>{tl('termsLink')}</a>
              </div>
            </nav>
          </div>
          <div className="flex flex-wrap items-center justify-between gap-x-6 gap-y-4 border-t border-white/15 pt-6 text-sm text-forest-200">
            <span>{t('footerRights', { year: new Date().getFullYear() })}</span>
            <LocaleButtons />
          </div>
        </div>
      </footer>
    </div>
  );
}
