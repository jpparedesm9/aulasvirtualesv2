'use client';
import { ChevronRight } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useEffect, useId, type ReactNode } from 'react';
import { setNavOpen, useNavOpenPrefs } from '@/lib/nav/nav-open';
import { cn } from '@/lib/utils/cn';
import { Brand } from './brand';
import { NavItem } from './nav-item';
import { containsActive, isGroup, itemActive, type NavEntry, type NavGroup, type NavSection } from './nav-config';

const chevron = (open: boolean) => (
  <ChevronRight aria-hidden strokeWidth={1.75} className={cn('size-icon-sm shrink-0 text-fg-muted transition-transform duration-150 motion-reduce:transition-none', open && 'rotate-90')} />
);

/** Abierto si el usuario lo eligió; si no, cuando contiene la página actual (o la sección pide empezar abierta). */
function useOpen(id: string, active: boolean, defaultOpen = false) {
  const prefs = useNavOpenPrefs();
  const pref = prefs[id];
  // Al llegar a una página de un agrupador que el usuario había plegado, se olvida esa preferencia: la página actual siempre queda a la vista.
  useEffect(() => { if (active && pref === false) setNavOpen(id, undefined); }, [active, pref, id]);
  const open = pref ?? (active || defaultOpen);
  return [open, () => setNavOpen(id, !open)] as const;
}

function Group({ group, currentPath }: { group: NavGroup; currentPath: string }) {
  const active = containsActive(group.items, currentPath);
  const [open, toggle] = useOpen(group.id, active);
  const panel = useId();
  const Icon = group.icon;
  return (
    <div>
      <button type="button" aria-expanded={open} aria-controls={panel} onClick={toggle}
        className="flex w-full items-center gap-2.5 rounded-sm px-2.5 py-1.5 text-left text-sm text-fg-default transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring">
        <Icon className={cn('size-icon shrink-0', active ? 'text-accent' : 'text-fg-muted')} strokeWidth={1.75} aria-hidden />
        <span className={cn('flex-1 truncate', active && !open && 'font-medium text-fg-primary')}>{group.label}</span>
        {chevron(open)}
      </button>
      <ul id={panel} hidden={!open} className="ml-[1.125rem] mt-0.5 flex flex-col gap-0.5 border-l border-border-subtle pl-2">
        {group.items.map((item) => <li key={item.href}><NavItem item={item} active={itemActive(item, currentPath)} /></li>)}
      </ul>
    </div>
  );
}

function Entries({ entries, currentPath }: { entries: NavEntry[]; currentPath: string }) {
  return entries.map((e) => (isGroup(e)
    ? <Group key={e.id} group={e} currentPath={currentPath} />
    : <NavItem key={e.href} item={e} active={itemActive(e, currentPath)} />));
}

function Section({ section, name, currentPath }: { section: NavSection; name: string; currentPath: string }) {
  const panel = useId();
  const active = containsActive(section.items, currentPath);
  const [open, toggle] = useOpen(section.id ?? name, active, section.defaultOpen);
  if (!section.collapsible || !section.label) {
    return (
      <nav aria-label={name} className="flex flex-col gap-0.5">
        {section.label ? <p className="ds-overline px-2.5 pb-1.5">{section.label}</p> : null}
        <Entries entries={section.items} currentPath={currentPath} />
      </nav>
    );
  }
  return (
    <nav aria-label={name} className="flex flex-col gap-0.5">
      <button type="button" aria-expanded={open} aria-controls={panel} onClick={toggle}
        className="ds-overline flex items-center gap-2 rounded-sm px-2.5 pb-1.5 pt-0.5 text-left hover:text-fg-primary focus-visible:focus-ring">
        <span className="flex-1 truncate">{section.label}</span>{chevron(open)}
      </button>
      <div id={panel} hidden={!open} className="flex flex-col gap-0.5"><Entries entries={section.items} currentPath={currentPath} /></div>
    </nav>
  );
}

export function Sidebar({ nav, brand, currentPath, footer }: { nav: NavSection[]; brand: { name: string; logoUrl?: string | null }; currentPath: string; footer?: ReactNode }) {
  const t = useTranslations('nav');
  const tc = useTranslations('common');
  return (
    <div data-testid="sidebar" className="flex h-full w-[var(--sidebar-width)] flex-col gap-6 overflow-y-auto border-r border-border-subtle bg-bg-sidebar p-5">
      <div className="px-4 py-2"><Brand name={brand.name} logoUrl={brand.logoUrl} href="/" title={tc('goHome')} /></div>
      {nav.map((section, i) => (
        <Section key={section.id ?? section.label ?? i} section={section} currentPath={currentPath}
          name={section.label ?? (nav.length > 1 ? `${t('workspace')} ${i + 1}` : t('workspace'))} />
      ))}
      {footer ? <div className="mt-auto border-t border-border-subtle pt-5">{footer}</div> : null}
    </div>
  );
}
