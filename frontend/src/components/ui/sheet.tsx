'use client';
import { X } from 'lucide-react';
import { Dialog as D } from 'radix-ui';
import type { ComponentProps, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { useFocusReturn } from './focus-return';
import { IconButton } from './icon-button';
import { overlayClassName } from './dialog';

export const Sheet = D.Root;
export const SheetTrigger = D.Trigger;
export const SheetClose = D.Close;

const SIDES = {
  left: 'inset-y-0 left-0 w-[min(20rem,calc(100%-3rem))] data-[state=open]:slide-in-from-left data-[state=closed]:slide-out-to-left',
  right: 'inset-y-0 right-0 w-[min(20rem,calc(100%-3rem))] data-[state=open]:slide-in-from-right data-[state=closed]:slide-out-to-right',
  bottom: 'inset-x-0 bottom-0 max-h-[75dvh] w-full rounded-t-2xl data-[state=open]:slide-in-from-bottom data-[state=closed]:slide-out-to-bottom',
} as const;

export interface SheetContentProps extends Omit<ComponentProps<typeof D.Content>, 'title'> { side?: 'left' | 'right' | 'bottom'; title: ReactNode; closeLabel?: string }

export function SheetContent({ side = 'left', title, closeLabel = 'Cerrar', className, children, onCloseAutoFocus, ...props }: SheetContentProps) {
  const focusReturn = useFocusReturn(onCloseAutoFocus);
  return (
    <D.Portal>
      <D.Overlay className={overlayClassName} />
      <D.Content className={cn('fixed z-50 flex flex-col bg-bg-sidebar shadow-xl duration-200 focus:outline-none data-[state=open]:animate-in data-[state=closed]:animate-out motion-reduce:animate-none', SIDES[side], className)} {...props} onCloseAutoFocus={focusReturn.onCloseAutoFocus}>
        {focusReturn.capture}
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
