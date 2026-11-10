'use client';
import { ChevronDown } from 'lucide-react';
import { AppLink } from '@/components/ui/app-link';
import { Fragment } from 'react';
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger } from '@/components/ui';
import { cn } from '@/lib/utils/cn';
import { NavItem } from './nav-item';
import { containsActive, isGroup, itemActive, type NavEntry, type NavItemDef, type NavSection } from './nav-config';

function MenuLink({ item, currentPath }: { item: NavItemDef; currentPath: string }) {
  const Icon = item.icon;
  const active = itemActive(item, currentPath);
  return (
    <DropdownMenuItem asChild>
      <AppLink href={item.href} aria-current={active ? 'page' : undefined} className={cn(active && 'font-medium text-fg-primary')}>
        <Icon className={active ? 'text-accent' : 'text-fg-muted'} strokeWidth={1.75} aria-hidden />{item.label}
      </AppLink>
    </DropdownMenuItem>
  );
}

/** Desplegable de la barra superior: el equivalente horizontal de un agrupador plegable del menú lateral. */
function Dropdown({ label, entries, currentPath }: { label: string; entries: NavEntry[]; currentPath: string }) {
  const active = containsActive(entries, currentPath);
  return (
    <DropdownMenu>
      <DropdownMenuTrigger className={cn('flex shrink-0 items-center gap-2 rounded-sm px-2.5 py-4 text-sm text-fg-default transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring focus-visible:-outline-offset-2',
        active && 'bg-bg-surface font-medium text-fg-primary shadow-xs ring-1 ring-inset ring-border-subtle')}>
        {label}<ChevronDown className="size-icon-sm text-fg-muted" strokeWidth={1.75} aria-hidden />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="start">
        {entries.map((e, i) => (isGroup(e) ? (
          <Fragment key={e.id}>
            {i > 0 ? <DropdownMenuSeparator /> : null}
            <DropdownMenuLabel>{e.label}</DropdownMenuLabel>
            {e.items.map((item) => <MenuLink key={item.href} item={item} currentPath={currentPath} />)}
          </Fragment>
        ) : <MenuLink key={e.href} item={e} currentPath={currentPath} />))}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

/** Entradas de una sección en la barra superior: ítems en línea; una sección plegable o un agrupador, como desplegable. */
export function TopNavEntries({ section, currentPath }: { section: NavSection; currentPath: string }) {
  if (section.collapsible && section.label) return <Dropdown label={section.label} entries={section.items} currentPath={currentPath} />;
  return section.items.map((e) => (isGroup(e)
    ? <Dropdown key={e.id} label={e.label} entries={e.items} currentPath={currentPath} />
    : <NavItem key={e.href} item={e} active={itemActive(e, currentPath)} horizontal />));
}
