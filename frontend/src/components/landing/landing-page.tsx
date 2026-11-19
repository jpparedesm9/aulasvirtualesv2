import { getTranslations } from 'next-intl/server';
import { AuthNavigation } from '@/components/app/auth-navigation';
import { AulasLogo } from '@/components/brand/aulas-logo';
import { LEGAL_PATHS } from '@/lib/legal/links';
import type { PublicPlans } from '@/lib/billing/types';
import type { DirectoryResult } from '@/lib/landing/server';
import { CONTACT_EMAIL, LANDING_IMAGES, TESTIMONIAL, type Photo } from '@/lib/landing/media';
import { cn } from '@/lib/utils/cn';
import { AiSection } from './ai-section';
import { Differentiators, HowItWorks } from './differentiators';
import { DirectorySection } from './directory-section';
import { FaqSection } from './faq-section';
import { FeaturesSection } from './features-section';
import { HeroStudio } from './hero-studio';
import { InstitutionFinder } from './institution-finder';
import { FocusLink, LandingNav, LocaleButtons } from './landing-nav';
import { PricingSection } from './pricing-section';
import { ProofStrip } from './proof-strip';
import { SecuritySection } from './security-section';
import { SegmentsTabs } from './segments-tabs';
import { BODY, H1, H2, LEAD, SECTION, SELECTION_ON_GREEN, WRAP } from './tokens';

// Se reexportan porque otras piezas de la página (p. ej. el directorio) los importan desde aquí.
export { H2, WRAP } from './tokens';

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

/**
 * Landing del apex (aulasvirtuales.cloud): punto de entrada para crear una institución. Mobile-first; solo tokens del sistema de diseño.
 * Orden narrativo: hero (propuesta + alta + vista previa) → diferenciadores → cómo funciona → IA → funciones → tipos de institución → seguridad
 * y control → precios → preguntas frecuentes (una sola) → directorio → entrar a mi aula → cierre. Las cifras de planes (usuarios gratis, cupos,
 * planes con dominio propio) salen de `GET /api/public/plans`; sin planes la página usa textos generales veraces.
 */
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
    { href: '#ia', label: t('navAi') },
    ...(showDirectory ? [{ href: '#instituciones', label: t('navInstitutions') }] : []),
    ...(showPricing ? [{ href: '#precios', label: t('navPricing') }] : []),
  ];

  const mailto = CONTACT_EMAIL ? `mailto:${CONTACT_EMAIL}?subject=${encodeURIComponent(t('priceMailSubject'))}` : null;
  const nf = new Intl.NumberFormat(locale);

  // Datos reales de los planes para el hero, el cierre, las respuestas y la sección de seguridad.
  const freePlan = plans?.plans.find((p) => p.kind === 'FREE' && p.maxUsers !== null);
  const heroNote = freePlan ? t('heroNoteFree', { n: freePlan.maxUsers ?? 0 }) : t('heroNote');
  // Comisión del plan de pago más económico: el ejemplo de venta de «Funciones» usa un dato real, no una cifra fija.
  const cheapestPaid = [...(plans?.plans ?? [])].filter((p) => p.kind !== 'FREE' && p.monthlyPriceCents > 0).sort((a, b) => a.monthlyPriceCents - b.monthlyPriceCents)[0];
  const saleCommissionPct = cheapestPaid?.commissionPct ?? 10;
  const domainNames =(plans?.plans ?? []).filter((p) => p.customDomain).map((p) => p.name);
  const domainPlans = domainNames.length > 0 ? new Intl.ListFormat(locale, { style: 'long', type: 'conjunction' }).format(domainNames) : null;
  const freeIncludes = freePlan && freePlan.maxUsers !== null && freePlan.aiCallsMonth !== null && freePlan.meetingMinutesMonth !== null && freePlan.videoGb !== null
    ? t('faq3AFree', { users: nf.format(freePlan.maxUsers), ai: nf.format(freePlan.aiCallsMonth), meet: nf.format(freePlan.meetingMinutesMonth), gb: nf.format(freePlan.videoGb) })
    : t('faq3A');
  const faqItems = [
    { q: t('faq1Q'), a: t('faq1A') },
    { q: t('faq2Q'), a: domainPlans ? t('faq2APlans', { plans: domainPlans }) : t('faq2A') },
    { q: t('faq3Q'), a: freeIncludes },
    { q: t('faq4Q'), a: t('faq4A') },
    { q: t('faq5Q'), a: t('faq5A') },
    { q: t('faq6Q'), a: t('faq6A') },
    { q: t('faq7Q'), a: t('faq7A') },
    { q: t('faq8Q'), a: t('faq8A') },
  ];

  return (
    // AuthNavigation: al salir del landing (crear la institución, ir a su acceso) la nube de carga aparece si el destino tarda (ADR-0130).
    <AuthNavigation>
    <div className="min-h-dvh overflow-x-clip bg-bg-app text-fg-default">
      <a href="#top" className="sr-only focus:not-sr-only focus:fixed focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:font-medium focus:text-fg-primary focus:shadow-lg focus-visible:focus-ring">{t('skip')}</a>
      <LandingNav links={links} />

      <main id="top">
        {/* HERO: el campo de verde bosque de la marca (continúa el de la cabecera); titular y alta a la izquierda, el campus de muestra a la derecha. Sin adornos: la nube es solo el logotipo. */}
        <section id="crear" aria-labelledby="hero-title" className={cn('scroll-mt-16 bg-forest-600 pb-12 pt-9 text-white lg:pb-12 lg:pt-10', SELECTION_ON_GREEN)}>
          <div className={WRAP}>
            <HeroStudio
              baseDomain={baseDomain}
              directoryEnabled={directory.enabled}
              cover={I.previewCover}
              note={heroNote}
              intro={(
                <div className="grid gap-5">
                  <h1 id="hero-title" className={cn(H1, 'animate-in fade-in-0 slide-in-from-bottom-3 fill-mode-both max-sm:animate-none text-white duration-400 ease-out-strong')}>{t('heroTitle')}</h1>
                  <p className="animate-in fade-in-0 slide-in-from-bottom-3 fill-mode-both max-sm:animate-none max-w-[44ch] text-lg leading-relaxed text-forest-100 text-pretty delay-75 duration-400 ease-out-strong">{t('heroSub')}</p>
                </div>
              )}
            />
          </div>
        </section>

        {/* PRUEBA: quién enseña ya aquí (solo con directorio y con instituciones) */}
        {directory.enabled && directory.items.length > 0 ? (
          <section aria-label={t('proofTitle')} className="border-b border-border-subtle bg-bg-surface">
            <div className={`${WRAP} py-7`}><ProofStrip items={directory.items} /></div>
          </section>
        ) : null}

        <Differentiators />
        <HowItWorks />
        <AiSection />
        <FeaturesSection locale={locale} commissionPct={saleCommissionPct} />

        {/* PARA QUIÉN: una situación distinta por tipo de institución */}
        <section id="tipos" aria-labelledby="seg-title" className={`scroll-mt-16 border-t border-border-subtle bg-bg-sunken ${SECTION}`}>
          <div className={`${WRAP} grid gap-9`}>
            <h2 id="seg-title" className={`${H2} max-w-3xl`}>{t('segTitle')}</h2>
            <SegmentsTabs images={{ Colegios: I.segColegios, Universidades: I.segUniversidades, Empresas: I.segEmpresas, Academias: I.segAcademias }} />
          </div>
        </section>

        <SecuritySection domainPlans={domainPlans} />

        {/* PRECIOS: planes reales; sin planes, el contacto por correo como respaldo (solo con correo) */}
        {hasPlans ? <PricingSection plans={plans} locale={locale} /> : null}
        {!hasPlans && mailto ? (
          <section id="precios" aria-labelledby="precios-title" className={`scroll-mt-16 border-t border-border-subtle ${SECTION}`}>
            <div className={`${WRAP} grid items-start gap-9 lg:grid-cols-2 lg:gap-12`}>
              <div className="grid max-w-xl gap-5">
                <h2 id="precios-title" className={H2}>{t('priceTitle')}</h2>
                <p className={BODY}>{t('priceText')}</p>
              </div>
              <div className="grid justify-items-start gap-4">
                <a href={mailto} className="inline-flex h-control-lg items-center rounded-lg bg-fill-strong px-8 text-sm font-medium text-fg-on-strong transition-colors hover:bg-fill-strong-hover focus-visible:focus-ring active:scale-[0.97]">{t('priceCta')}</a>
                <span className="text-sm text-fg-muted">{t('priceNote')}</span>
              </div>
            </div>
          </section>
        ) : null}

        {/* PREGUNTAS FRECUENTES: la única sección de dudas */}
        <FaqSection items={faqItems} />

        {/* DIRECTORIO */}
        {showDirectory ? (
          <section id="instituciones" aria-labelledby="dir-title" className="scroll-mt-16 border-y border-border-subtle bg-bg-sunken">
            <div className={`${WRAP} grid gap-9 ${SECTION}`}>
              <div className="grid max-w-2xl gap-3">
                <h2 id="dir-title" className={H2}>{t('dirTitle')}</h2>
                <p className={BODY}>{t('dirText')}</p>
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

        {/* ENTRAR A MI AULA: para quien ya tiene una; antes del cierre para que la página termine en el alta */}
        <section id="entrar" aria-labelledby="entrar-title" className="scroll-mt-16 border-y border-border-subtle bg-bg-surface">
          <div className={`${WRAP} grid items-center gap-7 py-10 lg:grid-cols-2 lg:gap-13`}>
            <div className="grid gap-2">
              <h2 id="entrar-title" className="text-xl font-semibold tracking-tight text-fg-primary">{t('findTitle')}</h2>
              <p className="text-base text-fg-muted">{t('findBody')}</p>
            </div>
            <InstitutionFinder baseDomain={baseDomain} />
          </div>
        </section>

        {/* CIERRE: un mensaje corto, un beneficio concreto y un botón que lleva al formulario del hero (no lo repite) */}
        <section aria-labelledby="final-title" className={cn('bg-forest-600 py-12 text-white lg:py-13', SELECTION_ON_GREEN)}>
          <div className={`${WRAP} grid items-center gap-7 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)] lg:gap-12`}>
            <div className="grid max-w-2xl gap-4">
              <h2 id="final-title" className={cn(H2, 'text-white')}>{t('finalTitle')}</h2>
              <p className={cn(LEAD, 'text-forest-100')}>{freePlan ? t('finalLeadFree', { n: nf.format(freePlan.maxUsers ?? 0) }) : t('finalLead')}</p>
            </div>
            <div className="lg:justify-self-end">
              <FocusLink className="inline-flex h-control-lg items-center justify-center rounded-lg bg-white px-8 text-base font-medium text-forest-700 transition-[background-color,transform] duration-150 ease-out-strong hover:bg-forest-50 focus-visible:focus-ring-inverse active:scale-[0.98]">{t('submit')}</FocusLink>
            </div>
          </div>
        </section>
      </main>

      {/* FOOTER */}
      <footer className={cn('bg-forest-900 text-forest-200', SELECTION_ON_GREEN)}>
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
                <a className={FOOT_LINK} href="#ia">{t('footerAi')}</a>
                <a className={FOOT_LINK} href="#seguridad">{t('footerSecurity')}</a>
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
    </AuthNavigation>
  );
}
