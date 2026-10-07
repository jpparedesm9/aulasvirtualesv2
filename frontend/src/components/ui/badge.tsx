import { cva, type VariantProps } from 'class-variance-authority';
import type { HTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

const badgeVariants = cva('inline-flex items-center gap-1.5 rounded-full font-medium whitespace-nowrap', {
  variants: {
    tone: {
      neutral: 'bg-fill-subtle text-fg-muted',
      accent: 'bg-accent-soft text-fg-link',
      success: 'bg-status-success-soft text-status-success-fg',
      info: 'bg-status-info-soft text-status-info-fg',
      warning: 'bg-status-warning-soft text-status-warning-fg',
      danger: 'bg-status-danger-soft text-status-danger-fg',
      xp: 'bg-status-xp-soft text-status-xp-fg',
    },
    size: { sm: 'h-7 px-4 text-2xs', md: 'h-8 px-2.5 text-xs' },
  },
  defaultVariants: { tone: 'neutral', size: 'md' },
});

export interface BadgeProps extends HTMLAttributes<HTMLSpanElement>, VariantProps<typeof badgeVariants> { dot?: boolean }

export function Badge({ tone, size, dot, className, children, ...props }: BadgeProps) {
  return (
    <span data-tone={tone ?? 'neutral'} className={cn(badgeVariants({ tone, size }), className)} {...props}>
      {dot ? <span aria-hidden data-slot="dot" className="size-1.5 rounded-full bg-current" /> : null}
      {children}
    </span>
  );
}
