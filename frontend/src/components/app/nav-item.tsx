'use client';
import NextLink, { useLinkStatus } from 'next/link';
import { useEffect } from 'react';
import { beginNavigation } from '@/lib/nav/pending';
import { cn } from '@/lib/utils/cn';
import type { NavItemDef } from './nav-config';

/**
 * Dentro del <Link> (`useLinkStatus` lo exige): registra la navegación pendiente para la barra/esqueleto globales y pinta un punto que
 * aparece a los 150 ms por CSS (invisible antes, así una navegación rápida no parpadea).
 */
function Pending() {
  const { pending } = useLinkStatus();
  useEffect(() => (pending ? beginNavigation() : undefined), [pending]);
  return pending ? <span data-testid="nav-item-pending" aria-hidden="true" className="ml-auto size-1.5 shrink-0 animate-in fade-in-0 rounded-full bg-accent duration-150 [animation-delay:150ms] [animation-fill-mode:backwards] motion-reduce:animate-none" /> : null;
}

export function NavItem({ item, active, horizontal }: { item: NavItemDef; active: boolean; horizontal?: boolean }) {
  const Icon = item.icon;
  return (
    <NextLink href={item.href} aria-current={active ? 'page' : undefined}
      className={cn('relative flex items-center gap-2.5 rounded-sm px-2.5 py-1.5 text-sm text-fg-default transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring',
        active && 'bg-bg-surface font-medium text-fg-primary shadow-xs ring-1 ring-inset ring-border-subtle', horizontal && 'py-4')}>
      <Icon className={cn('size-icon shrink-0', active ? 'text-accent' : 'text-fg-muted')} strokeWidth={1.75} aria-hidden />
      <span className="truncate">{item.label}</span>
      {item.pill ? <span className={cn('ml-auto rounded-full px-1.5 text-2xs font-semibold', active ? 'bg-accent-soft text-fg-link' : 'bg-fill-subtle text-fg-muted')}>{item.pill}</span> : null}
      <Pending />
      {item.dot ? <span aria-hidden className="ml-auto size-1.5 rounded-full bg-coral-500" /> : null}
    </NextLink>
  );
}
