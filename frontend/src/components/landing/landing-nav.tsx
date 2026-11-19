'use client';
import { Menu, X } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, useTransition, type ReactNode } from 'react';
import { AulasLogo } from '@/components/brand/aulas-logo';
import { buttonVariants } from '@/components/ui/button';
import { LOCALE_NAMES, SUPPORTED_LOCALES, type Locale } from '@/lib/i18n/locale';
import { cn } from '@/lib/utils/cn';

/** Al llegar al formulario del hero con un enlace interno, deja el cursor en el campo del nombre. */
function focusHero() {
  setTimeout(() => document.getElementById('landing-name')?.focus({ preventScroll: true }), 400);
}

/** Enlace a `#crear` que además enfoca el campo del nombre. */
export function FocusLink({ className, children }: { className?: string; children: ReactNode }) {
  return <a href="#crear" onClick={focusHero} className={className}>{children}</a>;
}

/** Cambia el idioma con el mismo contrato que el resto de la app: cookie por `POST /bff/locale` y refresco. */
function useSwitchLocale() {
  const router = useRouter();
  const [pending, start] = useTransition();
  const change = (l: Locale) => start(async () => {
    const res = await fetch('/bff/locale', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ locale: l }) }).catch(() => null);
    if (res?.ok) router.refresh();
  });
  return { change, pending };
}

/** Pie de página (verde bosque): los dos idiomas a la vista. */
export function LocaleButtons() {
  const t = useTranslations('landing');
  const locale = useLocale();
  const { change, pending } = useSwitchLocale();
  return (
    <div role="group" aria-label={t('langLabel')} className="flex gap-2">
      {SUPPORTED_LOCALES.map((l) => (
        <button key={l} type="button" aria-pressed={l === locale} disabled={pending} onClick={() => change(l)}
          className={cn('h-control rounded-md px-5 text-sm font-medium text-white transition-colors focus-visible:focus-ring-inverse',
            l === locale ? 'bg-white/15' : 'text-forest-200 hover:bg-white/10 hover:text-white')}>
          {LOCALE_NAMES[l]}
        </button>
      ))}
    </div>
  );
}

interface NavLink { href: string; label: string }

/**
 * Barra superior fija sobre el verde bosque de la marca (el mismo campo que el hero, sin corte entre ambos): logotipo blanco, enlaces a
 * secciones, idioma, «Entrar a mi aula» y el CTA en blanco; en pantallas pequeñas, menú desplegable.
 */
export function LandingNav({ links }: { links: NavLink[] }) {
  const t = useTranslations('landing');
  const locale = useLocale();
  const { change, pending } = useSwitchLocale();
  const [open, setOpen] = useState(false);
  const other: Locale = locale === 'es' ? 'en' : 'es';
  const linkCls = 'rounded-md px-5 py-4 text-sm text-forest-100 transition-colors hover:bg-white/10 hover:text-white focus-visible:focus-ring-inverse';

  return (
    <header className="sticky top-0 z-20 border-b border-white/10 bg-forest-600 selection:bg-white selection:text-forest-700">
      <nav aria-label={t('navLabel')} className="mx-auto flex h-16 w-full max-w-7xl items-center gap-6 px-6 sm:px-9 lg:px-10">
        <a href="#top" aria-label="AulasVirtuales" className="shrink-0 rounded-sm focus-visible:focus-ring-inverse">
          <AulasLogo tone="on-dark" />
        </a>
        <ul className="ml-4 hidden items-center gap-1 xl:flex">
          {links.map((l) => <li key={l.href}><a href={l.href} className={linkCls}>{l.label}</a></li>)}
        </ul>
        <div className="ml-auto flex items-center gap-3">
          <button type="button" disabled={pending} onClick={() => change(other)} aria-label={`${t('langLabel')}: ${LOCALE_NAMES[other]}`}
            className="h-control min-w-control rounded-md px-4 text-sm font-medium text-forest-100 transition-colors hover:bg-white/10 hover:text-white focus-visible:focus-ring-inverse max-sm:hidden">
            {LOCALE_NAMES[other]}
          </button>
          <a href="#entrar" className={cn(linkCls, 'hidden font-medium text-white md:inline-flex')}>{t('navEnter')}</a>
          {/* En pantallas muy estrechas (≈ 350 px o menos) el botón no cabe junto al logotipo y al menú: pasa a ser la primera opción del menú desplegable. */}
          <FocusLink className={cn(buttonVariants({ size: 'md' }), 'bg-white text-forest-700 hover:bg-forest-50 active:bg-forest-100 focus-visible:focus-ring-inverse max-[21.875rem]:hidden')}>{t('cta')}</FocusLink>
          <button type="button" aria-expanded={open} aria-controls="landing-menu" aria-label={open ? t('closeMenu') : t('menu')} onClick={() => setOpen((v) => !v)}
            className="grid size-control place-items-center rounded-md bg-white/10 text-white hover:bg-white/15 focus-visible:focus-ring-inverse xl:hidden">
            {open ? <X aria-hidden className="size-icon-lg" /> : <Menu aria-hidden className="size-icon-lg" />}
          </button>
        </div>
      </nav>
      {open ? (
        <div id="landing-menu" className="border-t border-white/10 bg-forest-600 px-6 pb-6 pt-4 sm:px-9 xl:hidden">
          <ul className="grid gap-1">
            <li className="min-[21.9rem]:hidden">
              <FocusLink className={cn(buttonVariants({ size: 'lg' }), 'w-full bg-white text-forest-700 hover:bg-forest-50 focus-visible:focus-ring-inverse')}>{t('cta')}</FocusLink>
            </li>
            {[...links, { href: '#entrar', label: t('navEnter') }].map((l) => (
              <li key={l.href}><a href={l.href} onClick={() => setOpen(false)} className="block rounded-md px-5 py-5 text-base text-white hover:bg-white/10 focus-visible:focus-ring-inverse">{l.label}</a></li>
            ))}
            {/* Bajo `sm` el botón de idioma de la barra no cabe: el cambio de idioma vive aquí. */}
            <li className="sm:hidden">
              <button type="button" disabled={pending} onClick={() => { setOpen(false); change(other); }} aria-label={`${t('langLabel')}: ${LOCALE_NAMES[other]}`}
                className="block w-full rounded-md px-5 py-5 text-left text-base text-forest-100 hover:bg-white/10 hover:text-white focus-visible:focus-ring-inverse">{LOCALE_NAMES[other]}</button>
            </li>
          </ul>
        </div>
      ) : null}
    </header>
  );
}
