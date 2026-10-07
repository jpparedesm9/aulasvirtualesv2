'use client';
import { Menu, Search } from 'lucide-react';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { IconButton } from '@/components/ui';

export function TopBar({ onOpenMenu, onOpenCommand, leading, trailing }: { onOpenMenu?: () => void; onOpenCommand?: () => void; leading?: ReactNode; trailing?: ReactNode }) {
  const t = useTranslations('common');
  return (
    <header className="flex h-[var(--topbar-height)] shrink-0 items-center gap-6 border-b border-border-subtle bg-bg-app px-6 sm:px-[1.75rem]">
      {onOpenMenu ? <IconButton label={t('openMenu')} variant="ghost" className="sidebar:hidden" onClick={onOpenMenu}><Menu className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
      {leading}
      {onOpenCommand ? (
        <button type="button" onClick={onOpenCommand} className="flex h-control-sm min-w-0 max-w-md flex-1 items-center gap-4 rounded-md border border-border-subtle bg-bg-surface px-5 text-sm text-fg-muted hover:border-border-default focus-visible:focus-ring">
          <Search className="size-icon" strokeWidth={1.75} aria-hidden /><span className="flex-1 truncate text-left">{t('commandPlaceholder')}</span>
          <kbd className="rounded-xs bg-fill-subtle px-1.5 py-0.5 font-mono text-2xs">⌘K</kbd>
        </button>
      ) : <div className="flex-1" />}
      <div className="ml-auto flex shrink-0 items-center gap-4">{trailing}</div>
    </header>
  );
}
