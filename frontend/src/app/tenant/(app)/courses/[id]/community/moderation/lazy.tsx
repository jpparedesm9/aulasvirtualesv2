'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-32" /><Skeleton className="h-32" /></div>;

/** La cola de reportes y su cliente de datos van en su propio chunk (presupuesto de bundle por ruta). */
export const LazyReports = dynamic(() => import('./reports-view').then((m) => m.ReportsView), { loading });
