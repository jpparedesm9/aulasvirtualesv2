import { getTranslations } from 'next-intl/server';
import { Link } from '@/components/ui/link';
import type { DirectoryItem } from '@/lib/landing/directory';
import { initials } from '@/lib/landing/slug';
import { AudienceTabs } from './audience-tabs';
import { DirectorySection } from './directory-section';
import { Launcher } from './launcher';

interface Props {
  baseDomain: string;
  directoryEnabled: boolean;
  directory: DirectoryItem[];
  /** Enlace «Acceso de plataforma» (o null si no debe mostrarse). */
  accessHref: string | null;
}

const WRAP = 'mx-auto w-full max-w-7xl px-6 sm:px-9 lg:px-10';
const H2 = 'font-display text-3xl font-semibold tracking-tighter text-fg-primary sm:text-4xl lg:text-5xl lg:leading-[1.05]';
const CHIP = 'rounded-full bg-bg-surface px-6 py-3 text-sm font-medium text-fg-default';

/** Landing del apex (aulasvirtuales.cloud): punto de entrada para crear una institución. Mobile-first; solo tokens del sistema de diseño. */
export async function LandingPage({ baseDomain, directoryEnabled, directory, accessHref }: Props) {
  const t = await getTranslations('landing');
  const tp = await getTranslations('platform');
  const hasDirectory = directory.length > 0;
  const band = directory.length >= 4 ? directory.slice(0, 16) : [];

  return (
    <div className="min-h-dvh overflow-x-clip bg-bg-app text-fg-default">
      {/* NAV */}
      <header className="py-6">
        <div className={`${WRAP} flex h-control-lg items-center justify-between gap-8`}>
          <a href="#top" aria-label="Aulas Virtuales" className="rounded-sm focus-visible:focus-ring">
            <img src="/brand/logo-lockup.svg" alt="Aulas Virtuales" width={170} height={34} className="h-8 w-auto" />
          </a>
          <nav aria-label={t('navLabel')} className="hidden items-center gap-9 text-sm font-medium lg:flex">
            <a className="rounded-sm text-fg-default transition-colors hover:text-accent focus-visible:focus-ring" href="#como">{t('navHow')}</a>
            <a className="rounded-sm text-fg-default transition-colors hover:text-accent focus-visible:focus-ring" href="#producto">{t('navProduct')}</a>
            {hasDirectory ? <a className="rounded-sm text-fg-default transition-colors hover:text-accent focus-visible:focus-ring" href="#instituciones">{t('navInstitutions')}</a> : null}
          </nav>
          <Link variant="button" size="md" href="/register" className="active:scale-[0.97]">{t('cta')}</Link>
        </div>
      </header>

      <main id="top">
        {/* HERO */}
        <section className="pb-12 pt-8 sm:pt-10 lg:pb-13">
          <div className={`${WRAP} grid items-center gap-11 lg:grid-cols-[minmax(0,1fr)_minmax(0,34rem)] lg:gap-12`}>
            <div className="grid gap-8">
              <h1 className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both font-display text-4xl font-semibold leading-[1.04] tracking-tighter text-fg-primary duration-500 sm:text-5xl lg:text-6xl">
                {t('heroTitleA')} <span className="text-accent">{t('heroTitleB')}</span>
              </h1>
              <p className="max-w-[46ch] animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both text-lg leading-relaxed text-fg-muted delay-100 duration-500 sm:text-xl">{t('heroSub')}</p>
              <div className="flex animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both flex-col gap-5 delay-150 duration-500 sm:flex-row">
                <Link variant="button" size="lg" href="#crear" className="active:scale-[0.97]">{t('cta')}</Link>
                {hasDirectory ? <Link variant="button" buttonVariant="secondary" size="lg" href="#instituciones" className="active:scale-[0.97]">{t('ctaDirectory')}</Link> : null}
              </div>
            </div>

            <div id="crear" className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both scroll-mt-9 rounded-2xl bg-accent p-4 delay-200 duration-500 sm:p-5">
              <div className="rounded-xl bg-bg-surface p-7 shadow-xl sm:p-8">
                <Launcher baseDomain={baseDomain} directoryEnabled={directoryEnabled} />
              </div>
            </div>
          </div>
        </section>

        {/* BANDA DE INSTITUCIONES: solo con directorio suficiente */}
        {band.length > 0 ? (
          <section aria-label={t('bandTitle')} className="pb-12">
            <div className={`${WRAP} grid gap-6`}>
              <p className="text-sm font-medium text-fg-muted">{t('bandTitle')}</p>
              <div className="overflow-hidden [mask-image:linear-gradient(90deg,transparent,#000_8%,#000_92%,transparent)]">
                <ul className="av-marquee flex w-max gap-5">
                  {[...band, ...band].map((i, n) => (
                    <li key={`${i.hostname}-${n}`} aria-hidden={n >= band.length || undefined}
                      className="flex h-16 items-center gap-5 whitespace-nowrap rounded-full border border-border-subtle bg-bg-surface py-4 pl-4 pr-7">
                      <span aria-hidden className="grid size-avatar-lg place-items-center rounded-full bg-accent-soft font-display text-sm font-semibold text-accent">{initials(i.name)}</span>
                      <span className="text-sm font-medium text-fg-default">{i.name}</span>
                    </li>
                  ))}
                </ul>
              </div>
            </div>
          </section>
        ) : null}

        {/* CÓMO FUNCIONA */}
        <section id="como" className="scroll-mt-9 py-12 lg:py-13">
          <div className={`${WRAP} grid gap-10`}>
            <h2 className={`${H2} max-w-[16ch]`}>{t('howTitle')}</h2>
            <ol className="grid border-t border-fg-primary">
              {(['1', '2', '3'] as const).map((n, idx) => (
                <li key={n} className={`grid items-baseline gap-5 py-9 md:grid-cols-2 md:gap-10 ${idx > 0 ? 'border-t border-border-subtle' : ''} ${idx === 2 ? 'border-b border-border-subtle' : ''}`}>
                  <span className="font-display text-5xl font-semibold leading-none tracking-tighter text-fg-primary sm:text-6xl lg:text-7xl">{t(`step${n}Title`)}</span>
                  <p className="max-w-[46ch] text-base leading-relaxed text-fg-muted sm:text-lg">{t(`step${n}Body`)}</p>
                </li>
              ))}
            </ol>
          </div>
        </section>

        {/* PRODUCTO: BENTO */}
        <section id="producto" className="scroll-mt-9 py-12 lg:py-13">
          <div className={`${WRAP} grid gap-10`}>
            <h2 className={`${H2} max-w-[18ch]`}>{t('productTitle')}</h2>
            <div className="grid grid-cols-1 gap-6 md:grid-cols-12">
              {/* A: material */}
              <article className="flex min-h-72 flex-col justify-between gap-9 rounded-2xl bg-accent-soft p-8 transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 md:col-span-7 md:min-h-80 av-dots">
                <h3 className="max-w-[14ch] font-display text-3xl font-semibold leading-[1.05] tracking-tighter text-fg-primary sm:text-4xl">{t('p1Title')}</h3>
                <div className="grid gap-6">
                  <p className="max-w-[44ch] text-base leading-relaxed text-fg-default">{t('p1Body')}</p>
                  <ul className="flex flex-wrap gap-4">
                    {(['p1a', 'p1b', 'p1c'] as const).map((k) => <li key={k} className={CHIP}>{t(k)}</li>)}
                  </ul>
                </div>
              </article>
              {/* B: marca */}
              <article className="flex min-h-72 flex-col justify-between gap-9 rounded-2xl bg-bg-inverse p-8 text-fg-on-strong transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 md:col-span-5 md:min-h-80">
                <h3 className="font-display text-3xl font-semibold leading-[1.05] tracking-tighter sm:text-4xl">{t('p2Title')}</h3>
                <p className="max-w-[34ch] text-base leading-relaxed opacity-80">{t('p2Body')}</p>
              </article>
              {/* C: matrícula */}
              <article className="flex min-h-72 flex-col justify-between gap-9 rounded-2xl border border-border-subtle bg-bg-surface p-8 transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 md:col-span-5">
                <h3 className="font-display text-2xl font-semibold leading-[1.1] tracking-tighter text-fg-primary sm:text-3xl">{t('p3Title')}</h3>
                <p className="text-base leading-relaxed text-fg-muted">{t('p3Body')}</p>
              </article>
              {/* D: respaldos */}
              <article className="flex min-h-72 flex-col justify-between gap-9 rounded-2xl bg-accent p-8 text-fg-on-brand transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 md:col-span-3">
                <h3 className="font-display text-2xl font-semibold leading-[1.1] tracking-tighter sm:text-3xl">{t('p4Title')}</h3>
                <p className="text-base leading-relaxed">{t('p4Body')}</p>
              </article>
              {/* E: permisos */}
              <article className="flex min-h-72 flex-col justify-between gap-9 rounded-2xl bg-accent-soft p-8 transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 md:col-span-4 av-stripes">
                <h3 className="font-display text-2xl font-semibold leading-[1.1] tracking-tighter text-fg-primary sm:text-3xl">{t('p5Title')}</h3>
                <p className="text-base leading-relaxed text-fg-default">{t('p5Body')}</p>
              </article>
              {/* F: catálogo */}
              <article className="flex flex-col gap-8 rounded-2xl border border-border-subtle bg-bg-surface p-8 transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 md:col-span-12 md:flex-row md:items-center md:justify-between md:gap-12">
                <div className="grid gap-4 md:max-w-[52ch]">
                  <h3 className="font-display text-2xl font-semibold leading-[1.1] tracking-tighter text-fg-primary sm:text-3xl">{t('p6Title')}</h3>
                  <p className="text-base leading-relaxed text-fg-muted">{t('p6Body')}</p>
                </div>
                <ul className="flex flex-wrap gap-4">
                  {(['p6a', 'p6b', 'p6c', 'p6d'] as const).map((k) => <li key={k} className="rounded-full bg-bg-sunken px-6 py-4 text-sm font-medium text-fg-default">{t(k)}</li>)}
                </ul>
              </article>
            </div>
          </div>
        </section>

        {/* PARA QUIÉN */}
        <section className="py-12 lg:py-13">
          <div className={WRAP}><AudienceTabs /></div>
        </section>

        {/* DIRECTORIO */}
        {hasDirectory ? (
          <section id="instituciones" className="scroll-mt-9 py-12 lg:py-13">
            <div className={`${WRAP} grid gap-10`}>
              <div className="grid gap-5">
                <span className="ds-overline text-accent">{t('dirOverline')}</span>
                <h2 className={`${H2} max-w-[18ch]`}>{t('dirTitle')}</h2>
                <p className="max-w-[56ch] text-base leading-relaxed text-fg-muted sm:text-lg">{t('dirBody')}</p>
              </div>
              <DirectorySection items={directory} />
              <div className="flex flex-col items-start gap-6 rounded-2xl bg-bg-inverse p-8 text-fg-on-strong sm:flex-row sm:items-center sm:justify-between sm:p-10">
                <p className="max-w-[28ch] font-display text-2xl font-semibold leading-[1.1] tracking-tighter sm:text-3xl">{t('dirCta')}</p>
                <Link variant="button" size="lg" href="#crear" className="active:scale-[0.97]">{t('cta')}</Link>
              </div>
            </div>
          </section>
        ) : null}

        {/* CTA FINAL */}
        <section className="pb-12 pt-6 lg:pb-13">
          <div className={WRAP}>
            <div className="flex flex-col gap-9 rounded-2xl bg-accent p-9 text-fg-on-brand sm:p-12 lg:flex-row lg:items-center lg:justify-between lg:p-12">
              <h2 className="max-w-[16ch] font-display text-4xl font-semibold leading-[1.02] tracking-tighter sm:text-5xl lg:text-6xl">{t('finalTitle')}</h2>
              <a href="#crear" className="inline-flex h-control-lg items-center justify-center self-start rounded-lg bg-white px-9 text-base font-semibold text-neutral-1000 transition-transform duration-150 ease-out hover:bg-neutral-100 focus-visible:focus-ring active:scale-[0.97] lg:self-auto">
                {t('cta')}
              </a>
            </div>
          </div>
        </section>
      </main>

      {/* FOOTER */}
      <footer className="pb-11">
        <div className={`${WRAP} grid gap-9 border-t border-border-subtle pt-10`}>
          <div className="flex flex-col gap-9 md:flex-row md:justify-between">
            <div className="grid max-w-[32ch] gap-5">
              <img src="/brand/logo-lockup.svg" alt="Aulas Virtuales" width={170} height={34} className="h-8 w-auto" />
              <p className="text-sm leading-relaxed text-fg-muted">{t('footerTagline')}</p>
            </div>
            <nav aria-label={t('footerNav')} className="flex flex-wrap gap-x-12 gap-y-7 text-sm">
              <div className="grid content-start gap-1">
                <span className="py-3 font-semibold text-fg-primary">{t('footerProduct')}</span>
                <a className="py-3 text-fg-muted hover:text-accent" href="#como">{t('navHow')}</a>
                <a className="py-3 text-fg-muted hover:text-accent" href="#producto">{t('navProduct')}</a>
              </div>
              <div className="grid content-start gap-1">
                <span className="py-3 font-semibold text-fg-primary">{t('footerCommunity')}</span>
                {hasDirectory ? <a className="py-3 text-fg-muted hover:text-accent" href="#instituciones">{t('navInstitutions')}</a> : null}
                <a className="py-3 text-fg-muted hover:text-accent" href="/register">{t('cta')}</a>
                {accessHref ? <a className="py-3 text-fg-muted hover:text-accent" href={accessHref}>{tp('platformAccess')}</a> : null}
              </div>
            </nav>
          </div>
          <p className="text-sm text-fg-muted">{t('footerRights', { year: new Date().getFullYear() })}</p>
        </div>
      </footer>
    </div>
  );
}
