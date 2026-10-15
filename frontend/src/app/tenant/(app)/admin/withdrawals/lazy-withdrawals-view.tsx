'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

/** Formulario (react-hook-form + zod), diálogo y tabla en un chunk aparte para que la ruta quede bajo el presupuesto. */
export const LazyWithdrawalsView = dynamic(() => import('./withdrawals-view').then((m) => m.WithdrawalsView), {
  loading: () => (
    <div className="grid gap-7" aria-hidden>
      <Skeleton variant="rect" className="h-28" /><Skeleton variant="rect" className="h-64" /><Skeleton variant="rect" className="h-40" />
    </div>
  ),
});
