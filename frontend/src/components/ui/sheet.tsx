'use client';
import { X } from 'lucide-react';
import { Dialog as D } from 'radix-ui';
import type { ComponentProps, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { IconButton } from './icon-button';
import { overlayClassName } from './dialog';

export const Sheet = D.Root;
export const SheetTrigger = D.Trigger;
export const SheetClose = D.Close;

export interface SheetContentProps extends Omit<ComponentProps<typeof D.Content>, 'title'> { side?: 'left' | 'right'; title: ReactNode; closeLabel?: string }

export function SheetContent({ side = 'left', title, closeLabel = 'Cerrar', className, children, ...props }: SheetContentProps) {
  return (
    <D.Portal>
      <D.Overlay className={overlayClassName} />
      <D.Content className={cn('fixed inset-y-0 z-50 flex w-[min(20rem,calc(100%-3rem))] flex-col bg-bg-sidebar shadow-xl duration-200 focus:outline-none data-[state=open]:animate-in data-[state=closed]:animate-out motion-reduce:animate-none',
        side === 'left' ? 'left-0 data-[state=open]:slide-in-from-left data-[state=closed]:slide-out-to-left' : 'right-0 data-[state=open]:slide-in-from-right data-[state=closed]:slide-out-to-right', className)} {...props}>
        <div className="flex items-center justify-between p-6">
          <D.Title className="text-sm font-semibold text-fg-primary">{title}</D.Title>
          <D.Description className="sr-only">{title}</D.Description>
          <D.Close asChild><IconButton label={closeLabel} variant="ghost" size="sm"><X className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton></D.Close>
        </div>
        <div className="flex-1 overflow-y-auto">{children}</div>
      </D.Content>
    </D.Portal>
  );
}
