'use client';
import { CheckCircle2, Info, X, XCircle } from 'lucide-react';
import { Toast as T } from 'radix-ui';
import { createContext, useCallback, useContext, useMemo, useState, type ReactNode } from 'react';
import { cn } from '@/lib/utils/cn';

export interface ToastInput { title: ReactNode; description?: ReactNode; tone?: 'success' | 'info' | 'danger' }
interface ToastItem extends ToastInput { id: number }
const Ctx = createContext<{ toast: (t: ToastInput) => void } | null>(null);
const ICON = { success: CheckCircle2, info: Info, danger: XCircle } as const;
const TONE = { success: 'text-status-success', info: 'text-status-info', danger: 'text-status-danger' } as const;

/** Auto-cierre a los 4 s. `closeLabel` es el nombre accesible del botón de cerrar (i18n). */
export function ToastProvider({ children, closeLabel = 'Cerrar' }: { children: ReactNode; closeLabel?: string }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const toast = useCallback((t: ToastInput) => setItems((xs) => [...xs, { ...t, id: Date.now() + Math.random() }]), []);
  const value = useMemo(() => ({ toast }), [toast]);
  return (
    <Ctx.Provider value={value}>
      <T.Provider duration={4000} swipeDirection="right">
        {children}
        {items.map((t) => {
          const Icon = ICON[t.tone ?? 'info'];
          return (
            <T.Root key={t.id} onOpenChange={(open) => { if (!open) setItems((xs) => xs.filter((x) => x.id !== t.id)); }}
              className="flex items-start gap-5 rounded-lg bg-bg-elevated p-6 shadow-lg ring-1 ring-inset ring-border-subtle duration-200 data-[state=open]:animate-in data-[state=open]:slide-in-from-bottom-2 data-[state=closed]:animate-out data-[state=closed]:fade-out-0 motion-reduce:animate-none">
              <Icon className={cn('mt-0.5 size-icon shrink-0', TONE[t.tone ?? 'info'])} strokeWidth={1.75} aria-hidden />
              <div className="flex-1 text-sm">
                <T.Title className="font-medium text-fg-primary">{t.title}</T.Title>
                {t.description ? <T.Description className="mt-0.5 text-fg-muted">{t.description}</T.Description> : null}
              </div>
              <T.Close aria-label={closeLabel} className="rounded-sm p-2 text-fg-subtle hover:text-fg-primary focus-visible:focus-ring"><X className="size-icon" strokeWidth={1.75} aria-hidden /></T.Close>
            </T.Root>
          );
        })}
        <T.Viewport className="fixed bottom-8 right-8 z-50 flex w-[min(22rem,calc(100%-3rem))] flex-col gap-4 outline-none" />
      </T.Provider>
    </Ctx.Provider>
  );
}

export function useToast() {
  const ctx = useContext(Ctx);
  if (!ctx) throw new Error('useToast debe usarse dentro de <ToastProvider>');
  return ctx;
}
