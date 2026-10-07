'use client';
import { createContext, lazy, Suspense, useCallback, useContext, useMemo, useRef, useState, type ComponentType, type ReactNode } from 'react';

export interface ToastInput { title: ReactNode; description?: ReactNode; tone?: 'success' | 'info' | 'danger' }
export interface ToastItem extends ToastInput { id: number }
const Ctx = createContext<{ toast: (t: ToastInput) => void } | null>(null);

/** La capa de Radix (≈ 20 KB gzip) se importa al mostrar el primer toast: el proveedor no encarece el JS inicial de ninguna ruta. */
const ToastLayer = lazy<ComponentType<{ items: ToastItem[]; remove: (id: number) => void; closeLabel: string }>>(() => import('./toast-layer').catch((err: unknown) => {
  // Si el chunk no carga (red, despliegue nuevo) la app sigue viva: simplemente no se pintan los toasts.
  console.error('[toast] no se pudo cargar la capa de toasts', err);
  return { default: () => null };
}));

/** Auto-cierre a los 4 s; el toast se retira del estado cuando termina su animación de salida (con respaldo por temporizador). `success`/`info` se anuncian de forma no intrusiva (`background`), `danger` de forma asertiva. `closeLabel` es el nombre accesible del botón de cerrar (i18n). */
export function ToastProvider({ children, closeLabel = 'Cerrar' }: { children: ReactNode; closeLabel?: string }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const [armed, setArmed] = useState(false);
  const nextId = useRef(0);
  const toast = useCallback((t: ToastInput) => { nextId.current += 1; const id = nextId.current; setArmed(true); setItems((xs) => [...xs, { ...t, id }]); }, []);
  const remove = useCallback((id: number) => setItems((xs) => xs.filter((x) => x.id !== id)), []);
  const value = useMemo(() => ({ toast }), [toast]);
  return (
    <Ctx.Provider value={value}>
      {children}
      {armed ? <Suspense fallback={null}><ToastLayer items={items} remove={remove} closeLabel={closeLabel} /></Suspense> : null}
    </Ctx.Provider>
  );
}

export function useToast() {
  const ctx = useContext(Ctx);
  if (!ctx) throw new Error('useToast debe usarse dentro de <ToastProvider>');
  return ctx;
}
