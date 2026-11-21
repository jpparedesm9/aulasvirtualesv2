'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/**
 * El checkout (formulario de facturación, perfiles y cargador del Paybox) va en un chunk aparte: la ruta queda bajo el presupuesto de
 * bundle. El esqueleto reserva la misma rejilla (resumen a la derecha desde `lg`, primero en móvil) para que la página no salte al cargar.
 */
export const LazyCheckoutView = dynamic(() => import('./checkout-view').then((m) => m.CheckoutView), {
  loading: () => (
    <div className="grid gap-9 lg:grid-cols-[minmax(0,1fr)_minmax(0,20rem)] lg:items-start" aria-hidden>
      <Skeleton variant="rect" className="h-48 lg:col-start-2 lg:row-start-1" />
      <div className="grid gap-8 lg:col-start-1 lg:row-start-1">
        <Skeleton variant="rect" className="h-32" /><Skeleton variant="rect" className="h-80" /><Skeleton variant="rect" className="h-12" />
      </div>
    </div>
  ),
});
