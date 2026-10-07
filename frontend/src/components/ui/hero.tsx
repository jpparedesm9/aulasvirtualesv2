import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export function Hero({ eyebrow, title, subtitle, action, className }: { eyebrow?: ReactNode; title: ReactNode; subtitle?: ReactNode; action?: ReactNode; className?: string }) {
  return (
    <div className={cn('flex flex-col gap-8 sm:flex-row sm:items-center sm:justify-between', className)}>
      <div>
        {eyebrow ? <div className="mb-4 inline-flex items-center gap-4 rounded-full bg-accent-soft px-5 py-2 text-xs font-medium text-fg-link"><span aria-hidden className="size-1.5 rounded-full bg-accent" />{eyebrow}</div> : null}
        <h1 className="text-stat font-semibold leading-tight tracking-tighter text-fg-primary">{title}</h1>
        {subtitle ? <p className="mt-2 text-sm text-fg-muted">{subtitle}</p> : null}
      </div>
      {action}
    </div>
  );
}
