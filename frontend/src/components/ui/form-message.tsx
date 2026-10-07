import type { HTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export interface FormMessageProps extends HTMLAttributes<HTMLParagraphElement> { tone?: 'error' | 'success' | 'info' }

export function FormMessage({ tone = 'info', className, children, ...props }: FormMessageProps) {
  return (
    <p role={tone === 'error' ? 'alert' : undefined}
      className={cn('text-xs leading-snug', tone === 'error' && 'text-status-danger-fg', tone === 'success' && 'text-status-success-fg', tone === 'info' && 'text-fg-muted', className)} {...props}>
      {children}
    </p>
  );
}
