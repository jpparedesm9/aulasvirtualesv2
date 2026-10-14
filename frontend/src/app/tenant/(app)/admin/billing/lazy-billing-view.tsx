'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** La pantalla arrastra la cuadrícula de planes, diálogos y tabla: va en un chunk aparte para que la ruta quede bajo el presupuesto. */
export const LazyBillingView = dynamic(() => import('./billing-view').then((m) => m.BillingView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-40" /><Skeleton variant="rect" className="h-48" /><Skeleton variant="rect" className="h-32" />
    </div>
  ),
});
