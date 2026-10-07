'use client';
import { CheckCircle2, Info, X, XCircle } from 'lucide-react';
import { Toast as T } from 'radix-ui';
import { cn } from '@/lib/utils/cn';
import type { ToastItem } from './toast';

const ICON = { success: CheckCircle2, info: Info, danger: XCircle } as const;
const TONE = { success: 'text-status-success-fg', info: 'text-status-info-fg', danger: 'text-status-danger-fg' } as const;
/** Margen sobre la animación de salida (200 ms) tras el que se retira el toast aunque no haya `animationend` (reduced-motion, jsdom). */
const EXIT_FALLBACK_MS = 250;

/** Capa de Radix Toast: se carga bajo demanda al mostrar el primer toast (no forma parte del JS inicial de ninguna ruta). */
export default function ToastLayer({ items, remove, closeLabel }: { items: ToastItem[]; remove: (id: number) => void; closeLabel: string }) {
  return (
    <T.Provider duration={4000} swipeDirection="right">
      {items.map((t) => {
        const Icon = ICON[t.tone ?? 'info'];
        return (
          <T.Root key={t.id} type={t.tone === 'danger' ? 'foreground' : 'background'}
            onOpenChange={(open) => { if (!open) setTimeout(() => remove(t.id), EXIT_FALLBACK_MS); }}
            onAnimationEnd={(e) => { if (e.currentTarget.dataset.state === 'closed') remove(t.id); }}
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
  );
}
