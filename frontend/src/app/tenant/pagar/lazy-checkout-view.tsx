'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** El formulario de facturación y el cargador del Paybox van en un chunk aparte: la ruta queda bajo el presupuesto de bundle. */
export const LazyCheckoutView = dynamic(() => import('./checkout-view').then((m) => m.CheckoutView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-16" /><Skeleton variant="rect" className="h-80" /><Skeleton variant="rect" className="h-12" />
    </div>
  ),
});
