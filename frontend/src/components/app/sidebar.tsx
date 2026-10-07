'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Brand } from './brand';
import { NavItem } from './nav-item';
import { isActive, type NavSection } from './nav-config';

export function Sidebar({ nav, brand, currentPath, footer }: { nav: NavSection[]; brand: { name: string; logoUrl?: string | null }; currentPath: string; footer?: ReactNode }) {
  const t = useTranslations('nav');
  return (
    <div data-testid="sidebar" className="flex h-full w-[var(--sidebar-width)] flex-col gap-6 overflow-y-auto border-r border-border-subtle bg-bg-sidebar p-5">
      <div className="px-4 py-2"><Brand name={brand.name} logoUrl={brand.logoUrl} href="/" /></div>
      {nav.map((section, i) => (
        <nav key={section.label ?? i} aria-label={section.label ?? (nav.length > 1 ? `${t('workspace')} ${i + 1}` : t('workspace'))} className="flex flex-col gap-0.5">
          {section.label ? <p className="ds-overline px-2.5 pb-1.5">{section.label}</p> : null}
          {section.items.map((item) => <NavItem key={item.href} item={item} active={isActive(item.href, currentPath, item.exact)} />)}
        </nav>
      ))}
      {footer ? <div className="mt-auto border-t border-border-subtle pt-5">{footer}</div> : null}
    </div>
  );
}
