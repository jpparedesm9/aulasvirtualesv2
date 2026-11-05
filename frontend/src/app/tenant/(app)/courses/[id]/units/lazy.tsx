'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-6 sm:grid-cols-2 xl:grid-cols-3" aria-hidden><Skeleton className="h-44" /><Skeleton className="h-44" /><Skeleton className="h-44" /></div>;

/** La rejilla de unidades va en su propio chunk: la ficha del curso no la descarga hasta abrir la pestaña (presupuesto de bundle). */
export const LazyUnitsGrid = dynamic(() => import('./units-grid').then((m) => m.UnitsGrid), { loading });
