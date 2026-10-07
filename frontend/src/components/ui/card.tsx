import { forwardRef, type HTMLAttributes } from 'react';
import { cn } from '@/lib/utils/cn';

export interface CardProps extends HTMLAttributes<HTMLDivElement> { padding?: 'none' | 'md' | 'lg'; interactive?: boolean }

export const Card = forwardRef<HTMLDivElement, CardProps>(function Card({ className, padding = 'md', interactive = false, ...props }, ref) {
  return (
    <div ref={ref} data-interactive={interactive || undefined}
      className={cn('rounded-xl bg-bg-surface shadow-xs ring-1 ring-inset ring-border-subtle', padding === 'md' && 'p-8', padding === 'lg' && 'p-9',
        interactive && 'cursor-pointer transition-[transform,box-shadow] duration-150 hover:-translate-y-0.5 hover:shadow-lg motion-reduce:hover:translate-y-0', className)} {...props} />
  );
});

export function CardHeader({ className, ...p }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('mb-6 flex flex-col gap-2', className)} {...p} />; }
export function CardTitle({ className, ...p }: HTMLAttributes<HTMLHeadingElement>) { return <h3 className={cn('text-base font-semibold tracking-tight text-fg-primary', className)} {...p} />; }
export function CardDescription({ className, ...p }: HTMLAttributes<HTMLParagraphElement>) { return <p className={cn('text-sm text-fg-muted', className)} {...p} />; }
export function CardContent({ className, ...p }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('text-sm text-fg-default', className)} {...p} />; }
export function CardFooter({ className, ...p }: HTMLAttributes<HTMLDivElement>) { return <div className={cn('mt-8 flex items-center justify-end gap-4', className)} {...p} />; }
