'use client';
import { X } from 'lucide-react';
import { Dialog as D } from 'radix-ui';
import type { ComponentProps, ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { useFocusReturn } from './focus-return';
import { IconButton } from './icon-button';

export const Dialog = D.Root;
export const DialogTrigger = D.Trigger;
export const DialogClose = D.Close;

export const overlayClassName = 'fixed inset-0 z-40 bg-bg-inverse/40 duration-200 data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=closed]:animate-out data-[state=closed]:fade-out-0 motion-reduce:animate-none';
export const panelClassName = 'z-50 rounded-2xl bg-bg-elevated p-9 shadow-xl ring-1 ring-inset ring-border-subtle duration-200 focus:outline-none data-[state=open]:animate-in data-[state=open]:fade-in-0 data-[state=open]:zoom-in-95 data-[state=closed]:animate-out data-[state=closed]:fade-out-0 data-[state=closed]:zoom-out-95 motion-reduce:animate-none';
const SIZES = { sm: 'max-w-sm', md: 'max-w-lg', lg: 'max-w-2xl' } as const;

export interface DialogContentProps extends Omit<ComponentProps<typeof D.Content>, 'title'> { title: ReactNode; description?: ReactNode; size?: keyof typeof SIZES; closeLabel?: string }

/** Diálogo modal accesible: `title` es obligatorio (nombre accesible) y, sin `description`, el título también describe (sr-only). */
export function DialogContent({ title, description, size = 'md', closeLabel = 'Cerrar', className, children, onCloseAutoFocus, ...props }: DialogContentProps) {
  const focusReturn = useFocusReturn(onCloseAutoFocus);
  return (
    <D.Portal>
      <D.Overlay className={overlayClassName} />
      <D.Content className={cn('fixed left-1/2 top-1/2 max-h-[calc(100dvh-2rem)] w-[calc(100%-2rem)] -translate-x-1/2 -translate-y-1/2 overflow-y-auto overscroll-contain', panelClassName, SIZES[size], className)} {...props} onCloseAutoFocus={focusReturn.onCloseAutoFocus}>
        {focusReturn.capture}
        <div className="mb-8 flex items-start justify-between gap-6">
          <div className="grid gap-2">
            <D.Title className="text-lg font-semibold tracking-tight text-fg-primary">{title}</D.Title>
            <D.Description className={cn('text-sm text-fg-muted', !description && 'sr-only')}>{description ?? title}</D.Description>
          </div>
          <D.Close asChild><IconButton label={closeLabel} variant="ghost" size="sm"><X className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton></D.Close>
        </div>
        {children}
      </D.Content>
    </D.Portal>
  );
}

export function DialogFooter({ className, ...p }: ComponentProps<'div'>) { return <div className={cn('mt-9 flex flex-col-reverse gap-4 sm:flex-row sm:justify-end', className)} {...p} />; }
