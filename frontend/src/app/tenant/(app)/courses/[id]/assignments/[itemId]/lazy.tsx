'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-48" /></div>;

/** El panel de entregas (tabla, calificación y diálogo de edición) va en su propio chunk (presupuesto de bundle por ruta). */
export const LazySubmissionsPanel = dynamic(() => import('./submissions-panel').then((m) => m.SubmissionsPanel), { loading });
