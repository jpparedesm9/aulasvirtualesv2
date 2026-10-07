import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

const ART = {
  empty: <svg viewBox="0 0 120 80" className="h-20 w-30" aria-hidden><rect x="14" y="18" width="92" height="52" rx="12" className="fill-fill-subtle" /><rect x="26" y="30" width="44" height="6" rx="3" className="fill-border-default" /><rect x="26" y="44" width="68" height="6" rx="3" className="fill-border-subtle" /><circle cx="94" cy="26" r="10" className="fill-accent-soft" /></svg>,
  search: <svg viewBox="0 0 120 80" className="h-20 w-30" aria-hidden><circle cx="52" cy="38" r="22" className="fill-fill-subtle stroke-border-default" strokeWidth="3" /><path d="M68 54l20 18" className="stroke-border-default" strokeWidth="6" strokeLinecap="round" /><circle cx="52" cy="38" r="8" className="fill-accent-soft" /></svg>,
  success: <svg viewBox="0 0 120 80" className="h-20 w-30" aria-hidden><circle cx="60" cy="40" r="28" className="fill-status-success-soft" /><path d="M46 41l9 9 19-20" className="stroke-status-success" strokeWidth="5" strokeLinecap="round" strokeLinejoin="round" fill="none" /></svg>,
} as const;

export function EmptyState({ title, description, action, illustration = 'empty', className }: { title: ReactNode; description?: ReactNode; action?: ReactNode; illustration?: keyof typeof ART; className?: string }) {
  return (
    <div className={cn('flex flex-col items-center justify-center gap-5 rounded-xl border border-dashed border-border-default bg-bg-surface px-8 py-11 text-center', className)}>
      {ART[illustration]}
      <h3 className="text-base font-semibold text-fg-primary">{title}</h3>
      {description ? <p className="max-w-sm text-sm text-fg-muted">{description}</p> : null}
      {action ? <div className="mt-4">{action}</div> : null}
    </div>
  );
}
