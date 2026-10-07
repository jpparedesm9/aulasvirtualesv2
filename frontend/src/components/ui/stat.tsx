import type { ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface StatProps { label: ReactNode; value: ReactNode; delta?: ReactNode; trend?: 'up' | 'down' | 'flat'; icon?: ReactNode; tone?: 'default' | 'accent' | 'success' | 'xp'; className?: string }
const VALUE_TONE = { default: 'text-fg-primary', accent: 'text-fg-link', success: 'text-status-success-fg', xp: 'text-status-xp-fg' } as const;

export function Stat({ label, value, delta, trend = 'flat', icon, tone = 'default', className }: StatProps) {
  return (
    <div className={cn('rounded-lg bg-bg-surface p-8 ring-1 ring-inset ring-border-subtle', className)}>
      <div className="flex items-center gap-4 text-xs font-medium text-fg-muted [&_svg]:size-icon-sm">{icon}{label}</div>
      <div className={cn('ds-numeral mt-4 text-stat', VALUE_TONE[tone])}>{value}</div>
      {delta ? <div data-trend={trend} className={cn('mt-4 text-xs font-semibold', trend === 'up' && 'text-status-success-fg', trend === 'down' && 'text-status-warning-fg', trend === 'flat' && 'text-fg-muted')}>{delta}</div> : null}
    </div>
  );
}
