import { Archive, BookOpen, ChevronDown, FolderTree, Palette, ShieldCheck, UsersRound, type LucideIcon } from 'lucide-react';
import { getTranslations } from 'next-intl/server';
import type { ReactNode } from 'react';
import { Link } from '@/components/ui/link';
import type { DirectoryItem } from '@/lib/landing/directory';
import { initials } from '@/lib/landing/slug';
import { AudienceTabs } from './audience-tabs';
import { DirectorySection } from './directory-section';
import { HeroStudio } from './hero-studio';
import { InstitutionFinder } from './institution-finder';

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

type Tone = 'soft' | 'dark' | 'brand' | 'plain';
const TILE_TONE: Record<Tone, { box: string; body: string; icon: string }> = {
  soft: { box: 'bg-accent-soft text-fg-primary', body: 'text-fg-default', icon: 'text-accent' },
  dark: { box: 'bg-bg-inverse text-fg-on-strong', body: 'opacity-80', icon: 'text-fg-on-strong' },
  brand: { box: 'bg-accent text-fg-on-brand', body: 'opacity-90', icon: 'text-fg-on-brand' },
  plain: { box: 'border border-border-subtle bg-bg-surface text-fg-primary', body: 'text-fg-muted', icon: 'text-accent' },
};

/** Celda del bento: icono, título, descripción y, opcionalmente, etiquetas al pie. */
function Tile({ icon: Icon, title, body, tone, className, children }: { icon: LucideIcon; title: string; body: string; tone: Tone; className: string; children?: ReactNode }) {
  const c = TILE_TONE[tone];
  return (
    <article className={`flex flex-col gap-7 rounded-2xl p-8 transition-transform duration-200 ease-out hover:-translate-y-1 sm:p-10 ${c.box} ${className}`}>
      <Icon aria-hidden className={`size-9 ${c.icon}`} strokeWidth={1.5} />
      <div className="grid gap-4">
        <h3 className="font-display text-2xl font-semibold leading-[1.1] tracking-tighter sm:text-3xl">{title}</h3>
        <p className={`max-w-[46ch] text-base leading-relaxed ${c.body}`}>{body}</p>
      </div>
      {children ? <div className="mt-auto">{children}</div> : null}
    </article>
  );
}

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
          <div className="flex items-center gap-7">
            <a href="#entrar" className="hidden rounded-sm text-sm font-medium text-fg-default transition-colors hover:text-accent focus-visible:focus-ring sm:inline">{t('navEnter')}</a>
            <Link variant="button" size="md" href="#crear" className="active:scale-[0.97]">{t('cta')}</Link>
          </div>
        </div>
      </header>

      <main id="top">
        {/* HERO */}
        <section className="pb-12 pt-8 sm:pt-10 lg:pb-13">
          <div className={WRAP}>
            <HeroStudio
              baseDomain={baseDomain}
              directoryEnabled={directoryEnabled}
              intro={(
                <div className="grid gap-7">
                  <h1 className="animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both font-display text-4xl font-semibold leading-[1.04] tracking-tighter text-fg-primary duration-500 sm:text-5xl lg:text-6xl">
                    {t('heroTitleA')} {t('heroTitleB')}
                  </h1>
                  <p className="max-w-[46ch] animate-in fade-in-0 slide-in-from-bottom-4 fill-mode-both text-lg leading-relaxed text-fg-muted delay-100 duration-500 sm:text-xl">{t('heroSub')}</p>
                </div>
              )}
            />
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
              <Tile icon={BookOpen} tone="soft" className="md:col-span-7" title={t('p1Title')} body={t('p1Body')}>
                <ul className="flex flex-wrap gap-4">
                  {(['p1a', 'p1b', 'p1c'] as const).map((k) => <li key={k} className={CHIP}>{t(k)}</li>)}
                </ul>
              </Tile>
              <Tile icon={Palette} tone="dark" className="md:col-span-5" title={t('p2Title')} body={t('p2Body')} />
              <Tile icon={UsersRound} tone="plain" className="md:col-span-5" title={t('p3Title')} body={t('p3Body')} />
              <Tile icon={Archive} tone="brand" className="md:col-span-3" title={t('p4Title')} body={t('p4Body')} />
              <Tile icon={ShieldCheck} tone="soft" className="md:col-span-4" title={t('p5Title')} body={t('p5Body')} />
              <Tile icon={FolderTree} tone="plain" className="md:col-span-12" title={t('p6Title')} body={t('p6Body')}>
                <ul className="flex flex-wrap gap-4">
                  {(['p6a', 'p6b', 'p6c', 'p6d'] as const).map((k) => <li key={k} className="rounded-full bg-bg-sunken px-6 py-4 text-sm font-medium text-fg-default">{t(k)}</li>)}
                </ul>
              </Tile>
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

        {/* ENTRAR A MI AULA */}
        <section id="entrar" className="scroll-mt-9 py-12 lg:py-13">
          <div className={WRAP}>
            <div className="grid gap-9 rounded-2xl border border-border-subtle bg-bg-surface p-8 sm:p-10 lg:grid-cols-[minmax(0,5fr)_minmax(0,7fr)] lg:items-center lg:gap-12">
              <div className="grid gap-4">
                <h2 className="font-display text-3xl font-semibold tracking-tighter text-fg-primary sm:text-4xl">{t('findTitle')}</h2>
                <p className="max-w-[40ch] text-base leading-relaxed text-fg-muted sm:text-lg">{t('findBody')}</p>
              </div>
              <InstitutionFinder baseDomain={baseDomain} />
            </div>
          </div>
        </section>

        {/* PREGUNTAS FRECUENTES */}
        <section id="faq" className="scroll-mt-9 py-12 lg:py-13">
          <div className={`${WRAP} grid gap-10 lg:grid-cols-[minmax(0,4fr)_minmax(0,8fr)] lg:gap-12`}>
            <h2 className={H2}>{t('faqTitle')}</h2>
            <div className="border-t border-border-subtle">
              {(['1', '2', '3', '4', '5'] as const).map((n) => (
                <details key={n} className="group border-b border-border-subtle py-6">
                  <summary className="flex cursor-pointer list-none items-center justify-between gap-6 rounded-sm text-lg font-semibold text-fg-primary focus-visible:focus-ring [&::-webkit-details-marker]:hidden">
                    {t(`q${n}`)}
                    <ChevronDown aria-hidden className="size-icon-lg shrink-0 text-fg-muted transition-transform duration-200 ease-out group-open:rotate-180" />
                  </summary>
                  <p className="mt-5 max-w-[60ch] text-base leading-relaxed text-fg-muted">{t(`a${n}`)}</p>
                </details>
              ))}
            </div>
          </div>
        </section>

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
                <a className="py-3 text-fg-muted hover:text-accent" href="#entrar">{t('navEnter')}</a>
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
