'use client';
import dynamic from 'next/dynamic';
import { Skeleton } from '@/components/ui/skeleton';

const loading = () => <div className="grid gap-5" aria-hidden><Skeleton className="h-10 w-64" /><Skeleton className="h-64" /></div>;

/** La cuadrícula del libro va en su propio chunk (presupuesto de bundle por ruta). */
export const LazyGradebookView = dynamic(() => import('./gradebook-view').then((m) => m.GradebookView), { loading });
