'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** El formulario arrastra react-hook-form y zod: chunk aparte para que la ruta quede bajo el presupuesto. */
export const LazyOfferForm = dynamic(() => import('./offer-form').then((m) => m.OfferForm), {
  loading: () => <div aria-hidden className="grid gap-7"><Skeleton variant="rect" className="h-24" /><Skeleton variant="rect" className="h-80" /></div>,
});
