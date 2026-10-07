'use client';
import NextLink from 'next/link';
import { cn } from '@/lib/utils/cn';
import type { NavItemDef } from './nav-config';

export function NavItem({ item, active, horizontal }: { item: NavItemDef; active: boolean; horizontal?: boolean }) {
  const Icon = item.icon;
  return (
    <NextLink href={item.href} aria-current={active ? 'page' : undefined}
      className={cn('relative flex items-center gap-2.5 rounded-sm px-2.5 py-1.5 text-sm text-fg-default transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring',
        active && 'bg-bg-surface font-medium text-fg-primary shadow-xs ring-1 ring-inset ring-border-subtle', horizontal && 'py-4')}>
      <Icon className={cn('size-icon shrink-0', active ? 'text-accent' : 'text-fg-muted')} strokeWidth={1.75} aria-hidden />
      <span className="truncate">{item.label}</span>
      {item.pill ? <span className={cn('ml-auto rounded-full px-1.5 text-2xs font-semibold', active ? 'bg-accent-soft text-fg-link' : 'bg-fill-subtle text-fg-muted')}>{item.pill}</span> : null}
      {item.dot ? <span aria-hidden className="ml-auto size-1.5 rounded-full bg-coral-500" /> : null}
    </NextLink>
  );
}
