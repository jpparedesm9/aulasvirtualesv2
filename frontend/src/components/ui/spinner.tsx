import { Loader2 } from 'lucide-react';
import { cn } from '@/lib/utils/cn';

export function Spinner({ size = 'sm', label, className }: { size?: 'sm' | 'md'; label?: string; className?: string }) {
  return (
    <span role={label ? 'status' : undefined} aria-label={label} data-slot="spinner" className={cn('inline-flex', className)}>
      <Loader2 aria-hidden strokeWidth={1.75} className={cn('animate-spin motion-reduce:animate-none', size === 'sm' ? 'size-icon' : 'size-icon-lg')} />
    </span>
  );
}
