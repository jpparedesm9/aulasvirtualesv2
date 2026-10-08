import { cn } from '@/lib/utils/cn';

export interface ProgressBarProps { value: number; tone?: 'accent' | 'success' | 'xp' | 'coral' | 'info'; label?: string; showValue?: boolean; className?: string }
const TONES = { accent: 'bg-accent', success: 'bg-status-success', xp: 'bg-status-xp', coral: 'bg-coral-500', info: 'bg-status-info' } as const;
const TEXT = { accent: 'text-fg-link', success: 'text-status-success-fg', xp: 'text-status-xp-fg', coral: 'text-coral-600', info: 'text-status-info-fg' } as const;

export function ProgressBar({ value, tone = 'accent', label, showValue, className }: ProgressBarProps) {
  const v = Math.max(0, Math.min(100, Math.round(value)));
  return (
    <div className={cn('flex items-center gap-5', className)}>
      <div role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={100} aria-valuenow={v} className="h-1.5 flex-1 overflow-hidden rounded-full bg-fill-subtle-hover">
        <div className={cn('h-full rounded-full transition-[width] duration-300 ease-out motion-reduce:transition-none', TONES[tone])} style={{ width: `${v}%` }} />
      </div>
      {showValue ? <span className={cn('text-xs font-semibold tabular-nums', TEXT[tone])}>{v}%</span> : null}
    </div>
  );
}
