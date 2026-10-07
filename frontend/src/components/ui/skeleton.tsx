import { cn } from '@/lib/utils/cn';

export function Skeleton({ variant = 'rect', className }: { variant?: 'text' | 'rect' | 'circle'; className?: string }) {
  return <div aria-hidden="true" data-slot="skeleton" className={cn('animate-pulse bg-fill-subtle motion-reduce:animate-none', variant === 'text' && 'h-6 w-full rounded-xs', variant === 'rect' && 'h-13 w-full rounded-lg', variant === 'circle' && 'size-10 rounded-full', className)} />;
}
