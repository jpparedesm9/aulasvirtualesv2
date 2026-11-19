'use client';
import { AlertDialog as A } from 'radix-ui';
import { useState, type ComponentProps, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';
import { Button } from './button';
import { useFocusReturn } from './focus-return';
import { overlayClassName, panelClassName } from './dialog';

export const AlertDialog = A.Root;
export const AlertDialogTrigger = A.Trigger;

export interface AlertDialogContentProps extends Omit<ComponentProps<typeof A.Content>, 'title'> {
  title: ReactNode; description?: ReactNode;
  /** Contenido interactivo (opciones de radio, campos): va entre la descripción y los botones y NO forma parte de `aria-describedby`. */
  body?: ReactNode;
  confirmLabel: string; cancelLabel: string;
  /** Se espera antes de cerrar. El llamador controla `open` y lo pone a false cuando `onConfirm` resuelve. */
  onConfirm: () => void | Promise<void>;
  /**
   * Segunda opción de confirmación (p. ej. otro medio de pago): botón secundario entre «Cancelar» y la principal. Se comporta como `onConfirm`
   * (no cierra por sí sola, comparte la espera y `onError`). Sin `secondaryLabel` y `onSecondary` juntos no se muestra.
   */
  secondaryLabel?: string;
  onSecondary?: () => void | Promise<void>;
  /** Si `onConfirm` rechaza, el diálogo sigue abierto y se avisa aquí (p. ej. para mostrar un toast). */
  onError?: (error: unknown) => void;
  tone?: 'danger' | 'default'; loading?: boolean;
}

/**
 * Confirmación destructiva. El botón de confirmar NO cierra el diálogo por sí solo (`preventDefault`):
 * el llamador controla `open` en `<AlertDialog>` y lo cierra cuando `onConfirm` resuelve. Mientras hay una
 * confirmación en curso, Escape y Cancelar no cierran el diálogo.
 */
export function AlertDialogContent({ title, description, body, confirmLabel, cancelLabel, onConfirm, secondaryLabel, onSecondary, onError, tone = 'default', loading, className, onEscapeKeyDown, onCloseAutoFocus, ...props }: AlertDialogContentProps) {
  const focusReturn = useFocusReturn(onCloseAutoFocus);
  // Qué acción corre ahora: el spinner es del botón pulsado y todo lo demás queda deshabilitado mientras tanto.
  const [running, setRunning] = useState<'primary' | 'secondary' | null>(null);
  const pending = loading || running !== null;
  const run = async (which: 'primary' | 'secondary', action: () => void | Promise<void>) => {
    setRunning(which);
    try { await action(); } catch (err) { onError?.(err); } finally { setRunning(null); }
  };
  return (
    <A.Portal>
      <A.Overlay className={overlayClassName} />
      <A.Content className={cn('fixed left-1/2 top-1/2 w-[calc(100%-2rem)] max-w-md -translate-x-1/2 -translate-y-1/2', panelClassName, className)} onEscapeKeyDown={(e) => { if (pending) e.preventDefault(); else onEscapeKeyDown?.(e); }} {...props} onCloseAutoFocus={focusReturn.onCloseAutoFocus}>
        {focusReturn.capture}
        <A.Title className="text-lg font-semibold tracking-tight text-fg-primary">{title}</A.Title>
        {description ? <A.Description asChild><div className="mt-4 text-sm text-fg-muted">{description}</div></A.Description> : null}
        {body ? <div className="mt-4">{body}</div> : null}
        <div className="mt-9 flex flex-col-reverse gap-4 sm:flex-row sm:flex-wrap sm:justify-end">
          <A.Cancel asChild><Button variant="secondary" disabled={pending}>{cancelLabel}</Button></A.Cancel>
          {secondaryLabel && onSecondary ? (
            <A.Action asChild onClick={(e) => { e.preventDefault(); void run('secondary', onSecondary); }}>
              <Button variant="secondary" loading={running === 'secondary'} disabled={pending}>{secondaryLabel}</Button>
            </A.Action>
          ) : null}
          <A.Action asChild onClick={(e) => { e.preventDefault(); void run('primary', onConfirm); }}>
            <Button variant={tone === 'danger' ? 'danger' : 'primary'} loading={loading || running === 'primary'} disabled={pending}>{confirmLabel}</Button>
          </A.Action>
        </div>
      </A.Content>
    </A.Portal>
  );
}
