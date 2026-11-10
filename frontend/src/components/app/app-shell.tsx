'use client';
import { useTranslations } from 'next-intl';
import { useState, type ReactNode } from 'react';
import { CommandPalette, Sheet, SheetContent, useCommandPalette, type CommandItem } from '@/components/ui';
import { Brand } from './brand';
import { DataSaverBadge } from './data-saver';
import { LocaleSwitcher } from './locale-switcher';
import { NavigationFeedback } from './navigation-feedback';
import { isGroup, type NavSection } from './nav-config';
import { TopNavEntries } from './top-nav';
import { Sidebar } from './sidebar';
import { TopBar } from './top-bar';
import { UserMenu } from './user-menu';

export interface AppShellProps {
  nav: NavSection[];
  user: { name: string; email: string; avatarUrl?: string | null };
  brand: { name: string; logoUrl?: string | null };
  navStyle: 'sidebar' | 'topbar';
  currentPath: string;
  rail?: ReactNode;
  /** Franja a todo el ancho sobre el shell (p. ej. aviso de mantenimiento): en flujo, se desplaza con la página. */
  banner?: ReactNode;
  commands?: CommandItem[];
  /** Hueco de la cabecera para la campana de avisos (solo el shell de institución); va antes del selector de idioma. */
  notifications?: ReactNode;
  onLogout?: () => void;
  profileHref?: string | null;
  supportedLocales?: readonly string[];
  /** Se invoca tras guardar la cookie de idioma y antes de refrescar (p. ej. para persistir `me.locale`). */
  onLocaleChange?: (locale: string) => Promise<void> | void;
  children: ReactNode;
}

export function AppShell({ nav, user, brand, navStyle, currentPath, rail, banner, commands, notifications, onLogout, profileHref, supportedLocales, onLocaleChange, children }: AppShellProps) {
  const t = useTranslations('common');
  const [menuOpen, setMenuOpen] = useState(false);
  // El menú móvil se cierra al navegar (la ruta cambia pero AppShell sigue montado): se ajusta el estado durante el render.
  const [seenPath, setSeenPath] = useState(currentPath);
  if (seenPath !== currentPath) { setSeenPath(currentPath); setMenuOpen(false); }
  const palette = useCommandPalette();
  const items: CommandItem[] = commands ?? nav.flatMap((s) => s.items.flatMap((e) => (isGroup(e)
    ? e.items.map((i) => ({ id: i.href, label: i.label, href: i.href, group: s.label ? `${s.label} › ${e.label}` : e.label }))
    : [{ id: e.href, label: e.label, href: e.href, group: s.label }])));
  const trailing = <><DataSaverBadge />{notifications}<LocaleSwitcher supported={supportedLocales} onChange={onLocaleChange} /><UserMenu user={user} onLogout={onLogout} profileHref={profileHref} /></>;

  const skipLink = (
    <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:focus-ring">{t('skipToContent')}</a>
  );
  const shell = (
    <div className={banner ? 'flex min-h-0 flex-1 bg-bg-app' : 'flex min-h-dvh bg-bg-app'}>
      {banner ? null : skipLink}
      {navStyle === 'sidebar' ? (
        <>
          <div className="hidden sidebar:sticky sidebar:top-0 sidebar:block sidebar:h-dvh"><Sidebar nav={nav} brand={brand} currentPath={currentPath} /></div>
          <Sheet open={menuOpen} onOpenChange={setMenuOpen}>
            <SheetContent side="left" title={brand.name} closeLabel={t('closeMenu')}><Sidebar nav={nav} brand={brand} currentPath={currentPath} /></SheetContent>
          </Sheet>
        </>
      ) : null}
      <div className="flex min-w-0 flex-1 flex-col">
        <TopBar onOpenMenu={navStyle === 'sidebar' ? () => setMenuOpen(true) : undefined} onOpenCommand={() => palette.setOpen(true)}
          leading={navStyle === 'topbar' ? <Brand name={brand.name} logoUrl={brand.logoUrl} href="/" title={t('goHome')} /> : null} trailing={trailing} />
        {navStyle === 'topbar' ? (
          <div className="border-b border-border-subtle bg-bg-app px-6 sm:px-[1.75rem]">
            {nav.map((s, i) => (
              <nav key={s.label ?? i} aria-label={s.label ?? (nav.length > 1 ? `${t('appName')} ${i + 1}` : t('appName'))} className="flex gap-2 overflow-x-auto py-2">
                <TopNavEntries section={s} currentPath={currentPath} />
              </nav>
            ))}
          </div>
        ) : null}
        <div className="flex flex-1 gap-[1.75rem] px-6 py-[1.75rem] sm:px-9">
          <main id="main" tabIndex={-1} className="mx-auto w-full max-w-[var(--content-max)] flex-1 outline-none"><NavigationFeedback>{children}</NavigationFeedback></main>
          {rail ? <aside aria-label={t('rail')} className="hidden w-[var(--rail-width)] shrink-0 xl:block">{rail}</aside> : null}
        </div>
      </div>
      <CommandPalette open={palette.open} onOpenChange={palette.setOpen} items={items} placeholder={t('commandPlaceholder')} emptyLabel={t('commandEmpty')} />
    </div>
  );
  // Con franja, el salto al contenido va antes que ella (primera parada del tabulador).
  return banner ? <div className="relative flex min-h-dvh flex-col bg-bg-app">{skipLink}{banner}{shell}</div> : shell;
}
