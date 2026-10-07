import { cn } from '@/lib/utils/cn';

export function Divider({ orientation = 'horizontal', className }: { orientation?: 'horizontal' | 'vertical'; className?: string }) {
  return <hr role="separator" aria-orientation={orientation} className={cn('border-0 bg-border-subtle', orientation === 'horizontal' ? 'h-px w-full' : 'h-full w-px', className)} />;
}
