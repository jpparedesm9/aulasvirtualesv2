import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export function Widget({ title, action, children, className }: { title: ReactNode; action?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={cn('rounded-xl bg-bg-surface p-7 ring-1 ring-inset ring-border-subtle', className)}>
      <header className="mb-6 flex items-center justify-between gap-6"><h2 className="text-sm font-semibold text-fg-primary">{title}</h2>{action}</header>
      {children}
    </section>
  );
}
