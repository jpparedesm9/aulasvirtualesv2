import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export function KeyValue({ items, columns = 1, className }: { items: { label: ReactNode; value: ReactNode }[]; columns?: 1 | 2; className?: string }) {
  return (
    <dl className={cn('grid gap-x-9 gap-y-6', columns === 2 && 'sm:grid-cols-2', className)}>
      {items.map((it, i) => (
        <div key={i} className="grid gap-2">
          <dt className="text-xs font-medium text-fg-muted">{it.label}</dt>
          <dd className="text-sm text-fg-primary [overflow-wrap:anywhere]">{it.value}</dd>
        </div>
      ))}
    </dl>
  );
}
