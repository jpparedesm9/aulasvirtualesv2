import { ChevronDown } from 'lucide-react';
import { getTranslations } from 'next-intl/server';
import { DirectorySection } from './directory-section';
import { HeroStudio } from './hero-studio';
import { InstitutionFinder } from './institution-finder';
import { FocusLink, LandingNav, LocaleButtons } from './landing-nav';
import { PricingSection } from './pricing-section';
import { SegmentsTabs } from './segments-tabs';
import { formatUsd } from '@/lib/billing/money';
import type { PublicPlans } from '@/lib/billing/types';
import type { DirectoryResult } from '@/lib/landing/server';
import { CONTACT_EMAIL, LANDING_IMAGES, TESTIMONIAL, type Photo } from '@/lib/landing/media';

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

const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';
const H2 = 'font-display text-3xl font-semibold leading-[1.1] tracking-tighter text-fg-primary text-balance sm:text-4xl lg:text-5xl';
const CHECK = (
  <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" aria-hidden><path d="M5 12.5l4.5 4.5L19 7.5" /></svg>
);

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
    { n: 1, photo: I.stepName, time: t('step1Time'), title: t('step1Title'), body: t('step1Body') },
    { n: 2, photo: I.stepTheme, time: t('step2Time'), title: t('step2Title'), body: t('step2Body') },
    { n: 3, photo: I.stepInvite, time: t('step3Time'), title: t('step3Title'), body: t('step3Body') },
  ];
  const benefits = [
    { k: 'ben1', photo: I.benefitCourse, alt: t('benImageAlt1'), points: ['ben1P1', 'ben1P2', 'ben1P3'] as const },
    { k: 'ben2', photo: I.benefitEnroll, alt: t('benImageAlt2'), points: ['ben2P1', 'ben2P2', 'ben2P3'] as const },
    { k: 'ben3', photo: I.benefitCatalog, alt: t('benImageAlt3'), points: null },
  ] as const;
  const anyBenefitPhoto = benefits.some((b) => b.photo);
  const trust = ['trust1', 'trust2', 'trust3', 'trust4'] as const;
  const faqs = ['1', '2', '3', '4', '5', '6'] as const;
  const mailto = CONTACT_EMAIL ? `mailto:${CONTACT_EMAIL}?subject=${encodeURIComponent(t('priceMailSubject'))}` : null;

  // Respuesta de «¿Cuánto cuesta?»: con planes, los datos reales (tramo gratuito y plan de pago más barato); sin ellos, un texto general veraz.
  const freePlan = plans?.plans.find((p) => p.kind === 'FREE' && p.maxUsers !== null);
  const paidPlans = (plans?.plans ?? []).filter((p) => p.kind !== 'FREE' && p.monthlyPriceCents > 0);
  const cheapest = paidPlans.length > 0 ? Math.min(...paidPlans.map((p) => p.monthlyPriceCents)) : null;
  const priceAnswer = freePlan && cheapest !== null
    ? t('a6', { free: freePlan.maxUsers ?? 0, price: formatUsd(cheapest, locale) })
    : CONTACT_EMAIL ? t('a6Contact') : t('a6NoContact');

  return (
    <div className="min-h-dvh overflow-x-clip bg-bg-app text-fg-default">
      <LandingNav links={links} />

      <main id="top">
        {/* HERO */}
        <section id="crear" className="scroll-mt-16 py-11 lg:py-13">
          <div className={WRAP}>
            <HeroStudio
              baseDomain={baseDomain}
              directoryEnabled={directory.enabled}
              image={I.heroPortrait}
              intro={(
                <div className="grid gap-5">
                  <h1 className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both font-display text-4xl font-semibold leading-[1.04] tracking-tighter text-fg-primary text-balance duration-500 sm:text-5xl lg:text-6xl">{t('heroTitle')}</h1>
                  <p className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both text-lg leading-relaxed text-fg-muted text-pretty delay-100 duration-500">{t('heroSub')}</p>
                </div>
              )}
            />
          </div>
        </section>

        {/* CAPTURA REAL DEL PRODUCTO: solo con imagen */}
        {I.productCatalog ? (
          <section className="border-y border-border-subtle bg-bg-surface">
            <div className={`${WRAP} grid gap-9 py-12 lg:py-13`}>
              <div className="flex flex-wrap items-end justify-between gap-x-12 gap-y-5">
                <h2 className={`${H2} max-w-2xl`}>{t('shotTitle')}</h2>
                <p className="max-w-sm text-base leading-relaxed text-fg-muted text-pretty">{t('shotText')}</p>
              </div>
              <figure className="overflow-hidden rounded-xl bg-bg-sunken shadow-lg ring-1 ring-inset ring-border-default">
                <div className="flex h-11 items-center gap-4 border-b border-border-default px-6">
                  {[0, 1, 2].map((n) => <span key={n} aria-hidden className="size-4 rounded-full bg-neutral-300" />)}
                  <span className="mx-auto max-w-[60%] truncate rounded-full bg-bg-surface px-6 py-1 font-mono text-xs text-fg-muted ring-1 ring-inset ring-border-default">tu-institucion.{baseDomain}/cursos</span>
                </div>
                <img src={I.productCatalog.src} alt={t('shotImageAlt')} width={I.productCatalog.width} height={I.productCatalog.height} loading="lazy" className="aspect-[16/10] w-full object-cover" />
              </figure>
              <div className="grid gap-x-10 gap-y-7 sm:grid-cols-2 lg:grid-cols-3">
                {(['shotF1', 'shotF2', 'shotF3'] as const).map((k, i) => (
                  <div key={k} className={`grid gap-2 border-t-2 pt-5 ${i === 0 ? 'border-fg-primary' : 'border-border-default'}`}>
                    <span className="text-base font-semibold text-fg-primary">{t(`${k}T`)}</span>
                    <span className="text-sm leading-relaxed text-fg-muted">{t(`${k}D`)}</span>
                  </div>
                ))}
              </div>
            </div>
          </section>
        ) : null}

        {/* CÓMO FUNCIONA */}
        <section id="como-funciona" className="scroll-mt-16 py-12 lg:py-13">
          <div className={`${WRAP} grid gap-11`}>
            <h2 className={`${H2} max-w-2xl`}>{t('howTitle')}</h2>
            <ol className="grid gap-x-8 gap-y-11 md:grid-cols-3">
              {steps.map((s) => (
                <li key={s.n} className="grid content-start gap-5">
                  <Shot photo={s.photo} ratio="aspect-[4/3]" className="rounded-xl" />
                  <div className="flex items-baseline gap-5">
                    <span className="font-serif text-4xl font-medium leading-none tracking-tight text-fg-primary">{s.time}</span>
                    <span className="text-sm text-fg-subtle">{t('stepLabel', { n: s.n })}</span>
                  </div>
                  <h3 className="text-xl font-semibold tracking-tight text-fg-primary">{s.title}</h3>
                  <p className="text-base leading-relaxed text-fg-muted text-pretty">{s.body}</p>
                </li>
              ))}
            </ol>
          </div>
        </section>

        {/* FUNCIONES */}
        <section id="funciones" className="scroll-mt-16 border-y border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid gap-12 py-12 lg:gap-13 lg:py-13`}>
            <h2 className={`${H2} max-w-3xl`}>{t('benTitle')}</h2>
            <div className={anyBenefitPhoto ? 'grid gap-12 lg:gap-13' : 'grid gap-x-10 gap-y-11 md:grid-cols-3'}>
              {benefits.map((b, i) => (
                <div key={b.k} className={anyBenefitPhoto ? `grid items-center gap-9 lg:gap-12 ${b.photo ? 'lg:grid-cols-2' : ''}` : 'grid content-start'}>
                  <div className={`grid max-w-xl content-start gap-5 ${b.photo && i % 2 === 1 ? 'lg:order-2' : ''}`}>
                    <h3 className="font-display text-2xl font-semibold leading-tight tracking-tight text-fg-primary text-balance sm:text-3xl">{t(`${b.k}Title`)}</h3>
                    <p className="text-base leading-relaxed text-fg-muted text-pretty">{t(`${b.k}Body`)}</p>
                    {b.points ? (
                      <ul className="mt-2 grid gap-4 text-base text-fg-default">
                        {b.points.map((p) => (
                          <li key={p} className="flex items-start gap-5"><span className="mt-1 text-status-success-fg">{CHECK}</span>{t(p)}</li>
                        ))}
                      </ul>
                    ) : (
                      <div className="mt-2 rounded-lg bg-bg-sunken p-6 font-mono text-sm leading-loose text-fg-default" aria-hidden>
                        <div>{t('ben3Root')}</div>
                        <div className="pl-7 text-fg-muted">└ {t('ben3Mid')}</div>
                        <div className="pl-12 text-fg-muted">└ {t('ben3Leaf')}</div>
                      </div>
                    )}
                  </div>
                  <Shot photo={b.photo} ratio="aspect-[5/4]" alt={b.alt} className="rounded-2xl" />
                </div>
              ))}
            </div>
          </div>
        </section>

        {/* PARA QUIÉN */}
        <section className="py-12 lg:py-13">
          <div className={`${WRAP} grid gap-9`}>
            <h2 className={`${H2} max-w-3xl`}>{t('segTitle')}</h2>
            <SegmentsTabs images={{ Colegios: I.segColegios, Universidades: I.segUniversidades, Empresas: I.segEmpresas, Academias: I.segAcademias }} />
          </div>
        </section>

        {/* DIRECTORIO */}
        {showDirectory ? (
          <section id="instituciones" className="scroll-mt-16 border-y border-border-subtle bg-bg-sunken">
            <div className={`${WRAP} grid gap-9 py-12 lg:py-13`}>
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
          <section className="py-12 lg:py-13">
            <figure className={`${WRAP} grid items-center gap-9 lg:gap-12 ${TESTIMONIAL.photo ? 'lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]' : ''}`}>
              <Shot photo={TESTIMONIAL.photo} ratio="aspect-square" className="max-w-md rounded-2xl" />
              <div className="grid gap-6">
                <blockquote className="font-serif text-2xl leading-snug tracking-tight text-fg-primary text-pretty sm:text-3xl">“{TESTIMONIAL.quote}”</blockquote>
                <figcaption className="grid gap-1">
                  <span className="text-base font-semibold text-fg-primary">{TESTIMONIAL.name}</span>
                  <span className="text-sm text-fg-muted">{TESTIMONIAL.role} · {TESTIMONIAL.organization}</span>
                </figcaption>
              </div>
            </figure>
          </section>
        ) : null}

        {/* CONFIANZA */}
        <section className="bg-neutral-900 text-white">
          <div className={`${WRAP} grid gap-11 py-12 lg:py-13`}>
            <h2 className={`${H2} max-w-2xl !text-white`}>{t('trustTitle')}</h2>
            <div className="grid gap-x-10 gap-y-9 sm:grid-cols-2 lg:grid-cols-4">
              {trust.map((k) => (
                <div key={k} className="grid content-start gap-3">
                  <span className="font-mono text-xs text-iris-200">{t(`${k}Tag`)}</span>
                  <span className="text-lg font-semibold">{t(`${k}Title`)}</span>
                  <span className="text-base leading-relaxed text-neutral-300">{t(`${k}Text`)}</span>
                </div>
              ))}
            </div>
          </div>
        </section>

        {/* PRECIOS: planes reales; sin planes, el contacto por correo como respaldo (solo con correo) */}
        {hasPlans ? <PricingSection plans={plans} locale={locale} /> : null}
        {!hasPlans && mailto ? (
          <section id="precios" className="scroll-mt-16 py-12 lg:py-13">
            <div className={`${WRAP} grid items-start gap-9 lg:grid-cols-2 lg:gap-12`}>
              <div className="grid max-w-xl gap-5">
                <h2 className={H2}>{t('priceTitle')}</h2>
                <p className="text-base leading-relaxed text-fg-muted text-pretty">{t('priceText')}</p>
              </div>
              <div className="grid justify-items-start gap-4 rounded-xl bg-bg-surface p-8 shadow-sm ring-1 ring-inset ring-border-subtle">
                <a href={mailto} className="inline-flex h-control-lg items-center rounded-lg bg-fill-strong px-8 text-sm font-medium text-fg-on-strong transition-colors hover:bg-fill-strong-hover focus-visible:focus-ring active:scale-[0.97]">{t('priceCta')}</a>
                <span className="text-sm text-fg-subtle">{t('priceNote')}</span>
              </div>
            </div>
          </section>
        ) : null}

        {/* ENTRAR A MI AULA */}
        <section id="entrar" className="scroll-mt-16 border-y border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid items-center gap-8 py-11 lg:grid-cols-2 lg:gap-12 lg:py-12`}>
            <div className="grid gap-3">
              <h2 className="font-display text-2xl font-semibold leading-tight tracking-tight text-fg-primary sm:text-3xl">{t('findTitle')}</h2>
              <p className="text-base text-fg-muted">{t('findBody')}</p>
            </div>
            <InstitutionFinder baseDomain={baseDomain} />
          </div>
        </section>

        {/* PREGUNTAS FRECUENTES */}
        <section className="py-12 lg:py-13">
          <div className="mx-auto grid w-full max-w-4xl gap-7 px-6 sm:px-9 lg:px-10">
            <h2 className={H2}>{t('faqTitle')}</h2>
            <div>
              {faqs.map((n) => (
                <details key={n} className="group border-t border-border-subtle last:border-b">
                  <summary className="flex min-h-14 cursor-pointer list-none items-center justify-between gap-6 rounded-sm py-5 text-lg font-medium text-fg-primary focus-visible:focus-ring [&::-webkit-details-marker]:hidden">
                    {t(`q${n}`)}
                    <ChevronDown aria-hidden className="size-icon-lg shrink-0 text-fg-subtle transition-transform duration-200 ease-out group-open:rotate-180" />
                  </summary>
                  <p className="max-w-2xl pb-6 text-base leading-relaxed text-fg-muted text-pretty">{n === '6' ? priceAnswer : t(`a${n}`)}</p>
                </details>
              ))}
            </div>
          </div>
        </section>

        {/* CTA FINAL */}
        <section className="pb-12 lg:pb-13">
          <div className={WRAP}>
            <div className={`grid overflow-hidden rounded-2xl bg-accent ${I.ctaTeam ? 'md:grid-cols-2' : ''}`}>
              <div className="grid content-center justify-items-start gap-5 p-8 sm:p-11 lg:p-12">
                <h2 className="font-display text-3xl font-semibold leading-[1.08] tracking-tighter text-fg-on-brand text-balance sm:text-4xl lg:text-5xl">{t('finalTitle')}</h2>
                <p className="text-base leading-relaxed text-iris-50">{t('finalText')}</p>
                <FocusLink className="mt-2 inline-flex h-control-lg items-center rounded-lg bg-white px-8 text-sm font-semibold text-iris-700 transition-colors hover:bg-iris-50 focus-visible:focus-ring active:scale-[0.97]">{t('finalCta')}</FocusLink>
              </div>
              {I.ctaTeam ? <Shot photo={I.ctaTeam} ratio="min-h-72" className="bg-iris-600" /> : null}
            </div>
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
                <FocusLink className="py-3 text-fg-muted hover:text-fg-primary">{t('cta')}</FocusLink>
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
