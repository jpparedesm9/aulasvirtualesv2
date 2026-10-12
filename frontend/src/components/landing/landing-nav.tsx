'use client';
import { Menu, X } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, useTransition, type ReactNode } from 'react';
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

/** Pie de página: los dos idiomas a la vista. */
export function LocaleButtons() {
  const t = useTranslations('landing');
  const locale = useLocale();
  const { change, pending } = useSwitchLocale();
  return (
    <div role="group" aria-label={t('langLabel')} className="flex gap-2">
      {SUPPORTED_LOCALES.map((l) => (
        <button key={l} type="button" aria-pressed={l === locale} disabled={pending} onClick={() => change(l)}
          className={cn('h-control rounded-md px-5 text-sm font-medium text-fg-primary transition-colors focus-visible:focus-ring',
            l === locale ? 'bg-fill-subtle-hover' : 'hover:bg-fill-subtle')}>
          {LOCALE_NAMES[l]}
        </button>
      ))}
    </div>
  );
}

interface NavLink { href: string; label: string }

/** Barra superior fija: enlaces a secciones, idioma, «Entrar a mi aula» y el CTA; en pantallas pequeñas, menú desplegable. */
export function LandingNav({ links }: { links: NavLink[] }) {
  const t = useTranslations('landing');
  const locale = useLocale();
  const { change, pending } = useSwitchLocale();
  const [open, setOpen] = useState(false);
  const other: Locale = locale === 'es' ? 'en' : 'es';
  const linkCls = 'rounded-md px-5 py-4 text-sm text-fg-muted transition-colors hover:bg-fill-subtle hover:text-fg-primary focus-visible:focus-ring';

  return (
    <header className="sticky top-0 z-20 border-b border-border-subtle bg-bg-app/95 backdrop-blur">
      <nav aria-label={t('navLabel')} className="mx-auto flex h-16 w-full max-w-7xl items-center gap-6 px-6 sm:px-9 lg:px-10">
        <a href="#top" aria-label="AulasVirtuales" className="shrink-0 rounded-sm focus-visible:focus-ring">
          <img src="/brand/logo-lockup.svg" alt="AulasVirtuales" width={150} height={30} className="h-7 w-auto" />
        </a>
        <ul className="ml-4 hidden items-center gap-1 lg:flex">
          {links.map((l) => <li key={l.href}><a href={l.href} className={linkCls}>{l.label}</a></li>)}
        </ul>
        <div className="ml-auto flex items-center gap-3">
          <button type="button" disabled={pending} onClick={() => change(other)} aria-label={`${t('langLabel')}: ${LOCALE_NAMES[other]}`}
            className="h-control min-w-control rounded-md px-4 font-mono text-xs font-medium uppercase text-fg-muted transition-colors hover:bg-fill-subtle focus-visible:focus-ring">
            {other}
          </button>
          <a href="#entrar" className={cn(linkCls, 'hidden font-medium text-fg-default lg:inline-flex')}>{t('navEnter')}</a>
          <FocusLink className={cn(buttonVariants({ size: 'md' }), 'active:scale-[0.97]')}>{t('cta')}</FocusLink>
          <button type="button" aria-expanded={open} aria-controls="landing-menu" aria-label={open ? t('closeMenu') : t('menu')} onClick={() => setOpen((v) => !v)}
            className="grid size-control place-items-center rounded-md bg-fill-subtle focus-visible:focus-ring lg:hidden">
            {open ? <X aria-hidden className="size-icon-lg" /> : <Menu aria-hidden className="size-icon-lg" />}
          </button>
        </div>
      </nav>
      {open ? (
        <div id="landing-menu" className="border-t border-border-subtle px-6 pb-6 pt-4 sm:px-9 lg:hidden">
          <ul className="grid gap-1">
            {[...links, { href: '#entrar', label: t('navEnter') }].map((l) => (
              <li key={l.href}><a href={l.href} onClick={() => setOpen(false)} className="block rounded-md px-5 py-5 text-base text-fg-primary hover:bg-fill-subtle focus-visible:focus-ring">{l.label}</a></li>
            ))}
          </ul>
        </div>
      ) : null}
    </header>
  );
}
