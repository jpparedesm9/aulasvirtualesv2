'use client';
import { AlertDialog as A } from 'radix-ui';
import { useState, type ComponentProps, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';
import { overlayClassName, panelClassName } from './dialog';

export const AlertDialog = A.Root;
export const AlertDialogTrigger = A.Trigger;

export interface AlertDialogContentProps extends Omit<ComponentProps<typeof A.Content>, 'title'> {
  title: ReactNode; description?: ReactNode; confirmLabel: string; cancelLabel: string;
  /** Se espera antes de cerrar. El llamador controla `open` y lo pone a false cuando `onConfirm` resuelve. */
  onConfirm: () => void | Promise<void>;
  tone?: 'danger' | 'default'; loading?: boolean;
}

/**
 * Confirmación destructiva. El botón de confirmar NO cierra el diálogo por sí solo (`preventDefault`):
 * el llamador controla `open` en `<AlertDialog>` y lo cierra cuando `onConfirm` resuelve.
 */
export function AlertDialogContent({ title, description, confirmLabel, cancelLabel, onConfirm, tone = 'default', loading, className, ...props }: AlertDialogContentProps) {
  const [busy, setBusy] = useState(false);
  const pending = loading || busy;
  return (
    <A.Portal>
      <A.Overlay className={overlayClassName} />
      <A.Content className={cn('fixed left-1/2 top-1/2 w-[calc(100%-2rem)] max-w-md -translate-x-1/2 -translate-y-1/2', panelClassName, className)} {...props}>
        <A.Title className="text-lg font-semibold tracking-tight text-fg-primary">{title}</A.Title>
        {description ? <A.Description className="mt-4 text-sm text-fg-muted">{description}</A.Description> : null}
        <div className="mt-9 flex flex-col-reverse gap-4 sm:flex-row sm:justify-end">
          <A.Cancel asChild><Button variant="secondary" disabled={pending}>{cancelLabel}</Button></A.Cancel>
          <A.Action asChild onClick={async (e) => { e.preventDefault(); setBusy(true); try { await onConfirm(); } finally { setBusy(false); } }}>
            <Button variant={tone === 'danger' ? 'danger' : 'primary'} loading={pending}>{confirmLabel}</Button>
          </A.Action>
        </div>
      </A.Content>
    </A.Portal>
  );
}
